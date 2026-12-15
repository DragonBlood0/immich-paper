package com.vidwall.app.immich

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/** Loads Immich thumbnails (memory + disk cache) into grid tiles. */
object ImmichThumbs {
    private val mem = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val pool = Executors.newFixedThreadPool(6)
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.cacheDir, "immich_thumbs").apply { mkdirs() }

    fun load(iv: ImageView, id: String) {
        // "Full-resolution thumbnails" setting: Immich's large preview instead of its small thumbnail.
        val size = if (com.vidwall.app.data.Store.state.fullThumbs) "preview" else "thumbnail"
        val key = "$id.$size"
        iv.tag = key
        val hit = mem.get(key)
        if (hit != null) { iv.setImageBitmap(hit); return }
        iv.setImageDrawable(null)
        val app = iv.context.applicationContext
        pool.execute {
            val bmp = runCatching { fetch(app, id, size) }.getOrNull()
            if (bmp != null) mem.put(key, bmp)
            main.post { if (iv.tag == key && bmp != null) iv.setImageBitmap(bmp) }
        }
    }

    fun cached(id: String): Bitmap? = mem.get("$id.thumbnail") ?: mem.get("$id.preview")

    /** Blocking: a thumbnail ("thumbnail", ~250 px) or preview ("preview", ~1440 px) image, disk-cached. */
    fun fetch(ctx: Context, id: String, size: String): Bitmap? {
        val f = File(dir(ctx), "$id.$size")
        if (!f.exists() || f.length() == 0L) {
            val api = ImmichApi(ImmichConfig.load(ctx))
            val c = api.open("GET", "/assets/$id/thumbnail", mapOf("size" to size))
            val tmp = File(f.path + ".part")
            try {
                c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            } finally { c.disconnect() }
            tmp.renameTo(f)
            if (size == "preview") trimPreviews(ctx)
        }
        return BitmapFactory.decodeFile(f.path)
    }

    /** Keep the disk cache of large previews small (thumbnails are tiny). */
    private fun trimPreviews(ctx: Context) {
        val previews = dir(ctx).listFiles { f -> f.name.endsWith(".preview") }?.sortedByDescending { it.lastModified() } ?: return
        previews.drop(60).forEach { it.delete() }
    }

    fun clearMemory() = mem.evictAll()
}
