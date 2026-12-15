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

    override fun onDeleted(ctx: Context, ids: IntArray) {
        for (id in ids) {
            lastViews.remove(id)
            WidgetPlace.forget(ctx, id)
            WidgetStyle.forget(ctx, id)
        }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val action = intent.action
        if (action == null || !action.startsWith(PREFIX)) {
            super.onReceive(ctx, intent)
            return
        }
        Store.init(ctx)
        // Every button tap also tells us where the widget is (for the blurred / glass background).
        learnPlace(ctx, intent)
        when (action) {
            ACT_NEXT -> Controller.skip(ctx, false)
            ACT_PREV -> Controller.previous(ctx)
            ACT_MUTE -> toggleMute(ctx)
            ACT_VOL_UP -> stepVolume(ctx, +0.1f)
            ACT_VOL_DOWN -> stepVolume(ctx, -0.1f)
            ACT_LOCATE -> {
                // A tap on an empty part of the widget (its place was learned above).
                updateAll(ctx)
                return
            }
            ACT_SEEK -> {
                PlaybackBus.seek(intent.getFloatExtra(EXTRA_FRACTION, 0f))
                return
            }
        }
        // Store.save() (called by the actions) refreshes every widget.
    }

    private fun toggleMute(ctx: Context) {
        val v = Controller.current() ?: return
        if (v.image) return // an image has no sound: the button just shows "muted"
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
        private const val ACT_LOCATE = PREFIX + "LOCATE"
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
                // Only the one-item seek list reloads (a partial update would restart the scrolling title).
                val s = seek[id] ?: continue
                if (s[0] == value) continue
                s[0] = value
                runCatching { mgr.notifyAppWidgetViewDataChanged(id, R.id.wSeekList) }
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
            invalidateStyles()
            exec.execute {
                val frame = video?.let { Thumbs.bitmap(app, it) }
                val avg = frame?.let { WidgetStyle.averageColor(it) }
                val mgr = AppWidgetManager.getInstance(app)
                for (id in ids) {
                    // Each widget has its own style.
                    val style = WidgetStyle.load(app, id)
                    val bg = if (style.videoBackground && frame != null) WidgetStyle.blurred(frame, style.blur) else null
                    val dark = WidgetStyle.darkContent(style, avg)
                    val opts = options(app, id)
                    val rim = if (style.videoBackground && style.glass) sizePx(app, id, opts).let { (w, h) -> Glass.rim(w, h, radiusPx(app)) } else null
                    // The blurred / glass background goes through wBgList (see BgService), not the views.
                    if (style.videoBackground) (backgroundFor(app, id, opts, style) ?: bg)?.let { liveBg[id] = it }
                    else liveBg.remove(id)
                    val look = Look(style, null, dark, rim)
                    // The cover's corners follow the widget's own rounded corners (concentric).
                    val thumb = frame?.let { rounded(it, 320, coverRadiusFraction(app, legacyLayout(opts), opts)) }
                    val build = { layout: Int -> views(app, layout, playlistText, titleText, volume, video?.image != true, thumb, bodyIntent, look) }
                    // One layout per widget, picked from its current size (re-pushed when resized), so the
                    // once-a-second progress updates can merge into it.
                    val layout = legacyLayout(opts)
                    val rv = build(layout)
                    // Blurred background: a tap on an empty spot tells us where the widget is.
                    // Taps also report where on screen they landed: the buttons (and empty spots) are wired
                    // per widget so any normal use teaches us the widget's place — no setup step.
                    rv.setOnClickPendingIntent(R.id.wBg, tapIntent(app, ACT_LOCATE, id, R.id.wBg, 0))
                    rv.setOnClickPendingIntent(R.id.wPrev, tapIntent(app, ACT_PREV, id, R.id.wPrev, 1))
                    rv.setOnClickPendingIntent(R.id.wNext, tapIntent(app, ACT_NEXT, id, R.id.wNext, 2))
                    rv.setOnClickPendingIntent(R.id.wMute, tapIntent(app, ACT_MUTE, id, R.id.wMute, 3))
                    if (layout == R.layout.widget_large) {
                        rv.setOnClickPendingIntent(R.id.wVolUp, tapIntent(app, ACT_VOL_UP, id, R.id.wVolUp, 4))
                        rv.setOnClickPendingIntent(R.id.wVolDown, tapIntent(app, ACT_VOL_DOWN, id, R.id.wVolDown, 5))
                    }
                    if (layout == R.layout.widget_large || layout == R.layout.widget_medium || layout == R.layout.widget_tall) {
                        SEEK_ZONES.forEachIndexed { i, z ->
                            rv.setOnClickPendingIntent(z, tapIntent(app, ACT_SEEK, id, z, 10 + i) { putExtra(EXTRA_FRACTION, i / 10f) })
                        }
                    }
                    lastViews[id] = rv
                    if (layout == R.layout.widget_large || layout == R.layout.widget_medium || layout == R.layout.widget_tall) {
                        val f = PlaybackBus.fraction(Controller.current()?.id) ?: 0f
                        val (bar, track) = seekColors(style.color, dark)
                        seek[id] = intArrayOf((f * 1000).roundToInt(), bar, track)
                        rv.setViewVisibility(R.id.wSeek, View.GONE)
                        rv.setViewVisibility(R.id.wSeekList, View.VISIBLE)
                        rv.setRemoteAdapter(R.id.wSeekList, Intent(app, BgService::class.java).apply {
                            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                            putExtra(BgService.EXTRA_SEEK, true)
                            data = android.net.Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
                        })
                    } else {
                        seek.remove(id)
                    }
                    if (style.videoBackground) {
                        rv.setRemoteAdapter(R.id.wBgList, Intent(app, BgService::class.java).apply {
                            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                            data = android.net.Uri.parse(toUri(Intent.URI_INTENT_SCHEME)) // one list per widget
                        })
                        rv.setViewVisibility(R.id.wBgList, View.VISIBLE)
                    } else {
                        rv.setViewVisibility(R.id.wBgList, View.GONE)
                    }
                    runCatching { mgr.updateAppWidget(id, rv) }
                    if (style.videoBackground) runCatching { mgr.notifyAppWidgetViewDataChanged(id, R.id.wBgList) }
                    if (seek.containsKey(id)) runCatching { mgr.notifyAppWidgetViewDataChanged(id, R.id.wSeekList) }
                }
            }
        }

        /** The large layout with the current content and [style], for the appearance screen's preview. */
        fun preview(ctx: Context, style: WidgetStyle, frame: Bitmap?): RemoteViews {
            Store.init(ctx)
            val s = Store.state
            val video = Controller.current(s)
            val pl = s.activePlaylist()?.takeIf { Scheduler.playlistActive(s) }
            // The preview is about 340×170 dp.
            val d = ctx.resources.displayMetrics.density
            val pw = (340 * d).roundToInt()
            val ph = (170 * d).roundToInt()
            val bg = when {
                !style.videoBackground || frame == null -> null
                style.glass -> Glass.content(centerCrop(frame, pw, ph), pw, ph, radiusPx(ctx), style.blur)
                else -> WidgetStyle.blurred(frame, style.blur)
            }
            val rim = if (style.videoBackground && style.glass) Glass.rim(pw, ph, radiusPx(ctx)) else null
            val look = Look(style, bg, WidgetStyle.darkContent(style, frame?.let { WidgetStyle.averageColor(it) }), rim)
            return views(
                ctx, R.layout.widget_large, pl?.name?.let { "Playlist: $it" } ?: when { video == null -> "Immich Paper"; video.image -> "Single image"; else -> "Single video" },
                video?.name ?: "Nothing yet", video?.volume ?: 0f, video?.image != true, frame?.let { rounded(it, 320, coverRadiusFraction(ctx, R.layout.widget_large, null)) },
                openIntent(ctx, pl?.id, video), look,
            )
        }

        private fun legacyLayout(o: Bundle): Int {
            val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 60)
            return when {
                w >= 200 && h >= 140 -> R.layout.widget_large // cover + centred text + seek + controls with volume
                w >= 200 && h >= 80 -> R.layout.widget_medium // the same, compact (one row high)
                w >= 200 -> R.layout.widget_wide
                h >= 100 -> R.layout.widget_tall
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
                val pct = (volume * 100).roundToInt()
                val state = if (!sound) "Image" else if (pct == 0) "Muted" else "Volume $pct%"
                rv.setTextViewText(R.id.wPlaylist, "$playlist • $state")
                // Optionally hide the image / video name (the playlist line stays).
                val showName = if (sound) look.style.showVideoName else look.style.showImageName
                rv.setViewVisibility(R.id.wTitle, if (showName) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.wTitle, title)
                rv.setOnClickPendingIntent(R.id.wBody, body)
            }
            if (layout == R.layout.widget_large || layout == R.layout.widget_medium || layout == R.layout.widget_tall) {
                // Seek strip: videos only.
                // Only while this app's wallpaper is running: otherwise nothing plays and it couldn't move.
                rv.setViewVisibility(R.id.wSeekBox, if (look.style.showSeek && sound && wallpaperRunning(ctx)) View.VISIBLE else View.GONE)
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
                val vis = if (sound) View.VISIBLE else View.INVISIBLE
                rv.setViewVisibility(R.id.wVolDown, vis)
                rv.setViewVisibility(R.id.wVolUp, vis)
            }
            if (layout == R.layout.widget_wide || layout == R.layout.widget_medium || layout == R.layout.widget_large) {
                if (thumb != null) {
                    rv.setImageViewBitmap(R.id.wThumb, thumb)
                    rv.setViewVisibility(R.id.wThumb, View.VISIBLE)
                } else {
                    rv.setViewVisibility(R.id.wThumb, View.GONE)
                }
                rv.setOnClickPendingIntent(R.id.wThumb, body)
            }
            // The big round button is always the mute button; a still image has no sound, so it shows muted.
            val audible = sound && volume > 0f
            rv.setImageViewResource(R.id.wMute, if (audible) R.drawable.wg_volume_on else R.drawable.wg_volume_off)
            rv.setContentDescription(R.id.wMute, if (!sound) "Muted (image)" else if (audible) "Mute" else "Unmute")
            rv.setOnClickPendingIntent(R.id.wMute, action(ctx, ACT_MUTE, 3))
            rv.setOnClickPendingIntent(R.id.wPrev, action(ctx, ACT_PREV, 1))
            rv.setOnClickPendingIntent(R.id.wNext, action(ctx, ACT_NEXT, 2))
            if (layout == R.layout.widget_large) {
                rv.setOnClickPendingIntent(R.id.wVolUp, action(ctx, ACT_VOL_UP, 4))
                rv.setOnClickPendingIntent(R.id.wVolDown, action(ctx, ACT_VOL_DOWN, 5))
            }
            return rv
        }

        private fun wallpaperRunning(ctx: Context) = runCatching {
            android.app.WallpaperManager.getInstance(ctx).wallpaperInfo?.packageName == ctx.packageName
        }.getOrDefault(false)

        // ---- Blurred background from the wallpaper as shown -------------------------------------------

        /** Latest small copy of the wallpaper as shown, and the image id it shows (null: a video). */
        @Volatile private var shot: Bitmap? = null
        @Volatile private var shotStill: String? = null

        fun hasShotOf(stillId: String) = shot != null && shotStill == stillId

        /** Each widget's seek strip: progress (0..1000), bar colour, track colour. Served by [BgService]. */
        private val seek = java.util.concurrent.ConcurrentHashMap<Int, IntArray>()

        fun seekState(id: Int): IntArray? = seek[id]

        /** Seek colours for light or dark content: the played part and the track. */
        private fun seekColors(color: Int, dark: Boolean): Pair<Int, Int> {
            val main = if (dark) 0xFF1B1B1F.toInt() else 0xFFE3E2E9.toInt()
            return WidgetStyle.accent(color, dark) to (main and 0x00FFFFFF or 0x40000000)
        }

        /** Widgets whose background is being sent directly during a swipe. */
        private val swiped = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        /** Frees the direct picture once the list takes over again. */
        private val TINY: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

        /** Each widget's latest live background, served by [BgService]. */
        private val liveBg = java.util.concurrent.ConcurrentHashMap<Int, Bitmap>()

        fun liveBackground(id: Int): Bitmap? = liveBg[id]

        private val scrollEnd = Runnable { shot?.let { onWallpaperShotAgain(it) } }
        @Volatile private var appCtx: Context? = null

        private fun onWallpaperShotAgain(b: Bitmap) {
            appCtx?.let { onWallpaperShot(it, b, shotStill, scrolling = true) }
        }

        /**
         * The home screen is being swiped (the wallpaper's scroll offset changed): re-cut every widget's
         * background at its new place from the latest snapshot, so the glass stays "over" the wallpaper.
         */
        fun onScroll(ctx: Context) {
            val b = shot ?: return
            appCtx = ctx.applicationContext
            onWallpaperShot(ctx, b, shotStill, scrolling = true)
            // Busy frames are dropped: make sure the final position is drawn once the swipe settles.
            main.removeCallbacks(scrollEnd)
            main.postDelayed(scrollEnd, 140) // once settled: full quality at the exact place
        }

        /** When each widget's background was last refreshed (for its own speed setting). */
        private val lastBg = java.util.concurrent.ConcurrentHashMap<Int, Long>()

        /** True while a snapshot is being cut up and sent: newer ones are dropped meanwhile (no backlog). */
        private val shotBusy = java.util.concurrent.atomic.AtomicBoolean(false)
        /** Every placed widget's style, re-read at most twice a second (snapshots come many times a second). */
        @Volatile private var styleCache: Map<Int, WidgetStyle>? = null
        @Volatile private var styleAt = 0L

        private fun invalidateStyles() { styleCache = null }

        private fun styles(ctx: Context): Map<Int, WidgetStyle> {
            val now = android.os.SystemClock.uptimeMillis()
            styleCache?.takeIf { now - styleAt < 500 }?.let { return it }
            val app = ctx.applicationContext
            val ids = AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
            return ids.associateWith { WidgetStyle.load(app, it) }.also { styleCache = it; styleAt = now }
        }

        /** Long side of the wallpaper snapshot: glass bends detail, so it gets a sharper copy. */
        fun shotSize(ctx: Context): Int = if (styles(ctx).values.any { it.videoBackground && it.glass }) 640 else 480

        /** How often the wallpaper sends a snapshot: the fastest any widget asks for. */
        fun shotIntervalMs(ctx: Context): Long = styles(ctx).values.filter { it.videoBackground }.minOfOrNull {
            when (it.liveRate) {
                "saver" -> 1000L
                "balanced" -> 200L
                else -> 66L // smooth: about 15 a second
            }
        } ?: 1000L

        /** Whether any placed widget uses the blurred background (the wallpaper only snapshots then). */
        fun wantsWallpaperShots(ctx: Context): Boolean {
            if (shotBusy.get()) return false
            return styles(ctx).values.any { it.videoBackground }
        }

        /** A new snapshot from the wallpaper: re-blur each widget's own part of it (partial update). */
        fun onWallpaperShot(ctx: Context, bmp: Bitmap, stillId: String?, scrolling: Boolean = false) {
            shot = bmp
            shotStill = stillId
            val app = ctx.applicationContext
            // Latest wins: while one frame is being made, remember that another is wanted and make it
            // right after (with whatever is newest then) — no backlog, and nothing dropped mid-swipe.
            if (!shotBusy.compareAndSet(false, true)) {
                if (scrolling) again = true
                return
            }
            runShot(app, scrolling)
        }

        @Volatile private var again = false

        private fun runShot(app: Context, scrolling: Boolean) {
            exec.execute {
              try {
                val mgr = AppWidgetManager.getInstance(app)
                val now = android.os.SystemClock.uptimeMillis()
                for ((id, style) in styles(app)) {
                    if (!style.videoBackground) continue
                    // A widget set to a slower speed than the snapshots skips some of them.
                    val every = when (style.liveRate) { "saver" -> 1000L; "balanced" -> 200L; else -> 0L }
                    if (!scrolling && every > 0 && now - (lastBg[id] ?: 0L) < every - 30) continue
                    lastBg[id] = now
                    val opts = options(app, id)
                    val bg = backgroundFor(app, id, opts, style) ?: continue
                    liveBg[id] = bg
                    if (WidgetPlace.moving()) {
                        // Mid-swipe the list is too slow for the launcher to keep up with: send the picture
                        // straight into the widget for now (the title may restart once; it's moving anyway).
                        val rv = RemoteViews(app.packageName, legacyLayout(opts))
                        rv.setImageViewBitmap(R.id.wBgImg, bg)
                        rv.setViewVisibility(R.id.wBgImg, View.VISIBLE)
                        rv.setViewVisibility(R.id.wBgList, View.INVISIBLE)
                        runCatching { mgr.partiallyUpdateAppWidget(id, rv) }
                        swiped.add(id)
                    } else {
                        if (swiped.remove(id)) {
                            // Swipe over: back to the list (the title keeps scrolling from here on).
                            val rv = RemoteViews(app.packageName, legacyLayout(opts))
                            rv.setImageViewBitmap(R.id.wBgImg, TINY)
                            rv.setViewVisibility(R.id.wBgImg, View.GONE)
                            rv.setViewVisibility(R.id.wBgList, View.VISIBLE)
                            runCatching { mgr.partiallyUpdateAppWidget(id, rv) }
                        }
                        // Only the one-item background list reloads: the title keeps scrolling.
                        runCatching { mgr.notifyAppWidgetViewDataChanged(id, R.id.wBgList) }
                    }
                }
              } finally {
                if (again) {
                    again = false
                    runShot(app, true) // still busy: go straight on to the newest position
                } else {
                    shotBusy.set(false)
                }
              }
            }
        }

        /**
         * The part of the wallpaper behind widget [id], blurred. Uses the place learned from a tap; until
         * then, a guess in the middle of the screen with the widget's shape. Null with no snapshot yet.
         */
        private fun backgroundFor(ctx: Context, id: Int, opts: Bundle, style: WidgetStyle): Bitmap? {
            val src = shot ?: return null
            val (dw, dh) = WidgetPlace.screen(ctx)
            val sx = src.width.toFloat() / dw
            val sy = src.height.toFloat() / dh
            val r = WidgetPlace.get(ctx, id)?.takeIf { it.dw == dw && it.dh == dh }?.let { WidgetPlace.current(it) } ?: run {
                val d = ctx.resources.displayMetrics.density
                val portrait = dh >= dw
                val wDp = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 300)
                val hDp = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
                val w = (wDp * d).toInt().coerceIn(1, dw)
                val h = (hDp * d).toInt().coerceIn(1, dh)
                android.graphics.Rect((dw - w) / 2, (dh - h) / 2, (dw + w) / 2, (dh + h) / 2)
            }
            // Entirely off screen (on another page): nothing to show.
            if (r.right <= 0 || r.left >= dw || r.bottom <= 0 || r.top >= dh) return null
            val w = (r.width() * sx).roundToInt().coerceAtLeast(1)
            val h = (r.height() * sy).roundToInt().coerceAtLeast(1)
            return runCatching {
                // Cut the widget's part out (it may hang off the screen edge mid-swipe).
                val crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                // Past the screen edge, repeat the edge pixels (never black, even if the guess runs ahead).
                val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
                    shader = android.graphics.BitmapShader(src, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply {
                        setLocalMatrix(android.graphics.Matrix().apply { setTranslate(-r.left * sx, -r.top * sy) })
                    }
                }
                android.graphics.Canvas(crop).drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                // Mid-swipe the launcher can't redraw the widget as often as it moves, so a sharp picture
                // would trail and snap back (jitter). Smear it sideways instead: a sideways smear looks the
                // same wherever it lands, so it stays steady; full detail returns once the swipe settles.
                if (WidgetPlace.moving()) smearSideways(crop)
                if (style.glass) Glass.content(crop, r.width(), r.height(), radiusPx(ctx), style.blur, fast = WidgetPlace.moving())
                else WidgetStyle.blurred(crop, style.blur)
            }.getOrNull()
        }

        /** Strong horizontal box blur, in place (two passes, radius a third of the width). */
        private fun smearSideways(b: Bitmap) {
            val w = b.width
            val h = b.height
            if (w < 3) return
            val px = IntArray(w * h)
            b.getPixels(px, 0, w, 0, 0, w, h)
            val r = (w / 3).coerceAtLeast(1)
            val tmp = IntArray(w)
            repeat(2) {
                for (y in 0 until h) {
                    val o = y * w
                    var sr = 0; var sg = 0; var sb = 0
                    // Window [x - r, x + r], edges repeated.
                    for (k in -r..r) {
                        val c = px[o + k.coerceIn(0, w - 1)]
                        sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
                    }
                    val n = 2 * r + 1
                    for (x in 0 until w) {
                        tmp[x] = (0xFF shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
                        val out = px[o + (x - r).coerceIn(0, w - 1)]
                        val inn = px[o + (x + r + 1).coerceIn(0, w - 1)]
                        sr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                        sg += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                        sb += (inn and 0xFF) - (out and 0xFF)
                    }
                    System.arraycopy(tmp, 0, px, o, w)
                }
            }
            b.setPixels(px, 0, w, 0, 0, w, h)
        }

        /** The middle of [b] with the shape [w]×[h]. */
        private fun centerCrop(b: Bitmap, w: Int, h: Int): Bitmap {
            val target = w.toFloat() / h
            return if (b.width.toFloat() / b.height > target) {
                val cw = (b.height * target).roundToInt().coerceIn(1, b.width)
                Bitmap.createBitmap(b, (b.width - cw) / 2, 0, cw, b.height)
            } else {
                val ch = (b.width / target).roundToInt().coerceIn(1, b.height)
                Bitmap.createBitmap(b, 0, (b.height - ch) / 2, b.width, ch)
            }
        }

        private fun radiusPx(ctx: Context) = ctx.resources.getDimension(R.dimen.widget_radius)

        /** The widget's size on screen in pixels: exact once tapped, else from the launcher's size in dp. */
        private fun sizePx(ctx: Context, id: Int, opts: Bundle): Pair<Int, Int> {
            val (dw, dh) = WidgetPlace.screen(ctx)
            WidgetPlace.get(ctx, id)?.takeIf { it.dw == dw && it.dh == dh }?.rect?.let { return it.width() to it.height() }
            val d = ctx.resources.displayMetrics.density
            val portrait = dh >= dw
            val wDp = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 300)
            val hDp = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
            return (wDp * d).roundToInt().coerceAtLeast(8) to (hDp * d).roundToInt().coerceAtLeast(8)
        }

        /**
         * The launcher's size info for widget [id]. Some launchers (e.g. Lawnchair) send none at all: then
         * use the size a tap on the widget revealed, or else the 4×2 size the widget is designed for.
         */
        fun options(ctx: Context, id: Int): Bundle {
            val app = ctx.applicationContext
            val o = Bundle(AppWidgetManager.getInstance(app).getAppWidgetOptions(id))
            if (o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) > 0) return o
            val d = app.resources.displayMetrics.density
            val (dw, dh) = WidgetPlace.screen(app)
            val place = WidgetPlace.get(app, id)?.takeIf { it.dw == dw && it.dh == dh }
            val wDp = place?.let { it.rect.width() / d } ?: (minOf(dw, dh) / d * 0.92f)
            val hDp = place?.let { it.rect.height() / d } ?: 222f
            for (k in arrayOf(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)) o.putInt(k, wDp.roundToInt())
            for (k in arrayOf(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)) o.putInt(k, hDp.roundToInt())
            o.putBoolean(GUESSED_SIZE, place == null)
            return o
        }

        /** In [options]: the size is only a guess (no launcher info and no tap yet). */
        private const val GUESSED_SIZE = "vidwall.guessedSize"

        private const val EXTRA_VIEW = "view"

        /** The views last sent to each widget: laid out again to find where a tapped button sits in it. */
        private val lastViews = java.util.concurrent.ConcurrentHashMap<Int, RemoteViews>()

        /**
         * A button's action for widget [id] that also carries where the tap was. Mutable so the launcher
         * can add the tapped view's screen bounds; the target is our own receiver, so that's safe.
         */
        private fun tapIntent(ctx: Context, act: String, id: Int, view: Int, slot: Int, extra: Intent.() -> Unit = {}): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, 100_000 + id * 32 + slot,
                Intent(ctx, NowPlayingWidget::class.java).setAction(act)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(EXTRA_VIEW, view).apply(extra),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /**
         * Android never says where a widget is on the screen, but a tap carries the screen bounds of the
         * view tapped. Lay out the same views at the widget's size to see where that view sits inside it,
         * and from that, where the whole widget is. Runs on every tap, so a moved widget is picked up again.
         */
        private fun learnPlace(ctx: Context, intent: Intent) {
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
            val vid = intent.getIntExtra(EXTRA_VIEW, 0)
            val b = intent.sourceBounds ?: return
            if (id == 0 || vid == 0 || b.isEmpty) return
            if (vid == R.id.wBg) { WidgetPlace.save(ctx, id, b); return } // the whole widget
            val rv = lastViews[id] ?: return
            val app = ctx.applicationContext
            runCatching {
                val (w, h) = launcherSizePx(app, options(app, id))
                val root = rv.apply(app, android.widget.FrameLayout(app))
                root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, w, h)
                val t = root.findViewById<View>(vid) ?: return
                if (t.width <= 0 || t.height <= 0) return
                var x = 0f
                var y = 0f
                var v: View = t
                while (v !== root) {
                    x += v.left
                    y += v.top
                    v = v.parent as? View ?: return
                }
                // If the launcher draws the widget scaled, the tapped view's real size tells us by how much.
                val scale = b.width().toFloat() / t.width
                val left = b.left - x * scale
                val top = b.top - y * scale
                WidgetPlace.save(app, id, android.graphics.Rect(left.roundToInt(), top.roundToInt(), (left + w * scale).roundToInt(), (top + h * scale).roundToInt()))
            }.onFailure { android.util.Log.w("NowPlayingWidget", "couldn't place widget", it) }
        }

        /** The widget's size from the launcher's numbers (portrait: min width × max height). */
        private fun launcherSizePx(ctx: Context, opts: Bundle): Pair<Int, Int> {
            val (dw, dh) = WidgetPlace.screen(ctx)
            val d = ctx.resources.displayMetrics.density
            val portrait = dh >= dw
            // Android 12+: the launcher lists the exact sizes it may show the widget at. Take the one for this
            // orientation's width with the smallest height (the larger ones are for other screen setups).
            if (Build.VERSION.SDK_INT >= 31) {
                @Suppress("DEPRECATION")
                val sizes = opts.getParcelableArrayList<android.util.SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                val target = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
                sizes?.filter { kotlin.math.abs(it.width - target) < 2f }?.minByOrNull { it.height }?.let {
                    return (it.width * d).roundToInt().coerceAtLeast(8) to (it.height * d).roundToInt().coerceAtLeast(8)
                }
            }
            val wDp = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 300)
            val hDp = opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
            return (wDp * d).roundToInt().coerceAtLeast(8) to (hDp * d).roundToInt().coerceAtLeast(8)
        }

        fun ids(ctx: Context): IntArray {
            val app = ctx.applicationContext
            return AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
        }

        /** A short description to tell placed widgets apart: its size and, once known, where it is. */
        fun describe(ctx: Context, id: Int): String {
            val app = ctx.applicationContext
            val opts = options(app, id)
            val kind = when (legacyLayout(opts)) {
                R.layout.widget_large -> "large"
                R.layout.widget_medium -> "one row"
                R.layout.widget_wide -> "short"
                R.layout.widget_tall -> "narrow"
                else -> "tiny"
            }
            val (_, dh) = WidgetPlace.screen(app)
            val where = WidgetPlace.get(app, id)?.rect?.let {
                val c = it.centerY().toFloat() / dh
                when { c < 0.36f -> ", near the top"; c > 0.64f -> ", near the bottom"; else -> ", in the middle" }
            } ?: ""
            return kind + where
        }

        /** Resolved appearance for one push. */
        class Look(val style: WidgetStyle, val bg: Bitmap?, val dark: Boolean, val rim: Bitmap? = null)

        private fun applyLook(rv: RemoteViews, layout: Int, look: Look) {
            val st = look.style
            if (look.bg != null) {
                rv.setImageViewBitmap(R.id.wBgImg, look.bg)
                rv.setViewVisibility(R.id.wBgImg, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.wBgImg, View.GONE)
            }
            if (look.rim != null) {
                rv.setImageViewBitmap(R.id.wGlass, look.rim)
                rv.setViewVisibility(R.id.wGlass, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.wGlass, View.GONE)
            }
            rv.setInt(R.id.wBg, "setColorFilter", st.color or (0xFF shl 24))
            rv.setFloat(R.id.wBg, "setAlpha", st.opacity / 100f)

            // Symfonium-like palette: near-white title, grey subtitle, muted skip icons, light-blue round button.
            val main = if (look.dark) 0xFF1B1B1F.toInt() else 0xFFE3E2E9.toInt()
            val soft = if (look.dark) 0xFF44474F.toInt() else 0xFFC5C6D0.toInt()
            val icons = if (look.dark) 0xFF5E6068.toInt() else 0xFFA3A5AE.toInt()
            // The round button follows the chosen colour (light blue on the default slate blue).
            val circle = WidgetStyle.accent(st.color, look.dark)
            val onCircle = WidgetStyle.onAccent(st.color, look.dark)
            for (id in intArrayOf(R.id.wPrev, R.id.wNext)) rv.setInt(id, "setColorFilter", icons)
            rv.setInt(R.id.wMute, "setColorFilter", onCircle)
            if (Build.VERSION.SDK_INT >= 31) rv.setColorStateList(R.id.wMute, "setBackgroundTintList", android.content.res.ColorStateList.valueOf(circle))
            if (layout != R.layout.widget_tiny) {
                rv.setTextColor(R.id.wTitle, main)
                rv.setTextColor(R.id.wPlaylist, soft)
            }
            if ((layout == R.layout.widget_large || layout == R.layout.widget_medium || layout == R.layout.widget_tall) && Build.VERSION.SDK_INT >= 31) {
                rv.setColorStateList(R.id.wSeek, "setProgressTintList", android.content.res.ColorStateList.valueOf(circle))
                rv.setColorStateList(R.id.wSeek, "setProgressBackgroundTintList", android.content.res.ColorStateList.valueOf(main and 0x00FFFFFF or 0x40000000))
            }
            if (layout == R.layout.widget_large) {
                rv.setInt(R.id.wVolUp, "setColorFilter", icons)
                rv.setInt(R.id.wVolDown, "setColorFilter", icons)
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

        /**
         * Corner radius of the cover as a fraction of its side, so it is concentric with the widget's corners:
         * the widget's radius minus the padding around the cover, at the size the cover is shown.
         */
        private fun coverRadiusFraction(ctx: Context, layout: Int, opts: Bundle?): Float {
            val dm = ctx.resources.displayMetrics
            val widgetR = ctx.resources.getDimension(R.dimen.widget_radius) / dm.density
            val (pad, maxSide) = when (layout) {
                R.layout.widget_wide -> 8f to 72f
                R.layout.widget_medium -> 8f to 100f
                else -> 10f to 100f
            }
            val h = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)?.takeIf { it > 0 }?.toFloat() ?: 180f
            val side = (h - 2 * pad).coerceIn(24f, maxSide)
            val r = (widgetR - pad).coerceAtLeast(4f)
            return (r / side).coerceIn(0.04f, 0.5f)
        }

        private fun rounded(src: Bitmap, size: Int, radiusFraction: Float = 0.08f): Bitmap {
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val scale = maxOf(size.toFloat() / src.width, size.toFloat() / src.height)
            val m = android.graphics.Matrix().apply {
                setScale(scale, scale)
                postTranslate((size - src.width * scale) / 2f, (size - src.height * scale) / 2f)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
            }
            val r = size * radiusFraction
            Canvas(out).drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, paint)
            return out
        }
    }
}
