package com.vidwall.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.VideoItem
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.Scheduler
import com.vidwall.app.ui.EditorActivity
import com.vidwall.app.ui.MainActivity
import com.vidwall.app.ui.PlaylistDetailActivity
import com.vidwall.app.ui.Thumbs
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Resizable "now playing" home screen widget: playlist name, video name, sound and previous/next.
 * Four layouts are picked by size (tiny row of buttons, wide row, tall, large with volume -/+).
 */
class NowPlayingWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = push(ctx, ids)

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) =
        push(ctx, intArrayOf(id))

    override fun onReceive(ctx: Context, intent: Intent) {
        val action = intent.action
        if (action == null || !action.startsWith(PREFIX)) {
            super.onReceive(ctx, intent)
            return
        }
        Store.init(ctx)
        when (action) {
            ACT_NEXT -> Controller.skip(ctx, false)
            ACT_PREV -> Controller.previous(ctx)
            ACT_MUTE -> toggleMute(ctx)
            ACT_VOL_UP -> stepVolume(ctx, +0.1f)
            ACT_VOL_DOWN -> stepVolume(ctx, -0.1f)
        }
        // Store.save() (called by the actions) refreshes every widget.
    }

    private fun toggleMute(ctx: Context) {
        val v = Controller.current() ?: return
        val prefs = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE)
        if (v.volume > 0f) {
            prefs.edit().putFloat("vol_${v.id}", v.volume).apply()
            v.volume = 0f
        } else {
            v.volume = prefs.getFloat("vol_${v.id}", 0.5f).coerceIn(0.1f, 1f)
        }
        Store.save()
    }

    private fun stepVolume(ctx: Context, delta: Float) {
        val v = Controller.current() ?: return
        v.volume = (((v.volume + delta) * 10).roundToInt() / 10f).coerceIn(0f, 1f)
        Store.save()
    }

    companion object {
        private const val PREFIX = "com.vidwall.app.widget."
        private const val ACT_NEXT = PREFIX + "NEXT"
        private const val ACT_PREV = PREFIX + "PREV"
        private const val ACT_MUTE = PREFIX + "MUTE"
        private const val ACT_VOL_UP = PREFIX + "VOL_UP"
        private const val ACT_VOL_DOWN = PREFIX + "VOL_DOWN"

        private val exec = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private var pending = false

        /** Refresh every placed widget (coalesced; safe to call often). */
        fun updateAll(ctx: Context) {
            if (pending) return
            pending = true
            val app = ctx.applicationContext
            main.postDelayed({
                pending = false
                val mgr = AppWidgetManager.getInstance(app)
                val ids = mgr.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
                if (ids.isNotEmpty()) push(app, ids)
            }, 150)
        }

        private fun push(ctx: Context, ids: IntArray) {
            val app = ctx.applicationContext
            Store.init(app)
            val s = Store.state
            val video = Controller.current(s)
            val pl = s.activePlaylist()?.takeIf { Scheduler.playlistActive(s) }
            val playlistText = when {
                pl != null -> pl.name
                video != null -> if (video.image) "Single image" else "Single video"
                else -> "Video Wallpaper"
            }
            val titleText = video?.name ?: "Nothing yet"
            val volume = video?.volume ?: 0f
            val bodyIntent = openIntent(app, pl?.id, video)
            // Thumbnail extraction is slow: do it off the main thread, then push.
            val style = WidgetStyle.load(app)
            exec.execute {
                val frame = video?.let { Thumbs.bitmap(app, it) }
                val thumb = frame?.let { rounded(it, 160) }
                val bg = if (style.videoBackground && frame != null) WidgetStyle.blurred(frame, style.blur) else null
                val look = Look(style, bg, WidgetStyle.darkContent(style, frame?.let { WidgetStyle.averageColor(it) }))
                val mgr = AppWidgetManager.getInstance(app)
                for (id in ids) {
                    val build = { layout: Int -> views(app, layout, playlistText, titleText, volume, video?.image != true, thumb, bodyIntent, look) }
                    val rv = if (Build.VERSION.SDK_INT >= 31) {
                        RemoteViews(
                            mapOf(
                                SizeF(100f, 40f) to build(R.layout.widget_tiny),
                                SizeF(230f, 40f) to build(R.layout.widget_wide),
                                SizeF(100f, 85f) to build(R.layout.widget_tall),
                                SizeF(230f, 130f) to build(R.layout.widget_large),
                            ),
                        )
                    } else {
                        build(legacyLayout(mgr.getAppWidgetOptions(id)))
                    }
                    runCatching { mgr.updateAppWidget(id, rv) }
                }
            }
        }

        /** The large layout with the current content and [style], for the appearance screen's preview. */
        fun preview(ctx: Context, style: WidgetStyle, frame: Bitmap?): RemoteViews {
            Store.init(ctx)
            val s = Store.state
            val video = Controller.current(s)
            val pl = s.activePlaylist()?.takeIf { Scheduler.playlistActive(s) }
            val bg = if (style.videoBackground && frame != null) WidgetStyle.blurred(frame, style.blur) else null
            val look = Look(style, bg, WidgetStyle.darkContent(style, frame?.let { WidgetStyle.averageColor(it) }))
            return views(
                ctx, R.layout.widget_large, pl?.name ?: when { video == null -> "Video Wallpaper"; video.image -> "Single image"; else -> "Single video" },
                video?.name ?: "Nothing yet", video?.volume ?: 0f, video?.image != true, frame?.let { rounded(it, 160) },
                openIntent(ctx, pl?.id, video), look,
            )
        }

        private fun legacyLayout(o: Bundle): Int {
            val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 60)
            return when {
                w >= 230 && h >= 130 -> R.layout.widget_large
                h >= 85 -> R.layout.widget_tall
                w >= 230 -> R.layout.widget_wide
                else -> R.layout.widget_tiny
            }
        }

        private fun views(
            ctx: Context, layout: Int, playlist: String, title: String, volume: Float, sound: Boolean,
            thumb: Bitmap?, body: PendingIntent, look: Look,
        ): RemoteViews {
            val rv = RemoteViews(ctx.packageName, layout)
            applyLook(rv, layout, look)
            val hasText = layout != R.layout.widget_tiny
            if (hasText) {
                rv.setTextViewText(R.id.wPlaylist, playlist)
                rv.setTextViewText(R.id.wTitle, title)
                rv.setOnClickPendingIntent(R.id.wBody, body)
            }
            if (layout == R.layout.widget_large) {
                val pct = (volume * 100).roundToInt()
                rv.setTextViewText(R.id.wVol, if (!sound) "Image" else if (pct == 0) "Muted" else "Volume $pct%")
                val vis = if (sound) View.VISIBLE else View.INVISIBLE
                rv.setViewVisibility(R.id.wVolDown, vis)
                rv.setViewVisibility(R.id.wVolUp, vis)
            }
            if (layout == R.layout.widget_wide || layout == R.layout.widget_large) {
                if (thumb != null) {
                    rv.setImageViewBitmap(R.id.wThumb, thumb)
                    rv.setViewVisibility(R.id.wThumb, View.VISIBLE)
                } else {
                    rv.setViewVisibility(R.id.wThumb, View.GONE)
                }
                rv.setOnClickPendingIntent(R.id.wThumb, body)
            }
            // A still image has no sound: hide the mute button (INVISIBLE keeps prev/next in place).
            rv.setViewVisibility(R.id.wMute, if (sound) View.VISIBLE else View.INVISIBLE)
            rv.setImageViewResource(R.id.wMute, if (volume > 0f) R.drawable.wg_volume_on else R.drawable.wg_volume_off)
            rv.setContentDescription(R.id.wMute, if (volume > 0f) "Mute" else "Unmute")
            rv.setOnClickPendingIntent(R.id.wPrev, action(ctx, ACT_PREV, 1))
            rv.setOnClickPendingIntent(R.id.wNext, action(ctx, ACT_NEXT, 2))
            rv.setOnClickPendingIntent(R.id.wMute, action(ctx, ACT_MUTE, 3))
            if (layout == R.layout.widget_large) {
                rv.setOnClickPendingIntent(R.id.wVolUp, action(ctx, ACT_VOL_UP, 4))
                rv.setOnClickPendingIntent(R.id.wVolDown, action(ctx, ACT_VOL_DOWN, 5))
            }
            return rv
        }

        /** Resolved appearance for one push. */
        class Look(val style: WidgetStyle, val bg: Bitmap?, val dark: Boolean)

        private fun applyLook(rv: RemoteViews, layout: Int, look: Look) {
            val st = look.style
            if (look.bg != null) {
                rv.setImageViewBitmap(R.id.wBgImg, look.bg)
                rv.setViewVisibility(R.id.wBgImg, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.wBgImg, View.GONE)
            }
            rv.setInt(R.id.wBg, "setColorFilter", st.color or (0xFF shl 24))
            rv.setFloat(R.id.wBg, "setAlpha", st.opacity / 100f)

            val main = if (look.dark) 0xDE000000.toInt() else 0xFFFFFFFF.toInt()
            val accent = if (look.dark) 0xFF4A3A8C.toInt() else 0xFFC9BFFF.toInt()
            val soft = if (look.dark) 0x99000000.toInt() else 0xB3FFFFFF.toInt()
            for (id in intArrayOf(R.id.wPrev, R.id.wMute, R.id.wNext)) rv.setInt(id, "setColorFilter", main)
            if (layout != R.layout.widget_tiny) {
                rv.setTextColor(R.id.wTitle, main)
                rv.setTextColor(R.id.wPlaylist, accent)
            }
            if (layout == R.layout.widget_large) {
                rv.setTextColor(R.id.wVol, soft)
                rv.setInt(R.id.wVolUp, "setColorFilter", main)
                rv.setInt(R.id.wVolDown, "setColorFilter", main)
            }
        }

        private fun action(ctx: Context, act: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, code,
                Intent(ctx, NowPlayingWidget::class.java).setAction(act),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /** Tapping the text: open the playing playlist, or the current video's preview. */
        private fun openIntent(ctx: Context, playlistId: String?, video: VideoItem?): PendingIntent {
            val home = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val stack = when {
                playlistId != null -> arrayOf(home, Intent(ctx, PlaylistDetailActivity::class.java).putExtra(PlaylistDetailActivity.EXTRA_ID, playlistId))
                video != null -> arrayOf(home, Intent(ctx, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, video.id))
                else -> arrayOf(home)
            }
            return PendingIntent.getActivities(ctx, 10, stack, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun rounded(src: Bitmap, size: Int): Bitmap {
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val scale = maxOf(size.toFloat() / src.width, size.toFloat() / src.height)
            val m = android.graphics.Matrix().apply {
                setScale(scale, scale)
                postTranslate((size - src.width * scale) / 2f, (size - src.height * scale) / 2f)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
            }
            val r = size * 0.16f
            Canvas(out).drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, paint)
            return out
        }
    }
}
