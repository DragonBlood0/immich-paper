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
import android.view.View
import android.widget.RemoteViews
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.VideoItem
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.PlaybackBus
import com.vidwall.app.playback.Scheduler
import com.vidwall.app.ui.EditorActivity
import com.vidwall.app.ui.MainActivity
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
            ACT_SEEK -> {
                PlaybackBus.seek(intent.getFloatExtra(EXTRA_FRACTION, 0f))
                return
            }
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
            v.volume = prefs.getFloat("vol_${v.id}", 0.2f).coerceIn(0.1f, 1f)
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
        private const val ACT_SEEK = PREFIX + "SEEK"
        private const val EXTRA_FRACTION = "fraction"
        private val SEEK_ZONES = intArrayOf(
            R.id.wSeek0, R.id.wSeek1, R.id.wSeek2, R.id.wSeek3, R.id.wSeek4,
            R.id.wSeek5, R.id.wSeek6, R.id.wSeek7, R.id.wSeek8, R.id.wSeek9,
        )

        /**
         * Move the seek strip of every placed widget to the played position (partial update: only the
         * progress bar changes). Called about once a second by the wallpaper while it is visible.
         */
        fun updateProgress(ctx: Context) {
            val app = ctx.applicationContext
            val mgr = AppWidgetManager.getInstance(app)
            val ids = mgr.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
            if (ids.isEmpty()) return
            val f = PlaybackBus.fraction(Controller.current()?.id) ?: return
            val value = (f * 1000).roundToInt()
            for (id in ids) {
                val layout = legacyLayout(mgr.getAppWidgetOptions(id))
                if (layout != R.layout.widget_large && layout != R.layout.widget_tall) continue
                val rv = RemoteViews(app.packageName, layout)
                rv.setProgressBar(R.id.wSeek, 1000, value, false)
                runCatching { mgr.partiallyUpdateAppWidget(id, rv) }
            }
        }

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
                pl != null -> "Playlist: ${pl.name}"
                video != null -> if (video.image) "Single image" else "Single video"
                else -> "Immich Paper"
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
                    // One layout per widget, picked from its current size (re-pushed when resized), so the
                    // once-a-second progress updates can merge into it.
                    val rv = build(legacyLayout(mgr.getAppWidgetOptions(id)))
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
                ctx, R.layout.widget_large, pl?.name?.let { "Playlist: $it" } ?: when { video == null -> "Immich Paper"; video.image -> "Single image"; else -> "Single video" },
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
            if (layout == R.layout.widget_large || layout == R.layout.widget_tall) {
                // Seek strip: videos only.
                // Only while this app's wallpaper is running: otherwise nothing plays and it couldn't move.
                rv.setViewVisibility(R.id.wSeekBox, if (sound && wallpaperRunning(ctx)) View.VISIBLE else View.GONE)
                val f = PlaybackBus.fraction(Controller.current()?.id) ?: 0f
                rv.setProgressBar(R.id.wSeek, 1000, (f * 1000).roundToInt(), false)
                SEEK_ZONES.forEachIndexed { i, id ->
                    rv.setOnClickPendingIntent(id, PendingIntent.getBroadcast(
                        ctx, 20 + i,
                        Intent(ctx, NowPlayingWidget::class.java).setAction(ACT_SEEK).putExtra(EXTRA_FRACTION, i / 10f),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ))
                }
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

        private fun wallpaperRunning(ctx: Context) = runCatching {
            android.app.WallpaperManager.getInstance(ctx).wallpaperInfo?.packageName == ctx.packageName
        }.getOrDefault(false)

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
            if ((layout == R.layout.widget_large || layout == R.layout.widget_tall) && Build.VERSION.SDK_INT >= 31) {
                rv.setColorStateList(R.id.wSeek, "setProgressTintList", android.content.res.ColorStateList.valueOf(main))
                rv.setColorStateList(R.id.wSeek, "setProgressBackgroundTintList", android.content.res.ColorStateList.valueOf(main and 0x00FFFFFF or 0x40000000))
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

        /**
         * Tapping the text: open the playing playlist (double tap: the playing item's editor),
         * or the current video's preview.
         */
        private fun openIntent(ctx: Context, playlistId: String?, video: VideoItem?): PendingIntent {
            if (playlistId != null) {
                return PendingIntent.getActivity(ctx, 11, WidgetTapActivity.intent(ctx), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val home = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val stack = when {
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
