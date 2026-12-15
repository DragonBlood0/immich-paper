package com.vidwall.app.ui

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.immich.ImmichAsset
import com.vidwall.app.immich.ImmichDownloads
import com.vidwall.app.immich.ImmichThumbs
import com.vidwall.app.immich.StreamRelay
import com.vidwall.app.model.Placement
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.ScaleMode
import com.vidwall.app.model.VideoItem
import com.vidwall.app.playback.Controller
import com.vidwall.app.render.Layout
import com.vidwall.app.render.VideoRenderer
import com.vidwall.app.wallpaper.VideoWallpaperService
import kotlin.math.roundToInt

/**
 * Full-screen preview of one video or image, with its own settings:
 * scale mode, position/zoom (drag & pinch), and volume. Changes are saved when leaving.
 *
 * Also opens Immich items that are not downloaded yet ([EXTRA_IMMICH_ID]): the photo is previewed and the
 * video streamed from Immich; Apply or Playlists downloads it first and keeps the settings chosen here.
 */
class EditorActivity : AppCompatActivity() {

    private lateinit var video: VideoItem
    private val work = Placement()
    private var workVolume = 0f
    private var removed = false
    private lateinit var renderer: VideoRenderer
    private var player: MediaPlayer? = null
    private var prepared = false
    private var sw = 0
    private var sh = 0
    private var lastX = 0f
    /** Two-finger twist: finger angle at the last event, and the unsnapped rotation being built. */
    private var twistAngle: Float? = null
    private var twistRaw = 0f
    private lateinit var angleText: TextView
    // Section (trim): working values, saved with the other settings.
    private var workStart = 0L
    private var workEnd = 0L
    private var trimDragging = false
    private var playAfterDrag = true
    private lateinit var trimView: TrimView
    private lateinit var trimInfo: TextView
    private lateinit var trimStartText: TextView
    private lateinit var trimEndText: TextView
    private lateinit var trimPosText: TextView
    /** Keeps the preview inside the section and moves the playhead. */
    private val trimTicker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && prepared && !trimDragging && video.durationMs > 0) {
                val pos = runCatching { p.currentPosition.toLong() }.getOrDefault(0L)
                if (runCatching { p.isPlaying }.getOrDefault(false) && (pos >= workEnd - 30 || pos < workStart - 300)) {
                    seekPreview(workStart)
                } else {
                    trimView.positionMs = pos
                    updateTrimText(pos)
                }
            }
            trimView.postDelayed(this, 50)
        }
    }
    private lateinit var mirrorBtn: com.google.android.material.button.MaterialButton
    private var lastY = 0f
    private lateinit var hint: TextView
    private lateinit var subtitle: TextView
    private lateinit var playlistBtn: Button
    private lateinit var applyBtn: Button
    private lateinit var muteBtn: ImageButton
    private lateinit var volumeSlider: Slider
    private lateinit var volumeLabel: TextView
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var tapDetector: GestureDetector
    private val storeListener: () -> Unit = { updateStatus() }
    /** The Immich asset behind this item, when known (heart, download). */
    private var asset: ImmichAsset? = null
    /** Not downloaded yet: nothing is saved until Apply / Playlists downloads it. */
    private var remote = false
    private lateinit var heartBtn: ImageButton
    private lateinit var downloadBtn: ImageButton

    private val modeButtons = mapOf(
        R.id.modeFill to ScaleMode.FILL,
        R.id.modeFit to ScaleMode.FIT,
        R.id.modeCover to ScaleMode.COVER,
        R.id.modeFree to ScaleMode.FREE,
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val immichId = intent.getStringExtra(EXTRA_IMMICH_ID)
        val v = if (immichId != null) {
            asset = ImmichAssets.byId[immichId]
            ImmichDownloads.local(immichId) ?: asset?.let { a ->
                remote = true
                VideoItem(
                    "immich-preview", "", a.name.substringBeforeLast('.'), a.durationMs, a.width, a.height,
                    image = !a.isVideo, immichId = a.id,
                )
            }
        } else Store.video(intent.getStringExtra(EXTRA_ID))
        if (v == null) { finish(); return }
        video = v
        if (asset == null) asset = v.immichId?.let { ImmichAssets.byId[it] }
        work.setFrom(v.placement)
        workVolume = v.volume

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_editor)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val panel = findViewById<View>(R.id.panel)
        val topBar = findViewById<View>(R.id.topBar)
        panel.padForSystemBars()
        topBar.padForSystemBars()
        hint = findViewById(R.id.hint)
        subtitle = findViewById(R.id.subtitle)
        playlistBtn = findViewById(R.id.playlistBtn)
        applyBtn = findViewById(R.id.applyBtn)
        muteBtn = findViewById(R.id.muteBtn)
        volumeSlider = findViewById(R.id.volumeSlider)
        volumeLabel = findViewById(R.id.volumeLabel)
        findViewById<TextView>(R.id.title).apply {
            text = video.name
            // Tap the name to rename it (e.g. Gallery picks, which Android only names by date).
            setOnClickListener {
                if (remote || removed) return@setOnClickListener
                askPlaylistName(this@EditorActivity, "Rename", video.name, hint = "Name") { name ->
                    Store.video(video.id)?.name = name
                    video.name = name
                    text = name
                    Store.save()
                }
            }
        }
        heartBtn = findViewById(R.id.heartBtn)
        asset?.let { a ->
            heartBtn.visibility = View.VISIBLE
            heartBtn.setOnClickListener { toggleImmichFavorite(this, a) { updateStatus() } }
        }
        downloadBtn = findViewById(R.id.downloadBtn)
        downloadBtn.setOnClickListener {
            val a = asset
            when {
                !remote -> Toast.makeText(this, "Already downloaded: it's on your phone", Toast.LENGTH_SHORT).show()
                a == null -> {}
                ImmichDownloads.job(a.id) != null -> ImmichDownloads.cancel(a.id)
                else -> download {
                    if (!isDestroyed) Toast.makeText(this, "Downloaded: now in your ${if (video.image) "Images" else "Videos"} tab", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (video.image) findViewById<View>(R.id.volumeRow).visibility = View.GONE
        setupTrim()

        renderer = VideoRenderer { s -> startPlayer(s) }
        renderer.setVideo(video.copy(placement = work.copy()), newVideo = false)

        val surface = findViewById<SurfaceView>(R.id.surface)
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                sw = width; sh = height
                renderer.attachWindow(holder.surface, width, height)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) = renderer.detachWindowBlocking()
        })

        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                Layout.zoom(work, d.scaleFactor)
                push()
                return true
            }
        })
        // A plain tap hides/shows the controls to see the wallpaper as it will look.
        tapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val show = panel.visibility != View.VISIBLE
                panel.visibility = if (show) View.VISIBLE else View.GONE
                topBar.visibility = panel.visibility
                return true
            }
        })
        surface.setOnTouchListener { _, e -> onTouch(e); true }

        val group = findViewById<MaterialButtonToggleGroup>(R.id.modeGroup)
        group.check(modeButtons.entries.first { it.value == work.mode }.key)
        group.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { work.mode = modeButtons.getValue(id); push() }
        }

        volumeSlider.value = (workVolume * 100).roundToInt().toFloat()
        volumeSlider.addOnChangeListener { _, value, _ -> setVolume(value / 100f) }
        muteBtn.setOnClickListener {
            val target = if (workVolume > 0f) 0f else 0.2f
            volumeSlider.value = target * 100
        }
        updateVolumeUi()

        findViewById<View>(R.id.backBtn).setOnClickListener { finish() }
        angleText = findViewById(R.id.angleText)
        mirrorBtn = findViewById(R.id.mirrorBtn)
        findViewById<View>(R.id.rotateBtn).setOnClickListener {
            // Next quarter turn clockwise: 0 -> 90 -> 180 -> 270 -> 0 (from a tilt, the next one up).
            work.rotation = Layout.normalize((kotlin.math.floor(Layout.normalize(work.rotation) / 90f + 0.001f) + 1) * 90f)
            push()
        }
        mirrorBtn.setOnClickListener {
            work.mirror = !work.mirror
            push()
        }
        findViewById<View>(R.id.resetBtn).setOnClickListener {
            work.setFrom(Placement(mode = work.mode))
            push()
        }
        playlistBtn.setOnClickListener {
            if (remote) {
                val a = asset
                if (a != null && ImmichDownloads.job(a.id) != null) ImmichDownloads.cancel(a.id) // shows "Cancel" while downloading
                else download { if (!isDestroyed) choosePlaylists(this, listOf(video.id)) }
                return@setOnClickListener
            }
            saveSettings()
            choosePlaylists(this, listOf(video.id))
        }
        applyBtn.setOnClickListener {
            if (!remote) { applyAsWallpaper(); return@setOnClickListener }
            val a = asset ?: return@setOnClickListener
            if (ImmichDownloads.job(a.id) != null) {
                Toast.makeText(this, "Downloading… it is applied when done", Toast.LENGTH_SHORT).show()
            }
            download {
                // Applies even if this screen was closed meanwhile.
                if (!isDestroyed) applyAsWallpaper() else applyImmich(applicationContext, a)
            }
        }
        val removeBtn = findViewById<View>(R.id.removeBtn)
        removeBtn.setOnClickListener { confirmRemove() }
        if (remote) removeBtn.visibility = View.GONE // nothing on the phone to remove
        updateHint()
        updateRotationUi()
        updateStatus()
    }

    override fun onStart() {
        super.onStart()
        Store.addListener(storeListener)
        ImmichDownloads.addListener(storeListener)
        updateStatus()
    }

    override fun onStop() {
        Store.removeListener(storeListener)
        ImmichDownloads.removeListener(storeListener)
        super.onStop()
    }

    /**
     * Download the Immich item, then continue with the library copy: the mode, position and volume
     * chosen here are kept on it.
     */
    private fun download(then: () -> Unit) {
        val a = asset ?: return
        val place = work.copy()
        ImmichDownloads.start(applicationContext, a) { item, error ->
            if (item == null) {
                if (error != "Cancelled") Toast.makeText(applicationContext, error ?: "Download failed", Toast.LENGTH_LONG).show()
                updateStatus()
                return@start
            }
            if (remote) {
                remote = false
                video = item
                Store.video(item.id)?.let {
                    it.placement.setFrom(if (isDestroyed) place else work)
                    it.volume = workVolume
                    saveTrim(it)
                }
                Store.save()
                if (!isDestroyed) findViewById<View>(R.id.removeBtn).visibility = View.VISIBLE
            }
            then()
        }
        updateStatus()
    }

    private fun onTouch(e: MotionEvent) {
        twist(e)
        scaleDetector.onTouchEvent(e)
        tapDetector.onTouchEvent(e)
        // Pan with the focal point of all fingers (so pinch + move works together).
        val skip = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        var fx = 0f; var fy = 0f; var n = 0
        for (i in 0 until e.pointerCount) {
            if (i == skip) continue
            fx += e.getX(i); fy += e.getY(i); n++
        }
        if (n == 0) return
        fx /= n; fy /= n
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            Layout.pan(work, video.width, video.height, sw, sh, fx - lastX, fy - lastY)
            push()
        }
        lastX = fx; lastY = fy
    }

    /** Two fingers turning: rotate by the change of the angle between them (snaps near 0/90/180/270). */
    private fun twist(e: MotionEvent) {
        if (e.pointerCount < 2 || e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL ||
            (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.pointerCount == 2)) {
            twistAngle = null
            return
        }
        val a = Math.toDegrees(kotlin.math.atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
        val last = twistAngle
        if (last == null || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            twistAngle = a
            twistRaw = work.rotation
            return
        }
        var d = a - last
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        twistAngle = a
        twistRaw += d
        val nearest = kotlin.math.round(twistRaw / 90f) * 90f
        work.rotation = Layout.normalize(if (kotlin.math.abs(twistRaw - nearest) < 4f) nearest else twistRaw)
        push()
    }

    private fun setupTrim() {
        trimView = findViewById(R.id.trimView)
        trimInfo = findViewById(R.id.trimInfo)
        trimStartText = findViewById(R.id.trimStartText)
        trimEndText = findViewById(R.id.trimEndText)
        trimPosText = findViewById(R.id.trimPosText)
        val section = findViewById<View>(R.id.trimSection)
        if (video.image) { section.visibility = View.GONE; return }
        workStart = video.sectionStart()
        workEnd = video.sectionEnd()
        initTrimLength()
        findViewById<View>(R.id.trimFullBtn).setOnClickListener {
            workStart = 0L; workEnd = video.durationMs
            trimView.setSection(workStart, workEnd)
            seekPreview(workStart)
            updateTrimText(workStart)
        }
        trimView.listener = object : TrimView.Listener {
            override fun onDragStart(part: TrimView.Part) {
                trimDragging = true
                val p = player
                playAfterDrag = p == null || runCatching { p.isPlaying }.getOrDefault(true)
                if (p != null && prepared) runCatching { p.pause() }
            }
            override fun onDrag(part: TrimView.Part, ms: Long) {
                when (part) {
                    TrimView.Part.START -> workStart = ms
                    TrimView.Part.END -> workEnd = ms
                    TrimView.Part.PLAYHEAD -> Unit
                }
                seekPreview(ms) // show that exact frame
                updateTrimText(ms)
            }
            override fun onDragEnd(part: TrimView.Part) {
                trimDragging = false
                // After moving an end, play the section from its start; after scrubbing, from there.
                if (part != TrimView.Part.PLAYHEAD) seekPreview(workStart)
                if (playAfterDrag && prepared) runCatching { player?.start() }
            }
        }
        trimView.post(trimTicker)
        loadFrames()
    }

    /** Called once the length is known (it may only be known after the player has prepared). */
    private fun initTrimLength() {
        if (video.image || video.durationMs <= 0) return
        if (workEnd <= 0 || workEnd > video.durationMs) workEnd = video.durationMs
        workStart = workStart.coerceIn(0L, workEnd)
        trimView.minSectionMs = minOf(1000L, video.durationMs)
        trimView.durationMs = video.durationMs
        trimView.setSection(workStart, workEnd)
        updateTrimText(workStart)
    }

    private fun seekPreview(ms: Long) {
        val p = player ?: return
        if (!prepared) return
        runCatching { p.seekTo(ms, MediaPlayer.SEEK_CLOSEST) }
        trimView.positionMs = ms
    }

    private fun updateTrimText(pos: Long) {
        val d = video.durationMs
        if (d <= 0) { trimInfo.text = "Section: loading…"; return }
        val whole = workStart <= 0 && workEnd >= d
        findViewById<View>(R.id.trimFullBtn).visibility = if (whole) View.INVISIBLE else View.VISIBLE
        trimInfo.text = if (whole) "Plays the whole video · ${formatPrecise(d)}"
        else "Plays ${formatPrecise(workEnd - workStart)} of ${formatPrecise(d)}"
        trimStartText.text = "Start ${formatPrecise(workStart)}"
        trimEndText.text = "End ${formatPrecise(workEnd)}"
        trimPosText.text = formatPrecise(pos)
    }

    /** Frames for the strip, taken evenly across the video (off the main thread). */
    private fun loadFrames() {
        val ctx = applicationContext
        val v = video
        val streamUrl = if (remote) StreamRelay.url(this, v.immichId!!) else null
        Thread {
            val mmr = android.media.MediaMetadataRetriever()
            val list = ArrayList<android.graphics.Bitmap>()
            try {
                if (streamUrl != null) mmr.setDataSource(streamUrl, HashMap()) else mmr.setDataSource(ctx, Uri.parse(v.uri))
                val dur = v.durationMs.takeIf { it > 0 }
                    ?: mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val n = 8
                for (i in 0 until n) {
                    val t = dur * (2 * i + 1) / (2 * n)
                    val f = mmr.getFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val scale = 96f / maxOf(1, f.height)
                    list += android.graphics.Bitmap.createScaledBitmap(f, maxOf(1, (f.width * scale).toInt()), 96, true)
                    if (f != list.last()) f.recycle()
                }
            } catch (_: Exception) {
            } finally {
                runCatching { mmr.release() }
            }
            runOnUiThread { if (!isDestroyed && list.isNotEmpty()) trimView.setFrames(list) }
        }.start()
    }

    private fun push() {
        renderer.setPlacement(work)
        updateHint()
        updateRotationUi()
    }

    private fun updateRotationUi() {
        val r = Layout.normalize(work.rotation).let { if (it > 359.5f) 0f else it }
        angleText.text = if (r == 0f) "" else "${kotlin.math.round(r).toInt()}°"
        mirrorBtn.isChecked = work.mirror
        mirrorBtn.setBackgroundColor(if (work.mirror) 0x55FFFFFF else 0x00000000)
    }

    private fun setVolume(v: Float) {
        workVolume = v.coerceIn(0f, 1f)
        if (prepared) runCatching { player?.setVolume(workVolume, workVolume) }
        updateVolumeUi()
    }

    private fun updateVolumeUi() {
        val pct = (workVolume * 100).roundToInt()
        volumeLabel.text = if (pct == 0) "Muted" else "$pct%"
        muteBtn.setImageResource(if (pct == 0) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
    }

    private fun updateHint() {
        hint.text = when (work.mode) {
            ScaleMode.FILL -> "Fill: stretched to the whole screen"
            ScaleMode.FIT -> "Fit: the whole ${if (video.image) "image" else "video"} is visible"
            ScaleMode.COVER -> "Cover: drag to choose the visible part, pinch to zoom (×%.1f)".format(work.coverZoom)
            ScaleMode.FREE -> "Free: drag anywhere, pinch to resize (×%.2f)".format(work.freeScale)
        } + "\nTwist with two fingers to rotate · tap to hide these controls"
    }

    private fun wallpaperActive() = runCatching {
        WallpaperManager.getInstance(this).wallpaperInfo?.packageName == packageName
    }.getOrDefault(false)

    private fun updateStatus() {
        if (removed || isDestroyed) return
        asset?.let {
            heartBtn.setImageResource(if (it.favorite) R.drawable.ic_heart_filled else R.drawable.ic_heart)
            heartBtn.contentDescription = if (it.favorite) "Unfavorite in Immich" else "Favorite in Immich"
        }
        // Download button: download (cancel while downloading); a check mark once it is on the phone.
        val downloading = asset?.let { ImmichDownloads.job(it.id) != null } == true
        downloadBtn.visibility = if (remote || video.immichId != null) View.VISIBLE else View.GONE
        downloadBtn.setImageResource(when { !remote -> R.drawable.ic_done; downloading -> R.drawable.ic_close; else -> R.drawable.ic_download })
        downloadBtn.contentDescription = when { !remote -> "Downloaded"; downloading -> "Cancel download"; else -> "Download to phone" }
        if (remote) {
            val a = asset ?: return
            val progress = downloadProgress(a)
            playlistBtn.text = if (progress != null) "Cancel" else "+ Playlist"
            applyBtn.text = progress ?: "Apply"
            subtitle.text = listOfNotNull(
                if (video.image) (if (a.kind == "gif") "GIF (shown still)" else "Image") else formatDuration(video.durationMs),
                if (video.width > 0) "${video.width}×${video.height}" else null,
                if (progress != null) "downloading" else "not downloaded",
            ).joinToString("  ·  ")
            return
        }
        val s = Store.state
        val inPlaylists = s.playlists.count { p -> p.entries.any { it.videoId == video.id } }
        val inPlaylist = inPlaylists > 0
        val isCurrent = Controller.current(s)?.id == video.id
        playlistBtn.text = if (inPlaylist) "Playlists" else "+ Playlist"
        applyBtn.text = if (isCurrent && wallpaperActive()) "Applied ✓" else "Apply"
        subtitle.text = listOfNotNull(
            if (video.image) "Image" else formatDuration(video.durationMs),
            if (video.width > 0) "${video.width}×${video.height}" else null,
            if (isCurrent) "current wallpaper" else null,
            if (inPlaylist) "in $inPlaylists playlist${if (inPlaylists == 1) "" else "s"}" else null,
            if (video.immichId != null && !isCurrent && !inPlaylist) "downloaded" else null,
        ).joinToString("  ·  ")
    }

    /** Write this video's settings to the store (wallpaper updates live). */
    /** Store the section on [item] (0 = from the start / to the end). */
    private fun saveTrim(item: VideoItem) {
        if (item.image || video.durationMs <= 0) return
        if (item.durationMs <= 0) item.durationMs = video.durationMs
        item.trimStartMs = if (workStart < 50) 0L else workStart
        item.trimEndMs = if (workEnd <= 0 || workEnd >= video.durationMs - 50) 0L else workEnd
    }

    private fun saveSettings() {
        if (removed || remote) return
        Store.video(video.id)?.let {
            it.placement.setFrom(work)
            it.volume = workVolume
            saveTrim(it)
        }
        Store.save()
    }

    private fun applyAsWallpaper() {
        val wasPlaylist = Store.state.activePlaylist() != null
        saveSettings()
        Controller.playSingle(this, video.id)
        if (wasPlaylist) Toast.makeText(this, "Playlist stopped, showing this video", Toast.LENGTH_SHORT).show()
        if (!wallpaperActive()) {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this, VideoWallpaperService::class.java),
            )
            runCatching { startActivity(intent) }
                .onFailure { runCatching { startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) } }
        } else {
            Toast.makeText(this, "Wallpaper applied", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmRemove() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove “${video.name}”?")
            .setMessage(if (video.immichId != null) "The copy downloaded from Immich is deleted from this phone; the photo stays in Immich."
                else "The file stays on your device; it is only removed from this app.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                removed = true
                removeVideosFromApp(this, listOf(video.id))
                finish()
            }
            .show()
    }

    private fun startPlayer(s: Surface) {
        if (isFinishing || isDestroyed) return
        if (video.image) {
            val ctx = applicationContext
            val uri = Uri.parse(video.uri)
            val previewId = if (remote) video.immichId else null
            Thread {
                val bmp = if (previewId != null) runCatching { ImmichThumbs.fetch(ctx, previewId, "preview") }.getOrNull()
                else com.vidwall.app.render.ImageLoader.load(ctx, uri, com.vidwall.app.render.ImageLoader.WALLPAPER_MAX)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (bmp == null) Toast.makeText(this, "Cannot open this image", Toast.LENGTH_LONG).show()
                    else renderer.showImage(bmp, video.width.takeIf { it > 0 } ?: bmp.width, video.height.takeIf { it > 0 } ?: bmp.height, work)
                }
            }.start()
            return
        }
        val mp = MediaPlayer()
        player = mp
        try {
            // Not downloaded: stream from Immich through the local relay (it adds the API key).
            mp.setDataSource(this, Uri.parse(if (remote) StreamRelay.url(this, video.immichId!!) else video.uri))
            mp.setSurface(s)
            mp.isLooping = true
            mp.setVolume(workVolume, workVolume)
            mp.setOnPreparedListener {
                prepared = true
                if (video.durationMs <= 0 && it.duration > 0) {
                    video.durationMs = it.duration.toLong()
                    initTrimLength()
                }
                if (workStart > 0) runCatching { it.seekTo(workStart, MediaPlayer.SEEK_CLOSEST) }
                if (!isFinishing) it.start()
            }
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (video.width <= 0 && w > 0 && h > 0) {
                    video = video.copy(width = w, height = h)
                    renderer.setVideoSize(w, h)
                }
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot play this video", Toast.LENGTH_LONG).show()
        }
    }

    override fun onPause() {
        super.onPause()
        if (prepared) runCatching { player?.pause() }
        saveSettings()
    }

    override fun onResume() {
        super.onResume()
        if (prepared) runCatching { player?.start() }
    }

    override fun onDestroy() {
        if (::trimView.isInitialized) trimView.removeCallbacks(trimTicker)
        player?.let { runCatching { it.reset(); it.release() } }
        player = null
        if (::renderer.isInitialized) renderer.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_IMMICH_ID = "immich_id"
    }
}
