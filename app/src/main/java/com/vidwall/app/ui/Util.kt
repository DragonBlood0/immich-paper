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

/** Time with tenths of a second, e.g. 1:05.3 (for the trim bar). */
fun formatPrecise(ms: Long): String {
    val t = ms.coerceAtLeast(0L)
    val total = t / 1000
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    val tenth = (t % 1000) / 100
    return if (h > 0) "%d:%02d:%02d.%d".format(h, m, s, tenth) else "%d:%02d.%d".format(m, s, tenth)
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
    // Full words, e.g. "1 hour 5 minutes", "30 seconds".
    fun unit(n: Long, word: String) = "$n $word${if (n == 1L) "" else "s"}"
    return listOfNotNull(
        if (h > 0) unit(h, "hour") else null,
        if (m > 0) unit(m, "minute") else null,
        if (s > 0 || total == 0L) unit(s, "second") else null,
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
    /** Sized by memory: full-resolution thumbnails are large. */
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val exec = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** Standard thumbnails: the short side at least this many pixels, so tall grid tiles stay sharp. */
    private const val SHORT_SIDE = 540
    /** Full-resolution thumbnails are capped here (a 50-megapixel photo would not fit in memory). */
    private const val FULL_MAX = 4096

    /** Cache key: the item, which frame (the section can change), and the size setting. */
    private fun key(v: VideoItem) = "${v.id}|${if (v.image) 0 else frameTimeMs(v)}|${if (Store.state.fullThumbs) "full" else "std"}"

    fun load(iv: ImageView, v: VideoItem) {
        val k = key(v)
        iv.tag = k
        cache.get(k)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        val ctx = iv.context.applicationContext
        val full = Store.state.fullThumbs
        exec.execute {
            val bmp = frame(ctx, v, full)
            main.post {
                if (bmp != null) { cache.put(k, bmp); rememberColor(v, bmp) }
                if (iv.tag == k) iv.setImageBitmap(bmp)
            }
        }
    }

    /** Blocking: cached thumbnail or a freshly extracted one. Call off the main thread. */
    fun bitmap(ctx: Context, v: VideoItem): Bitmap? {
        val k = key(v)
        return cache.get(k) ?: frame(ctx.applicationContext, v, Store.state.fullThumbs)?.also { cache.put(k, it) }
    }

    /** Drop cached thumbnails (after the size setting changed). */
    fun clear() = cache.evictAll()

    /**
     * Where a video's thumbnail comes from: 10% into the part that plays (its section, if trimmed),
     * so videos that fade in from black still get a picture.
     */
    fun frameTimeMs(v: VideoItem): Long {
        val len = v.playLengthMs
        return if (len <= 0) 1000L else v.sectionStart() + len / 10
    }

    /** Average colour (for colour sorting/filtering), measured once per item from its thumbnail. */
    fun averageColor(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 16, 16, true)
        var r = 0L; var g = 0L; var bl = 0L
        for (y in 0 until 16) for (x in 0 until 16) {
            val c = s.getPixel(x, y)
            r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bl += c and 0xFF
        }
        if (s !== b) s.recycle()
        return (0xFF shl 24) or ((r / 256).toInt() shl 16) or ((g / 256).toInt() shl 8) or (bl / 256).toInt()
    }

    private fun rememberColor(v: VideoItem, b: Bitmap) {
        if (v.color != 0) return
        Store.video(v.id)?.let { it.color = averageColor(b); v.color = it.color; colorDirty = true; scheduleSave() }
    }

    private var colorDirty = false
    private fun scheduleSave() {
        main.removeCallbacks(saver)
        main.postDelayed(saver, 1500) // batch: many tiles measure at once
    }
    private val saver = Runnable { if (colorDirty) { colorDirty = false; Store.save() } }

    /** Blocking: measure the colour of every item that has none yet (for the colour sort/filter). */
    fun measureColors(ctx: Context, items: List<VideoItem>, done: () -> Unit) {
        val todo = items.filter { it.color == 0 }
        if (todo.isEmpty()) { done(); return }
        exec.execute {
            val found = todo.mapNotNull { v -> frame(ctx.applicationContext, v, false)?.let { v.id to averageColor(it) } }
            main.post {
                found.forEach { (id, c) -> Store.video(id)?.color = c }
                if (found.isNotEmpty()) Store.save()
                done()
            }
        }
    }

    private fun frame(ctx: Context, v: VideoItem, full: Boolean): Bitmap? {
        if (v.image) {
            val maxSide = if (full) FULL_MAX else {
                // Long side such that the short side reaches SHORT_SIDE.
                val w = v.width; val h = v.height
                if (w > 0 && h > 0) (SHORT_SIDE * maxOf(w, h) / minOf(w, h)).coerceAtMost(2400) else 1200
            }
            return com.vidwall.app.render.ImageLoader.load(ctx, Uri.parse(v.uri), maxSide)
        }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, Uri.parse(v.uri))
            val atUs = frameTimeMs(v) * 1000
            // CLOSEST gives the exact frame (a keyframe could be the black start again); fall back if it fails.
            val f = r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val short = minOf(f.width, f.height)
            val long = maxOf(f.width, f.height)
            val scale = if (full) minOf(1f, FULL_MAX.toFloat() / long) else minOf(1f, SHORT_SIDE.toFloat() / short)
            if (scale >= 1f) f else Bitmap.createScaledBitmap(f, (f.width * scale).toInt().coerceAtLeast(1), (f.height * scale).toInt().coerceAtLeast(1), true)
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
    s.albums.forEach { a -> a.items.removeAll { it in ids } }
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
