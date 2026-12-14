package com.vidwall.app.ui

import androidx.activity.result.PickVisualMediaRequest
import com.vidwall.app.model.PICK_ASK
import com.vidwall.app.model.PICK_GALLERY
import com.vidwall.app.model.PICK_FILES
import com.vidwall.app.model.PICKER_NAMES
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
import com.vidwall.app.immich.ImmichApi
import com.vidwall.app.immich.ImmichConfig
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
    private lateinit var immichPage: ImmichPage
    private var currentTab = R.id.tab_videos

    /** Videos/Images tab select mode: ids of the selected items (empty = not selecting). */
    private val selected = linkedSetOf<String>()
    private val backInSelect = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }

    // videos and images tabs
    private lateinit var videoGrid: MediaGrid
    private lateinit var imageGrid: MediaGrid
    private fun grids() = listOf(videoGrid, imageGrid)
    /** The grid of the visible tab, if it is Videos or Images. */
    private fun activeGrid(): MediaGrid? = when (currentTab) {
        R.id.tab_videos -> videoGrid
        R.id.tab_images -> imageGrid
        else -> null
    }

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

    private val videoPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addMedia(uris, images = false)
    }
    private val imagePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addMedia(uris, images = true)
    }
    // Android's photo picker (gallery view). Its links can be kept, so the wallpaper still works after a restart.
    private val galleryVideoPicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris ->
        if (uris.isNotEmpty()) addMedia(uris, images = false)
    }
    private val galleryImagePicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris ->
        if (uris.isNotEmpty()) addMedia(uris, images = true)
    }

    private fun openPicker(images: Boolean, how: Int) {
        val type = if (images) ActivityResultContracts.PickVisualMedia.ImageOnly else ActivityResultContracts.PickVisualMedia.VideoOnly
        try {
            when (how) {
                PICK_GALLERY -> (if (images) galleryImagePicker else galleryVideoPicker).launch(PickVisualMediaRequest(type))
                else -> if (images) imagePicker.launch(arrayOf("image/*")) else videoPicker.launch(arrayOf("video/*"))
            }
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "No app on this phone can open that. Try the other option.", Toast.LENGTH_LONG).show()
        }
    }

    /** "Add videos / images": ask Gallery or Files, unless a default is set in Settings. */
    private fun addMediaClicked(images: Boolean) {
        val pref = Store.state.picker
        if (pref != PICK_ASK) { openPicker(images, pref); return }
        val remember = com.google.android.material.checkbox.MaterialCheckBox(this).apply { text = "Always use this (change in Settings)" }
        val box = android.widget.FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(remember)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (images) "Add images from" else "Add videos from")
            .setItems(arrayOf(
                "Gallery: your ${if (images) "photos" else "videos"}, by album",
                "Files: browse folders, SD card, cloud",
            )) { _, which ->
                val how = if (which == 0) PICK_GALLERY else PICK_FILES
                if (remember.isChecked) { Store.state.picker = how; Store.save(); refreshPickerSetting() }
                openPicker(images, how)
            }
            .setView(box)
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshPickerSetting() {
        findViewById<com.google.android.material.button.MaterialButton>(R.id.pickerBtn).text =
            "Open with: ${PICKER_NAMES[Store.state.picker]}"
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
                R.id.action_select_all -> if (currentTab == R.id.tab_immich) immichPage.selectAll() else {
                    val items = activeGrid()?.items().orEmpty()
                    if (selected.size == items.size) selected.clear()
                    else items.forEach { selected.add(it.id) }
                    onSelectionChanged()
                }
                R.id.action_add_playlist -> addSelectedToPlaylist()
                R.id.action_download -> immichPage.downloadSelected()
                R.id.action_random -> randomFromImmich()
                R.id.action_remove -> removeSelected()
            }
            true
        }
        toolbar.setNavigationOnClickListener { clearSelection() }
        onBackPressedDispatcher.addCallback(this, backInSelect)

        pages = mapOf(
            R.id.tab_videos to findViewById(R.id.pageVideos),
            R.id.tab_images to findViewById(R.id.pageImages),
            R.id.tab_immich to findViewById(R.id.pageImmich),
            R.id.tab_playlist to findViewById(R.id.pagePlaylist),
            R.id.tab_settings to findViewById(R.id.pageSettings),
        )
        val nav = findViewById<BottomNavigationView>(R.id.bottomNav)
        nav.setOnItemSelectedListener { item ->
            showTab(item.itemId, item.title.toString())
            true
        }

        // Videos and Images tabs (same grid page, different items)
        videoGrid = MediaGrid(findViewById(R.id.pageVideos), images = false)
        imageGrid = MediaGrid(findViewById(R.id.pageImages), images = true)

        // Immich tab
        immichPage = ImmichPage(this, findViewById(R.id.pageImmich), selected) { onSelectionChanged() }

        // Playlist tab
        playlistPage = PlaylistPage(this, findViewById(R.id.pagePlaylist))

        // Settings tab
        status = findViewById(R.id.statusText)
        applyBtn = findViewById(R.id.applyBtn)
        doubleTap = findViewById(R.id.doubleTapSwitch)
        applyBtn.setOnClickListener { applyLiveWallpaper() }
        findViewById<View>(R.id.widgetStyleBtn).setOnClickListener { startActivity(Intent(this, WidgetStyleActivity::class.java)) }
        findViewById<View>(R.id.pickerBtn).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Add videos and images with")
                .setSingleChoiceItems(PICKER_NAMES.toTypedArray(), Store.state.picker) { d, which ->
                    Store.state.picker = which; Store.save(); refreshPickerSetting(); d.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        findViewById<View>(R.id.immichSettingsBtn).setOnClickListener { startActivity(Intent(this, ImmichSettingsActivity::class.java)) }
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
            if (Controller.previous(this) == null) Toast.makeText(this, "Add some videos or images first", Toast.LENGTH_SHORT).show()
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
        if (id == R.id.tab_immich && ::immichPage.isInitialized) immichPage.refresh()
        updateToolbar()
    }

    private fun tabTitle() = when (currentTab) {
        R.id.tab_images -> "Images"
        R.id.tab_immich -> "Immich"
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
        val immich = currentTab == R.id.tab_immich
        m.findItem(R.id.action_remove).isVisible = selecting && !immich
        m.findItem(R.id.action_download).isVisible = selecting && immich
        m.findItem(R.id.action_random).isVisible = !selecting && immich && ImmichConfig.load(this).configured
        grids().forEach { if (selecting) it.fab.hide() else it.fab.show() }
        backInSelect.isEnabled = selecting
    }

    private fun onSelectionChanged() {
        grids().forEach { it.adapter.notifyDataSetChanged() }
        immichPage.adapter.notifyDataSetChanged()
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
        if (currentTab == R.id.tab_immich) {
            // Download first; the copies are what playlists hold.
            immichPage.downloadSelected { ids -> if (ids.isNotEmpty() && !isDestroyed) choosePlaylists(this, ids) }
            return
        }
        val ids = activeGrid()?.items().orEmpty().map { it.id }.filter { it in selected }
        choosePlaylists(this, ids) { clearSelection() }
    }

    private fun removeSelected() {
        val ids = selected.toList()
        val what = if (currentTab == R.id.tab_images) "image" else "video"
        MaterialAlertDialogBuilder(this)
            .setTitle(if (ids.size == 1) "Remove 1 $what from the app?" else "Remove ${ids.size} ${what}s from the app?")
            .setMessage(
                if (Store.state.videos.any { it.id in ids && it.immichId != null })
                    "Your own files stay on your device. Copies downloaded from Immich are deleted from this phone (they stay in Immich)."
                else "The files stay on your device. They are only removed from this app and its playlists.",
            )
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
        immichPage.onStart()
        refresh()
    }

    override fun onStop() {
        Store.removeListener(listener)
        immichPage.onStop()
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
        nowTitle.text = cur?.name ?: "Nothing yet"
        nowSub.text = when {
            cur == null -> "Add videos or images to get started"
            !on -> "Wallpaper not applied yet"
            playlist -> "Playlist: ${s.activePlaylist()!!.name}"
            else -> if (cur.image) "Single image" else "Single video"
        }
        if (cur != null) Thumbs.load(nowThumb, cur) else nowThumb.setImageDrawable(null)

        // settings
        status.text = if (on) "Immich Paper is your current live wallpaper." else "Immich Paper is not your live wallpaper yet."
        applyBtn.text = if (on) "Open wallpaper picker again" else "Set live wallpaper"
        doubleTap.isChecked = s.doubleTapNext
        refreshPickerSetting()
        val icfg = ImmichConfig.load(this)
        findViewById<TextView>(R.id.immichSettingsText).text =
            if (icfg.configured) "Connected to ${runCatching { Uri.parse(icfg.base).host }.getOrNull() ?: icfg.base}. Server, API key, download quality, filters and hidden albums for the Immich tab."
            else "Not connected. Add your Immich server and API key to browse your library in the Immich tab."

        // videos and images (drop selections of items that are gone)
        if (currentTab != R.id.tab_immich && selected.retainAll(s.videos.map { it.id }.toSet())) updateToolbar()
        grids().forEach { it.refresh() }

        playlistPage.refresh()
    }

    private fun openPreview(v: VideoItem) {
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, v.id))
    }

    private fun skip(random: Boolean) {
        val v = Controller.skip(this, random)
        if (v == null) Toast.makeText(this, "Add some videos or images first", Toast.LENGTH_SHORT).show()
    }

    private fun applyLiveWallpaper() {
        if (Store.state.videos.isEmpty()) {
            Toast.makeText(this, "Add a video or image first", Toast.LENGTH_SHORT).show()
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

    /** Like the desktop plugin's bar widget right-click: a random photo (current filters) as the wallpaper. */
    private fun randomFromImmich() {
        val cfg = ImmichConfig.load(this)
        val f = immichPage.filters()
        Toast.makeText(this, "Picking a random ${if (f.media == "videos") "video" else "photo"}…", Toast.LENGTH_SHORT).show()
        io.execute {
            val r = runCatching { ImmichApi(cfg).search("random", "", "", 1, f).items.firstOrNull() }
            main.post {
                r.onSuccess { a ->
                    if (a == null) Toast.makeText(this, "Nothing matches the current filters", Toast.LENGTH_SHORT).show()
                    else { ImmichAssets.byId[a.id] = a; applyImmich(this, a) }
                }.onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun addMedia(uris: List<Uri>, images: Boolean) {
        val what = if (images) "image" else "video"
        Toast.makeText(this, "Adding ${uris.size} $what(s)…", Toast.LENGTH_SHORT).show()
        io.execute {
            val items = uris.mapNotNull { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (images) VideoProbe.probeImage(applicationContext, uri) else VideoProbe.probe(applicationContext, uri)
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

    /** One grid page (Videos or Images): its list, empty text and add button. */
    private inner class MediaGrid(root: View, val images: Boolean) {
        val adapter = MediaAdapter(this)
        val fab: ExtendedFloatingActionButton = root.findViewById(R.id.addFab)
        private val empty: TextView = root.findViewById(R.id.emptyText)

        init {
            val grid = root.findViewById<RecyclerView>(R.id.grid)
            grid.layoutManager = GridLayoutManager(this@MainActivity, 3)
            grid.adapter = adapter
            if (images) {
                fab.text = "Add images"
                empty.text = "No images yet.\nTap “Add images” to pick photos or pictures from your device."
            }
            fab.setOnClickListener {
                addMediaClicked(images)
            }
        }

        fun items() = Store.state.videos.filter { it.image == images }

        fun refresh() {
            empty.visibility = if (items().isEmpty()) View.VISIBLE else View.GONE
            adapter.notifyDataSetChanged()
        }
    }

    private inner class MediaAdapter(private val page: MediaGrid) : RecyclerView.Adapter<MediaAdapter.VH>() {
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

        override fun getItemCount() = page.items().size

        override fun onBindViewHolder(h: VH, position: Int) {
            val s = Store.state
            val v = page.items().getOrNull(position) ?: return
            h.name.text = v.name
            h.duration.text = formatDuration(v.durationMs)
            h.duration.visibility = if (v.image) View.GONE else View.VISIBLE
            val playing = Controller.current(s)?.id == v.id
            val inPlaylist = s.playlists.any { p -> p.entries.any { it.videoId == v.id } }
            h.badge.text = when {
                playing -> "▶ Now"
                inPlaylist -> "Playlist"
                v.immichId != null -> "Immich"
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
