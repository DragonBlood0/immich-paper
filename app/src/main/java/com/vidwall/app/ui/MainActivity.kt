package com.vidwall.app.ui

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ImageButton
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.VideoItem
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.Scheduler
import com.vidwall.app.wallpaper.VideoWallpaperService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var pages: Map<Int, View>
    private lateinit var playlistPage: PlaylistPage
    private var currentTab = R.id.tab_videos
    private lateinit var fab: ExtendedFloatingActionButton

    /** Videos tab select mode: ids of the selected videos (empty = not selecting). */
    private val selected = linkedSetOf<String>()
    private val backInSelect = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }

    // videos tab
    private lateinit var emptyText: TextView
    private val adapter = VideoAdapter()

    // settings tab
    private lateinit var status: TextView
    private lateinit var applyBtn: MaterialButton
    private lateinit var doubleTap: MaterialSwitch

    // now playing bar
    private lateinit var nowThumb: ImageView
    private lateinit var nowTitle: TextView
    private lateinit var nowSub: TextView


    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { refresh() }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addVideos(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()
        toolbar = findViewById(R.id.toolbar)
        toolbar.inflateMenu(R.menu.toolbar_main)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_select_all -> {
                    if (selected.size == Store.state.videos.size) selected.clear()
                    else Store.state.videos.forEach { selected.add(it.id) }
                    onSelectionChanged()
                }
                R.id.action_add_playlist -> addSelectedToPlaylist()
                R.id.action_remove -> removeSelected()
            }
            true
        }
        toolbar.setNavigationOnClickListener { clearSelection() }
        onBackPressedDispatcher.addCallback(this, backInSelect)

        pages = mapOf(
            R.id.tab_videos to findViewById(R.id.pageVideos),
            R.id.tab_playlist to findViewById(R.id.pagePlaylist),
            R.id.tab_settings to findViewById(R.id.pageSettings),
        )
        val nav = findViewById<BottomNavigationView>(R.id.bottomNav)
        nav.setOnItemSelectedListener { item ->
            showTab(item.itemId, item.title.toString())
            true
        }

        // Videos tab
        emptyText = findViewById(R.id.emptyText)
        val grid = findViewById<RecyclerView>(R.id.grid)
        grid.layoutManager = GridLayoutManager(this, 3)
        grid.adapter = adapter
        fab = findViewById(R.id.addFab)
        fab.setOnClickListener {
            picker.launch(arrayOf("video/*"))
        }

        // Playlist tab
        playlistPage = PlaylistPage(this, findViewById(R.id.pagePlaylist))

        // Settings tab
        status = findViewById(R.id.statusText)
        applyBtn = findViewById(R.id.applyBtn)
        doubleTap = findViewById(R.id.doubleTapSwitch)
        applyBtn.setOnClickListener { applyLiveWallpaper() }
        findViewById<View>(R.id.widgetStyleBtn).setOnClickListener { startActivity(Intent(this, WidgetStyleActivity::class.java)) }
        doubleTap.setOnCheckedChangeListener { _, checked ->
            if (Store.state.doubleTapNext != checked) {
                Store.state.doubleTapNext = checked
                Store.save()
            }
        }

        // Now playing bar
        nowThumb = findViewById(R.id.nowThumb)
        nowTitle = findViewById(R.id.nowTitle)
        nowSub = findViewById(R.id.nowSub)
        findViewById<View>(R.id.nowNext).setOnClickListener { skip(false) }
        findViewById<View>(R.id.nowPrev).setOnClickListener {
            if (Controller.previous(this) == null) Toast.makeText(this, "Add some videos first", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.nowSettings).setOnClickListener {
            val s = Store.state
            val pl = s.activePlaylist()?.takeIf { Scheduler.playlistActive(s) }
            if (pl != null) {
                startActivity(Intent(this, PlaylistSettingsActivity::class.java).putExtra(PlaylistSettingsActivity.EXTRA_ID, pl.id))
            } else {
                Toast.makeText(this, "No playlist is playing. Pick one to play.", Toast.LENGTH_SHORT).show()
                findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.tab_playlist
            }
        }
        // Tap the bar: open the playing playlist (like a music app), or the video when no playlist plays.
        findViewById<View>(R.id.nowBar).setOnClickListener {
            val s = Store.state
            val pl = s.activePlaylist()
            if (pl != null && Scheduler.playlistActive(s)) openPlaylist(this, pl)
            else Controller.current()?.let { openPreview(it) }
        }

        val tab = savedInstanceState?.getInt(KEY_TAB) ?: R.id.tab_videos
        nav.selectedItemId = tab
        showTab(tab, "")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, pages.entries.firstOrNull { it.value.visibility == View.VISIBLE }?.key ?: R.id.tab_videos)
    }

    private fun showTab(id: Int, title: String) {
        if (id != currentTab) clearSelection()
        currentTab = id
        pages.forEach { (k, v) -> v.visibility = if (k == id) View.VISIBLE else View.GONE }
        updateToolbar()
    }

    private fun tabTitle() = when (currentTab) {
        R.id.tab_playlist -> "Playlist"
        R.id.tab_settings -> "Settings"
        else -> "Videos"
    }

    // ---- select mode ---------------------------------------------------------------

    private fun updateToolbar() {
        val selecting = selected.isNotEmpty()
        toolbar.title = if (selecting) "${selected.size} selected" else tabTitle()
        toolbar.navigationIcon = if (selecting) androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_close) else null
        val m = toolbar.menu
        m.findItem(R.id.action_select_all).isVisible = selecting
        m.findItem(R.id.action_add_playlist).isVisible = selecting
        m.findItem(R.id.action_remove).isVisible = selecting
        if (selecting) fab.hide() else fab.show()
        backInSelect.isEnabled = selecting
    }

    private fun onSelectionChanged() {
        adapter.notifyDataSetChanged()
        updateToolbar()
    }

    private fun toggleSelect(v: VideoItem) {
        if (!selected.remove(v.id)) selected.add(v.id)
        onSelectionChanged()
    }

    private fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        onSelectionChanged()
    }

    private fun addSelectedToPlaylist() {
        val ids = Store.state.videos.map { it.id }.filter { it in selected }
        choosePlaylists(this, ids) { clearSelection() }
    }

    private fun removeSelected() {
        val ids = selected.toList()
        MaterialAlertDialogBuilder(this)
            .setTitle(if (ids.size == 1) "Remove 1 video from the app?" else "Remove ${ids.size} videos from the app?")
            .setMessage("The files stay on your device. They are only removed from this app and its playlists.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                removeVideosFromApp(this, ids)
                clearSelection()
            }
            .show()
    }

    override fun onStart() {
        super.onStart()
        Store.addListener(listener)
        refresh()
    }

    override fun onStop() {
        Store.removeListener(listener)
        super.onStop()
    }

    private fun wallpaperActive() = runCatching {
        WallpaperManager.getInstance(this).wallpaperInfo?.packageName == packageName
    }.getOrDefault(false)

    private fun refresh() {
        val s = Store.state
        val on = wallpaperActive()
        val cur = Controller.current(s)
        val playlist = Scheduler.playlistActive(s)

        // now playing
        nowTitle.text = cur?.name ?: "No video yet"
        nowSub.text = when {
            cur == null -> "Add videos to get started"
            !on -> "Wallpaper not applied yet"
            playlist -> "Playlist: ${s.activePlaylist()!!.name}"
            else -> "Single video"
        }
        if (cur != null) Thumbs.load(nowThumb, cur) else nowThumb.setImageDrawable(null)

        // settings
        status.text = if (on) "Video Wallpaper is your current live wallpaper." else "Video Wallpaper is not your live wallpaper yet."
        applyBtn.text = if (on) "Open wallpaper picker again" else "Set live wallpaper"
        doubleTap.isChecked = s.doubleTapNext

        // videos (drop selections of videos that are gone)
        if (selected.retainAll(s.videos.map { it.id }.toSet())) updateToolbar()
        emptyText.visibility = if (s.videos.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()

        playlistPage.refresh()
    }

    private fun openPreview(v: VideoItem) {
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, v.id))
    }

    private fun skip(random: Boolean) {
        val v = Controller.skip(this, random)
        if (v == null) Toast.makeText(this, "Add some videos first", Toast.LENGTH_SHORT).show()
    }

    private fun applyLiveWallpaper() {
        if (Store.state.videos.isEmpty()) {
            Toast.makeText(this, "Add a video first", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
            WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
            ComponentName(this, VideoWallpaperService::class.java),
        )
        try {
            startActivity(intent)
        } catch (e: Exception) {
            runCatching { startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }
                .onFailure { Toast.makeText(this, "No live wallpaper picker found", Toast.LENGTH_LONG).show() }
        }
    }

    private fun addVideos(uris: List<Uri>) {
        Toast.makeText(this, "Adding ${uris.size} video(s)…", Toast.LENGTH_SHORT).show()
        io.execute {
            val items = uris.mapNotNull { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                VideoProbe.probe(applicationContext, uri)
            }
            main.post {
                val s = Store.state
                val fresh = items.filter { it.uri !in s.videos.map { v -> v.uri } }
                s.videos.addAll(fresh)
                if (s.activeVideoId == null) s.activeVideoId = fresh.firstOrNull()?.id
                Store.save()
                val failed = uris.size - items.size
                if (failed > 0) Toast.makeText(this, "$failed file(s) could not be read", Toast.LENGTH_LONG).show()
            }
        }
    }

    private inner class VideoAdapter : RecyclerView.Adapter<VideoAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.thumb)
            val name: TextView = view.findViewById(R.id.name)
            val duration: TextView = view.findViewById(R.id.duration)
            val badge: TextView = view.findViewById(R.id.badge)
            val selFrame: View = view.findViewById(R.id.selFrame)
            val selCheck: View = view.findViewById(R.id.selCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false))

        override fun getItemCount() = Store.state.videos.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val s = Store.state
            val v = s.videos[position]
            h.name.text = v.name
            h.duration.text = formatDuration(v.durationMs)
            val playing = Controller.current(s)?.id == v.id
            val inPlaylist = s.playlists.any { p -> p.entries.any { it.videoId == v.id } }
            h.badge.text = when {
                playing -> "▶ Now"
                inPlaylist -> "Playlist"
                else -> ""
            }
            h.badge.visibility = if (h.badge.text.isEmpty()) View.GONE else View.VISIBLE
            Thumbs.load(h.thumb, v)
            val isSel = v.id in selected
            h.selFrame.visibility = if (isSel) View.VISIBLE else View.GONE
            h.selCheck.visibility = if (isSel) View.VISIBLE else View.GONE
            h.itemView.setOnClickListener { if (selected.isNotEmpty()) toggleSelect(v) else openPreview(v) }
            h.itemView.setOnLongClickListener { toggleSelect(v); true }
        }
    }

    companion object { private const val KEY_TAB = "tab" }
}
