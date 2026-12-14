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
 * Full-screen preview of one video, with that video's own settings:
 * scale mode, position/zoom (drag & pinch), and volume. Changes are saved when leaving.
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
        val v = Store.video(intent.getStringExtra(EXTRA_ID))
        if (v == null) { finish(); return }
        video = v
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
        findViewById<TextView>(R.id.title).text = video.name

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
            val target = if (workVolume > 0f) 0f else 0.5f
            volumeSlider.value = target * 100
        }
        updateVolumeUi()

        findViewById<View>(R.id.backBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.resetBtn).setOnClickListener {
            work.setFrom(Placement(mode = work.mode))
            push()
        }
        playlistBtn.setOnClickListener {
            val p = Store.state.playlist
            if (p.entries.any { it.videoId == video.id }) {
                p.entries.removeAll { it.videoId == video.id }
                Toast.makeText(this, "Removed from playlist", Toast.LENGTH_SHORT).show()
            } else {
                p.entries.add(PlaylistEntry(video.id))
                Toast.makeText(this, "Added to playlist", Toast.LENGTH_SHORT).show()
            }
            saveSettings()
        }
        applyBtn.setOnClickListener { applyAsWallpaper() }
        findViewById<View>(R.id.removeBtn).setOnClickListener { confirmRemove() }
        updateHint()
        updateStatus()
    }

    override fun onStart() {
        super.onStart()
        Store.addListener(storeListener)
        updateStatus()
    }

    override fun onStop() {
        Store.removeListener(storeListener)
        super.onStop()
    }

    private fun onTouch(e: MotionEvent) {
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

    private fun push() {
        renderer.setPlacement(work)
        updateHint()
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
            ScaleMode.FIT -> "Fit: the whole video is visible"
            ScaleMode.COVER -> "Cover: drag to choose the visible part, pinch to zoom (×%.1f)".format(work.coverZoom)
            ScaleMode.FREE -> "Free: drag anywhere, pinch to resize (×%.2f)".format(work.freeScale)
        } + "\nTap the video to hide these controls"
    }

    private fun wallpaperActive() = runCatching {
        WallpaperManager.getInstance(this).wallpaperInfo?.packageName == packageName
    }.getOrDefault(false)

    private fun updateStatus() {
        if (removed) return
        val s = Store.state
        val inPlaylist = s.playlist.entries.any { it.videoId == video.id }
        val isCurrent = Controller.current(s)?.id == video.id
        playlistBtn.text = if (inPlaylist) "− Playlist" else "+ Playlist"
        applyBtn.text = if (isCurrent && wallpaperActive()) "Applied ✓" else "Apply"
        subtitle.text = listOfNotNull(
            formatDuration(video.durationMs),
            if (video.width > 0) "${video.width}×${video.height}" else null,
            if (isCurrent) "current wallpaper" else null,
            if (inPlaylist) "in playlist" else null,
        ).joinToString("  ·  ")
    }

    /** Write this video's settings to the store (wallpaper updates live). */
    private fun saveSettings() {
        if (removed) return
        Store.video(video.id)?.let {
            it.placement.setFrom(work)
            it.volume = workVolume
        }
        Store.save()
    }

    private fun applyAsWallpaper() {
        val s = Store.state
        s.activeVideoId = video.id
        val wasPlaylist = s.playlist.enabled
        s.playlist.enabled = false
        saveSettings()
        if (wasPlaylist) Toast.makeText(this, "Playlist turned off, showing this video", Toast.LENGTH_SHORT).show()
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
            .setMessage("The file stays on your device; it is only removed from this app.")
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
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(this, Uri.parse(video.uri))
            mp.setSurface(s)
            mp.isLooping = true
            mp.setVolume(workVolume, workVolume)
            mp.setOnPreparedListener {
                prepared = true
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
        player?.let { runCatching { it.reset(); it.release() } }
        player = null
        if (::renderer.isInitialized) renderer.release()
        super.onDestroy()
    }

    companion object { const val EXTRA_ID = "id" }
}
