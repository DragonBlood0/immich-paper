package com.vidwall.app.ui

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.vidwall.app.immich.ImmichApi
import com.vidwall.app.immich.ImmichAsset
import com.vidwall.app.immich.ImmichConfig
import com.vidwall.app.immich.ImmichDownloads
import com.vidwall.app.playback.Controller
import com.vidwall.app.wallpaper.VideoWallpaperService
import java.util.concurrent.Executors

/** Immich assets currently shown, by id (the preview screen reads them from here). */
object ImmichAssets {
    val byId = java.util.concurrent.ConcurrentHashMap<String, ImmichAsset>()
}

private val io = Executors.newSingleThreadExecutor()
private val main = Handler(Looper.getMainLooper())

fun ImmichAsset.mb(bytes: Long) = "%.1f".format(bytes / 1_048_576.0)

/** "12.3 / 50.0 MB" for a running download, or null. */
fun downloadProgress(a: ImmichAsset): String? {
    val j = ImmichDownloads.job(a.id) ?: return null
    return if (j.total > 0) "${a.mb(j.done)} / ${a.mb(j.total)} MB" else "${a.mb(j.done)} MB"
}

/** Download (if needed), then make it the wallpaper. Keeps going when the screen closes. */
fun applyImmich(ctx: Context, a: ImmichAsset) {
    val app = ctx.applicationContext
    if (!ImmichDownloads.isLocal(a.id)) Toast.makeText(app, "Downloading… the wallpaper changes when it's done", Toast.LENGTH_SHORT).show()
    ImmichDownloads.start(app, a) { item, error ->
        if (item == null) {
            if (error != "Cancelled") Toast.makeText(app, error ?: "Download failed", Toast.LENGTH_LONG).show()
            return@start
        }
        Controller.playSingle(app, item.id)
        val active = runCatching { WallpaperManager.getInstance(app).wallpaperInfo?.packageName == app.packageName }.getOrDefault(false)
        if (active) {
            Toast.makeText(app, "Wallpaper set: ${item.name}", Toast.LENGTH_SHORT).show()
        } else {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(app, VideoWallpaperService::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(intent) }
        }
    }
}

/** The heart: favoriting is immediate, unfavoriting asks first. Changes the favorite in Immich itself. */
fun toggleImmichFavorite(act: Activity, a: ImmichAsset, done: () -> Unit) {
    fun send(fav: Boolean) {
        val cfg = ImmichConfig.load(act)
        a.favorite = fav
        done()
        io.execute {
            val r = runCatching { ImmichApi(cfg).setFavorite(a.id, fav) }
            main.post {
                r.onFailure {
                    a.favorite = !fav
                    done()
                    val msg = it.message.orEmpty()
                    Toast.makeText(act.applicationContext,
                        if (msg.startsWith("Forbidden")) "The API key needs the asset.update permission for favorites" else msg,
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    if (!a.favorite) send(true)
    else MaterialAlertDialogBuilder(act)
        .setTitle("Unfavorite?")
        .setMessage("Removes “${a.name}” from your favorites in Immich.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Unfavorite") { _, _ -> send(false) }
        .show()
}

/** The phone's full screen size in pixels, portrait (width < height). */
fun screenSize(ctx: Context): Pair<Int, Int> {
    val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val (w, h) = if (Build.VERSION.SDK_INT >= 30) {
        val b = wm.maximumWindowMetrics.bounds
        b.width() to b.height()
    } else {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        m.widthPixels to m.heightPixels
    }
    return minOf(w, h) to maxOf(w, h)
}
