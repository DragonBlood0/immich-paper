package com.vidwall.app.immich

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.vidwall.app.data.Store
import com.vidwall.app.model.VideoItem
import com.vidwall.app.ui.VideoProbe
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Downloads Immich photos and videos into the app's own storage and adds them to the library
 * (Images / Videos tabs). Several run at once and keep going when the screen that started them closes.
 */
object ImmichDownloads {

    class Job(val asset: ImmichAsset) {
        @Volatile var done = 0L
        @Volatile var total = 0L
        @Volatile var cancelled = false
        val callbacks = mutableListOf<(VideoItem?, String?) -> Unit>()
    }

    private val jobs = ConcurrentHashMap<String, Job>()
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() = main.post { listeners.toList().forEach { it() } }

    fun dir(ctx: Context) = File(ctx.filesDir, "immich").apply { mkdirs() }

    fun job(id: String): Job? = jobs[id]

    /** The library item of an already downloaded asset (its file still present). */
    fun local(id: String): VideoItem? = Store.state.videos.firstOrNull {
        it.immichId == id && Uri.parse(it.uri).path?.let { p -> File(p).exists() } == true
    }

    fun isLocal(id: String) = local(id) != null

    /**
     * Download [asset] (or reuse the earlier download) and call [then] on the main thread with the
     * library item, or with an error message.
     */
    fun start(ctx: Context, asset: ImmichAsset, then: ((VideoItem?, String?) -> Unit)? = null) {
        local(asset.id)?.let { then?.invoke(it, null); return }
        val existing = jobs[asset.id]
        if (existing != null) { then?.let { existing.callbacks += it }; return }
        val job = Job(asset)
        then?.let { job.callbacks += it }
        jobs[asset.id] = job
        notifyChanged()
        val app = ctx.applicationContext
        pool.execute {
            val result = runCatching { download(app, job) }
            main.post {
                jobs.remove(asset.id)
                var item: VideoItem? = null
                var error: String? = null
                result.onSuccess { v ->
                    if (v != null) {
                        val s = Store.state
                        item = s.videos.firstOrNull { it.immichId == asset.id }?.let { old ->
                            // Replace a stale entry whose file vanished.
                            val i = s.videos.indexOf(old)
                            val fresh = v.copy(id = old.id, placement = old.placement, volume = old.volume)
                            s.videos[i] = fresh
                            fresh
                        } ?: v.also { s.videos.add(it) }
                        if (s.activeVideoId == null) s.activeVideoId = item!!.id
                        Store.save()
                    } else error = "Cancelled"
                }.onFailure { error = it.message ?: "Download failed" }
                job.callbacks.forEach { it(item, error) }
                notifyChanged()
            }
        }
    }

    fun cancel(id: String) {
        jobs[id]?.cancelled = true
    }

    /** Runs on a worker: tries the sources in order (like the desktop plugin) and checks the file plays/decodes. */
    private fun download(ctx: Context, job: Job): VideoItem? {
        val cfg = ImmichConfig.load(ctx)
        val api = ImmichApi(cfg)
        val a = job.asset
        val info = runCatching { api.assetInfo(a.id) }.getOrNull()
        val mime = info?.optString("originalMimeType")?.lowercase()?.ifEmpty { null } ?: a.mime
        val fileSize = info?.optJSONObject("exifInfo")?.optLong("fileSizeInByte") ?: 0L
        val video = (info?.optString("type") ?: if (a.isVideo) "VIDEO" else "IMAGE") == "VIDEO"

        val original = Triple("original", "/assets/${a.id}/original", emptyMap<String, String>())
        val playback = Triple("playback", "/assets/${a.id}/video/playback", emptyMap<String, String>())
        val fullsize = Triple("fullsize", "/assets/${a.id}/thumbnail", mapOf("size" to "fullsize"))
        val preview = Triple("preview", "/assets/${a.id}/thumbnail", mapOf("size" to "preview"))
        val attempts = mutableListOf<Triple<String, String, Map<String, String>>>()
        if (video) {
            // The original, or Immich's transcoded MP4 (smaller, always plays).
            if (cfg.quality == "original") attempts += listOf(original, playback) else attempts += listOf(playback, original)
        } else {
            if (cfg.quality == "original" && decodable(mime)) attempts += original
            if (cfg.quality != "preview") attempts += fullsize
            attempts += preview
        }

        var lastError: Exception? = null
        for ((kind, path, params) in attempts) {
            if (job.cancelled) return null
            val c = try { api.open("GET", path, params, readTimeoutMs = 30_000) } catch (e: ImmichError) { lastError = e; continue }
            val ctype = c.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val ext = EXT[ctype] ?: a.name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && kind == "original" }
            if (ext == null) { c.disconnect(); lastError = ImmichError("Unsupported file type ${ctype.ifEmpty { "unknown" }}"); continue }
            val dest = File(dir(ctx), "immich_${a.id}.$ext")
            val tmp = File(dest.path + ".part")
            job.done = 0
            job.total = c.contentLengthLong.takeIf { it > 0 } ?: if (kind == "original") fileSize else 0L
            try {
                var last = 0L
                c.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (job.cancelled) break
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            job.done += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - last > 250) { last = now; notifyChanged() }
                        }
                    }
                }
            } catch (e: Exception) {
                tmp.delete()
                lastError = ImmichError("Download interrupted: ${e.message}")
                continue
            } finally { c.disconnect() }
            if (job.cancelled) { tmp.delete(); return null }
            // Other kinds of the same asset (e.g. a preview from before) are replaced.
            dir(ctx).listFiles { f -> f.name.startsWith("immich_${a.id}.") && f != tmp }?.forEach { it.delete() }
            tmp.renameTo(dest)
            val uri = Uri.fromFile(dest)
            val probed = if (video) VideoProbe.probe(ctx, uri) else VideoProbe.probeImage(ctx, uri)
            if (probed == null) {
                dest.delete()
                lastError = ImmichError("This ${if (video) "video" else "photo"} format can't be shown on this phone")
                continue
            }
            return probed.copy(id = UUID.randomUUID().toString(), name = a.name.substringBeforeLast('.'), immichId = a.id)
        }
        throw lastError ?: ImmichError("Could not download")
    }

    /** Originals this phone can decode as a still image (others fall back to Immich's JPEG). */
    private fun decodable(mime: String): Boolean = when (mime) {
        "image/jpeg", "image/png", "image/webp", "image/bmp", "image/gif" -> true
        "image/heic", "image/heif" -> Build.VERSION.SDK_INT >= 28
        "image/avif" -> Build.VERSION.SDK_INT >= 34
        else -> false
    }

    private val EXT = mapOf(
        "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif",
        "image/bmp" to "bmp", "image/heic" to "heic", "image/heif" to "heif", "image/avif" to "avif",
        "video/mp4" to "mp4", "video/webm" to "webm", "video/quicktime" to "mov", "video/x-matroska" to "mkv",
        "video/3gpp" to "3gp", "video/x-msvideo" to "avi",
    )

    /** Remove the app's own copy when a downloaded item is removed from the app. */
    fun deleteFile(v: VideoItem) {
        if (v.immichId == null) return
        val p = Uri.parse(v.uri).path ?: return
        val f = File(p)
        if (f.parentFile?.name == "immich" && f.name.startsWith("immich_")) f.delete()
    }
}
