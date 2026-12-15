package com.vidwall.app.wallpaper

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import com.vidwall.app.data.Store
import com.vidwall.app.model.PlayOrder
import com.vidwall.app.model.VideoItem
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.PlaybackBus
import com.vidwall.app.widget.NowPlayingWidget
import com.vidwall.app.playback.Scheduler
import com.vidwall.app.playback.Scheduler.Plan
import com.vidwall.app.render.ImageLoader
import com.vidwall.app.render.VideoRenderer
import java.util.concurrent.Executors

class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    inner class VideoEngine : Engine() {
        private val main = Handler(Looper.getMainLooper())
        private var renderer: VideoRenderer? = null
        private var decoderSurface: Surface? = null
        private var player: MediaPlayer? = null
        /** The current item is an image that is shown (or being decoded). */
        private var imageShown = false
        private var loadToken = 0
        private var prepared = false
        private var current: VideoItem? = null
        private var plan = Plan.LOOP_FOREVER
        /** Wall-clock start of the current video, used for the change interval. */
        private var startedAt = 0L
        private var visibleNow = false
        private var errorStreak = 0
        private var lastMinuteChecked = -1
        /**
         * Whether the video should start over at its end. Android's own looping only knows whole videos,
         * so it is used only when the whole video plays; a section is looped by [sectionWatch].
         */
        private var loopWanted = true
        /** Jumps back to the section start (or ends the item) when a trimmed video reaches its section end. */
        private val sectionWatch = object : Runnable {
            override fun run() {
                val p = player
                val v = current
                if (p != null && prepared && v != null && v.trimmed) {
                    val pos = runCatching { p.currentPosition.toLong() }.getOrDefault(0L)
                    if (runCatching { p.isPlaying }.getOrDefault(false) && pos >= v.sectionEnd() - 40) onCompleted()
                    main.postDelayed(this, 80)
                }
            }
        }
        private lateinit var gestures: GestureDetector
        private val power by lazy { getSystemService(POWER_SERVICE) as android.os.PowerManager }
        private var screenReceiver: android.content.BroadcastReceiver? = null

        private val storeListener: () -> Unit = { sync() }
        /** The widget's seek strip: jump the video to a fraction of its length. */
        private val seeker: (Float) -> Unit = { f ->
            main.post {
                val p = player
                val v = current
                if (p != null && v != null && prepared && p.duration > 0) {
                    // Within the chosen section.
                    val start = if (v.trimmed) v.sectionStart() else 0L
                    val len = if (v.trimmed) v.playLengthMs else p.duration.toLong()
                    seek(p, start + (f * len).toLong())
                    publishProgress()
                }
            }
        }

