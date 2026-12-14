package com.vidwall.app.ui

import android.content.Context
import android.content.Intent
import com.vidwall.app.data.Store
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.vidwall.app.model.VideoItem
import java.util.UUID
import java.util.concurrent.Executors

fun View.padForSystemBars() {
    val l = paddingLeft; val t = paddingTop; val r = paddingRight; val b = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        v.setPadding(l + i.left, t + i.top, r + i.right, b + i.bottom)
        insets
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "?"
    val total = ms / 1000
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** "5 min", "1 h 30 min", "45 s" ... */
fun formatSpan(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return listOfNotNull(
        if (h > 0) "$h h" else null,
        if (m > 0) "$m min" else null,
        if (s > 0 || total == 0L) "$s s" else null,
    ).joinToString(" ")
}

fun formatMinuteOfDay(min: Int) = "%02d:%02d".format(min / 60, min % 60)

object VideoProbe {
    /** Read name, duration and display size. Runs on a background thread. */
    fun probe(ctx: Context, uri: Uri): VideoItem? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            VideoItem(UUID.randomUUID().toString(), uri.toString(), displayName(ctx, uri), dur, w, h)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Read name and display size of an image. Runs on a background thread. */
    fun probeImage(ctx: Context, uri: Uri): VideoItem? {
        val (w, h) = com.vidwall.app.render.ImageLoader.size(ctx, uri) ?: return null
        return VideoItem(UUID.randomUUID().toString(), uri.toString(), displayName(ctx, uri, image = true), 0L, w, h, image = true)
    }

    private fun displayName(ctx: Context, uri: Uri, image: Boolean = false): String {
        var name: String? = null
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)?.substringBeforeLast('.')
            }
        }
        // Android's photo picker hides real file names (it gives a number): name it by when it was taken.
        if (uri.toString().contains("/picker") && (name == null || name!!.all { it.isDigit() })) {
            runCatching {
                ctx.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0) && c.getLong(0) > 0) {
                        val fmt = java.text.SimpleDateFormat("MMM d, yyyy HH:mm", java.util.Locale.getDefault())
                        return "${if (image) "Photo" else "Video"} · ${fmt.format(java.util.Date(c.getLong(0)))}"
                    }
                }
            }
            return "${if (image) "Photo" else "Video"} ${name ?: ""}".trim()
        }
        return name ?: uri.lastPathSegment ?: "Video"
    }
}

object Thumbs {
    private val cache = LruCache<String, Bitmap>(60)
    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(iv: ImageView, v: VideoItem) {
        iv.tag = v.id
        cache.get(v.id)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        val ctx = iv.context.applicationContext
        exec.execute {
            val bmp = frame(ctx, v)
            main.post {
                if (bmp != null) cache.put(v.id, bmp)
                if (iv.tag == v.id) iv.setImageBitmap(bmp)
            }
        }
    }

    /** Blocking: cached thumbnail or a freshly extracted one. Call off the main thread. */
    fun bitmap(ctx: Context, v: VideoItem): Bitmap? =
        cache.get(v.id) ?: frame(ctx.applicationContext, v)?.also { cache.put(v.id, it) }

    private fun frame(ctx: Context, v: VideoItem): Bitmap? {
        if (v.image) return com.vidwall.app.render.ImageLoader.load(ctx, Uri.parse(v.uri), 360)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, Uri.parse(v.uri))
            val at = if (v.durationMs > 2000) 1_000_000L else 0L
            val f = r.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val scale = 360f / maxOf(f.width, f.height)
            if (scale >= 1f) f else Bitmap.createScaledBitmap(f, (f.width * scale).toInt(), (f.height * scale).toInt(), true)
                .also { if (it !== f) f.recycle() }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }
}

/** Remove videos from the app (library + playlist). The files on the device are not touched. */
fun removeVideosFromApp(ctx: Context, ids: Collection<String>) {
    val s = Store.state
    val gone = s.videos.filter { it.id in ids }
    s.videos.removeAll(gone)
    s.playlists.forEach { p ->
        p.entries.removeAll { it.videoId in ids }
        if (p.currentId in ids) p.currentId = null
    }
    if (s.activeVideoId in ids) s.activeVideoId = s.videos.firstOrNull()?.id
    gone.forEach {
        // Downloaded Immich copies belong to the app: delete them (the photo stays in Immich).
        if (it.immichId != null) com.vidwall.app.immich.ImmichDownloads.deleteFile(it)
        else runCatching {
            ctx.contentResolver.releasePersistableUriPermission(Uri.parse(it.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    Store.save()
}