        private fun seek(p: MediaPlayer, ms: Long) {
            runCatching { p.seekTo(ms, MediaPlayer.SEEK_CLOSEST) }
        }
        private val tick = object : Runnable {
            override fun run() {
                onTick()
                main.postDelayed(this, 1000)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            Store.init(applicationContext)
            Store.addListener(storeListener)
            PlaybackBus.addSeeker(seeker)
            gestures = GestureDetector(applicationContext, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (Store.state.doubleTapNext) advance(false)
                    return true
                }
            })
            setTouchEventsEnabled(Store.state.doubleTapNext)
            screenReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: android.content.Intent) { updateRunState() }
            }.also {
                registerReceiver(it, android.content.IntentFilter().apply {
                    addAction(android.content.Intent.ACTION_SCREEN_OFF)
                    addAction(android.content.Intent.ACTION_SCREEN_ON)
                })
            }
            renderer = VideoRenderer { s ->
                decoderSurface = s
                player?.setSurface(s)
                sync()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            renderer?.attachWindow(holder.surface, width, height)
            // After a rotation the new buffer size can lag behind: draw a still image again once it has settled.
            main.postDelayed({ renderer?.redraw() }, 150)
            main.postDelayed({ renderer?.redraw() }, 600)
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            renderer?.redraw()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            renderer?.detachWindowBlocking()
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            visibleNow = visible
            main.removeCallbacks(shotLoop)
            if (visible && !isPreview) main.postDelayed(shotLoop, 300)
            if (visible) {
                sync()
                // A still image is not redrawn by new frames: draw it again now (and once more after
                // layout settles), so it is right after rotating or coming back from an app.
                renderer?.redraw()
                main.postDelayed({ if (visibleNow) renderer?.redraw() }, 250)
            }
            updateRunState()
        }

        /** The playing playlist keeps running behind apps (muted). */
        private fun backgroundMode(): Boolean {
            val s = Store.state
            return Scheduler.playlistActive(s) && s.activePlaylist()?.background == true
        }

        /** Should the video be playing right now: visible, or in background mode with the screen on. */
        private fun shouldPlay() = visibleNow || (backgroundMode() && power.isInteractive)

        /** Start or pause the player, the timer and the sound to match visibility and the background setting. */
        private fun updateRunState() {
            main.removeCallbacks(tick)
            if (visibleNow || backgroundMode()) main.post(tick) // background: the interval keeps counting
            applyVolume()
            val p = player ?: return
            if (!prepared) return
            runCatching {
                // pause() on a player that never started is an error (-38): only pause a playing one.
                if (shouldPlay()) { if (!p.isPlaying) p.start() } else if (p.isPlaying) p.pause()
            }
        }

        /** Home screen pages being swiped: move the widgets' blurred / glass backgrounds along. */
        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            super.onOffsetsChanged(xOffset, yOffset, xStep, yStep, xPixels, yPixels)
            if (isPreview) return
            val moved = xOffset != com.vidwall.app.widget.WidgetPlace.xOffset
            com.vidwall.app.widget.WidgetPlace.setOffset(xOffset, xStep)
            if (moved && visibleNow) NowPlayingWidget.onScroll(applicationContext)
        }

        override fun onTouchEvent(event: MotionEvent) {
            if (Store.state.doubleTapNext) gestures.onTouchEvent(event)
        }

        override fun onDestroy() {
            Store.removeListener(storeListener)
            PlaybackBus.removeSeeker(seeker)
            screenReceiver?.let { runCatching { unregisterReceiver(it) } }
            screenReceiver = null
            main.removeCallbacksAndMessages(null)
            releasePlayer()
            renderer?.release()
            renderer = null
            super.onDestroy()
        }

        // ------------------------------------------------------------------------------

        /** Bring playback in line with the stored state. */
        private fun sync() {
            if (decoderSurface == null || renderer == null) return
            val s = Store.state
            setTouchEventsEnabled(s.doubleTapNext)
            if (Controller.ensurePlaylistCurrent(s)) Store.save()
            val target = Controller.current(s)
            if (target == null) {
                releasePlayer()
                current = null
                renderer?.clear()
                return
            }
            val newPlan = Scheduler.plan(s, target)
            if (current?.id == target.id && (player != null || imageShown)) {
                current = target
                renderer?.setVideo(target, newVideo = false) // placement may have been edited
                applyVolume()
                if (newPlan != plan) {
                    plan = newPlan
                }
                applyLooping() // the section may have been edited too
                player?.let { p ->
                    if (prepared && target.trimmed) {
                        val pos = runCatching { p.currentPosition.toLong() }.getOrDefault(0L)
                        if (pos < target.sectionStart() || pos >= target.sectionEnd()) seek(p, target.sectionStart())
                        main.removeCallbacks(sectionWatch); main.post(sectionWatch)
                    }
                }
                updateRunState() // the background setting may have changed
                return
            }
            play(target, newPlan)
        }

        private fun play(v: VideoItem, p: Plan) {
            releasePlayer()
            current = v
            plan = p
            startedAt = SystemClock.elapsedRealtime()
            renderer?.setVideo(v, newVideo = true)
            if (v.image) {
                showImage(v)
                return
            }
            val mp = MediaPlayer()
            player = mp
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                mp.setDataSource(applicationContext, Uri.parse(v.uri))
                mp.setSurface(decoderSurface)
                applyLooping()
                applyVolume()
                mp.setOnPreparedListener {
                    if (player !== it) return@setOnPreparedListener
                    prepared = true
                    errorStreak = 0
                    if (v.durationMs <= 0 && it.duration > 0) v.durationMs = it.duration.toLong()
                    applyLooping()
                    if (v.trimmed) {
                        seek(it, v.sectionStart())
                        main.removeCallbacks(sectionWatch)
                        main.post(sectionWatch)
                    }
                    if (shouldPlay()) it.start()
                }
                mp.setOnVideoSizeChangedListener { m, w, h ->
                    if (player === m && v.width <= 0 && w > 0 && h > 0) renderer?.setVideoSize(w, h)
                }
                mp.setOnCompletionListener { if (player === it) onCompleted() }
                mp.setOnErrorListener { m, what, extra ->
                    Log.w(TAG, "playback error $what/$extra for ${v.name}")
                    if (player === m) onPlaybackError()
                    true
                }
                mp.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "cannot open ${v.name}", e)
                onPlaybackError()
            }
        }

        private fun applyVolume() {
            val vol = if (visibleNow) current?.volume ?: 0f else 0f // muted while hidden (background mode)
            runCatching { player?.setVolume(vol, vol) }
        }

        private fun applyLooping() {
            val p = player ?: return
            val interval = Store.state.activePlaylist()?.intervalMs ?: Long.MAX_VALUE
            loopWanted = when (plan) {
                Plan.PLAY_ONCE -> false
                Plan.LOOP_THEN_FINISH -> SystemClock.elapsedRealtime() - startedAt < interval
                else -> true
            }
            // A section loops by seeking back (sectionWatch / onCompleted), never with the player's own loop.
            p.isLooping = loopWanted && current?.trimmed != true
        }

        /** Tell the widget how far the video is (only from the visible engine, about once a second). */
        private fun publishProgress() {
            val p = player ?: return
            if (!prepared || !visibleNow || isPreview) return
            val dur = runCatching { p.duration.toLong() }.getOrDefault(0L)
            if (dur <= 0) return
            val pos = runCatching { p.currentPosition.toLong() }.getOrDefault(0L)
            val v = current
            // The widget shows progress through the section that plays.
            if (v != null && v.trimmed) PlaybackBus.publish(v.id, pos - v.sectionStart(), v.playLengthMs)
            else PlaybackBus.publish(v?.id, pos, dur)
            NowPlayingWidget.updateProgress(applicationContext)
        }

        /** Feed the widgets' blurred background with what the wallpaper really shows (visible only). */
        private fun publishSnapshot() {
            if (!visibleNow || isPreview) return
            if (!NowPlayingWidget.wantsWallpaperShots(applicationContext)) return
            val still = if (imageShown) current?.id else null
            if (still != stillSeen) { stillSeen = still; stillSince = SystemClock.elapsedRealtime() }
            // A still image needs copying only once, but keep going briefly while it is first drawn.
            if (still != null && NowPlayingWidget.hasShotOf(still) &&
                SystemClock.elapsedRealtime() - stillSince > 1500) return
            renderer?.snapshot(NowPlayingWidget.shotSize(applicationContext)) { bmp -> if (bmp != null) NowPlayingWidget.onWallpaperShot(applicationContext, bmp, still) }
        }

        private var stillSeen: String? = null
        private var stillSince = 0L

        /** Snapshots for the widgets' blurred background, at the speed chosen in Widget appearance. */
        private val shotLoop = object : Runnable {
            override fun run() {
                publishSnapshot()
                if (visibleNow) main.postDelayed(this, NowPlayingWidget.shotIntervalMs(applicationContext))
            }
        }

        private fun onTick() {
            publishProgress()
            val s = Store.state
            val p = player
            if (p == null && !imageShown) return
            if (!Scheduler.playlistActive(s)) return
            val pl = s.activePlaylist()!!
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val interval = pl.intervalMs
            when (plan) {
                Plan.SWITCH_AT_INTERVAL -> if (elapsed >= interval) { advance(false); return }
                Plan.SWITCH_AT_LIMIT -> if (elapsed >= Scheduler.cutAfterMs(pl)) { advance(false); return }
                Plan.LOOP_THEN_FINISH -> if (p != null && elapsed >= interval && loopWanted) {
                    loopWanted = false
                    p.isLooping = false
                }
                else -> Unit
            }
            // Time of day: leave a video once its time window is over (unless it is playing in full).
            if (pl.order == PlayOrder.TIME_OF_DAY && plan != Plan.PLAY_ONCE) {
                val minute = Scheduler.nowMinute()
                if (minute != lastMinuteChecked) {
                    lastMinuteChecked = minute
                    val cur = current
                    if (cur != null && !Scheduler.isEligibleNow(pl, cur.id, minute)) advance(false)
                }
            }
        }

        /** The video (or its section) reached the end: start over, or go to the next item. */
        private fun onCompleted() {
            val start = current?.sectionStart() ?: 0L
            if (loopWanted || (plan != Plan.LOOP_THEN_FINISH && plan != Plan.PLAY_ONCE)) {
                player?.let { seek(it, start); if (shouldPlay()) it.start() }
            } else {
                advance(false)
            }
        }

        private fun onPlaybackError() {
            releasePlayer()
            errorStreak++
            if (Scheduler.playlistActive(Store.state) && errorStreak < 5) {
                main.postDelayed({ advance(false) }, 1500)
            } else if (errorStreak < 8) {
                // Single video: storage may not be ready yet (e.g. right after boot). Retry, backing off.
                main.postDelayed({ if (player == null) { current = null; sync() } }, 2000L * errorStreak)
            }
        }

        private fun advance(random: Boolean) {
            val before = current?.id
            val next = Controller.skip(applicationContext, random)
            if (next != null && next.id == before) {
                // Only one playable video: start its time slot over.
                startedAt = SystemClock.elapsedRealtime()
                val p = player
                if (p == null) {
                    current = null
                    sync()
                } else {
                    applyLooping()
                    if (prepared && !p.isPlaying && shouldPlay()) { seek(p, current?.sectionStart() ?: 0L); p.start() }
                }
            }
            // A different video is picked up by the Store listener -> sync().
        }

        private fun releasePlayer() {
            main.removeCallbacks(sectionWatch)
            player?.let { runCatching { it.reset(); it.release() } }
            player = null
            prepared = false
            imageShown = false
            loadToken++
        }

        /** Decode the image off the main thread, then hand it to the renderer. */
        private fun showImage(v: VideoItem) {
            imageShown = true
            val token = ++loadToken
            val ctx = applicationContext
            imageIo.execute {
                val bmp = ImageLoader.load(ctx, Uri.parse(v.uri), ImageLoader.WALLPAPER_MAX)
                main.post {
                    if (token != loadToken || current?.id != v.id) return@post
                    if (bmp == null) {
                        Log.w(TAG, "cannot open image ${v.name}")
                        imageShown = false
                        onPlaybackError()
                        return@post
                    }
                    errorStreak = 0
                    renderer?.showImage(bmp, v.width.takeIf { it > 0 } ?: bmp.width, v.height.takeIf { it > 0 } ?: bmp.height, v.placement)
                }
            }
        }
    }

    companion object {
        private const val TAG = "VideoWallpaper"
        /** Decodes wallpaper images (shared by all engines: home and lock screen). */
        private val imageIo = Executors.newSingleThreadExecutor()
    }
}
