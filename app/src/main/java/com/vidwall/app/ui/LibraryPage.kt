package com.vidwall.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.immich.ImmichApi
import com.vidwall.app.model.Album
import com.vidwall.app.model.VideoItem
import com.vidwall.app.playback.Controller

/**
 * The Videos or Images tab: the grid with sorting and filters (like the Immich tab, without search),
 * and albums, listed like Spotify's library (cover = the album's first item; list or grid).
 */
class LibraryPage(
    private val act: AppCompatActivity,
    root: View,
    val images: Boolean,
    private val selected: MutableSet<String>,
    private val selecting: () -> Boolean,
    private val onToggle: (VideoItem) -> Unit,
    private val onOpen: (VideoItem) -> Unit,
    private val onAdd: () -> Unit,
    /** The page changed in a way the toolbar cares about (album opened/closed, items changed). */
    private val onViewChanged: () -> Unit,
) {
    val fab: ExtendedFloatingActionButton = root.findViewById(R.id.addFab)
    private val empty: TextView = root.findViewById(R.id.emptyText)
    private val list: RecyclerView = root.findViewById(R.id.grid)
    private val chipAlbums: Chip = root.findViewById(R.id.libChipAlbums)
    private val chipSort: Chip = root.findViewById(R.id.libChipSort)
    private val chipReverse: Chip = root.findViewById(R.id.libChipReverse)
    private val chipColor: Chip = root.findViewById(R.id.libChipColor)
    private val chipRes: Chip = root.findViewById(R.id.libChipRes)
    private val chipAspect: Chip = root.findViewById(R.id.libChipAspect)
    private val chipClear: Chip = root.findViewById(R.id.libChipClear)
    private val albumBar: View = root.findViewById(R.id.albumBar)
    private val albumSortBtn: MaterialButton = root.findViewById(R.id.albumSortBtn)
    private val albumViewBtn: ImageButton = root.findViewById(R.id.albumViewBtn)
    private val albumHeader: View = root.findViewById(R.id.albumHeader)
    private val albumTitle: TextView = root.findViewById(R.id.albumTitle)
    private val albumSubtitle: TextView = root.findViewById(R.id.albumSubtitle)

    private val prefs = act.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val tab = if (images) "images" else "videos"

    // sorting and filters
    private var sort = prefs.getString("${tab}_sort", "added")!!
    private var reversed = prefs.getBoolean("${tab}_rev", false)
    private var colorPick = ""
    private var resIndex = 0
    private var resMode = "min"
    private var aspectIndex = 0

    // albums
    private var showAlbums = false
    /** The open album, or null. */
    var openAlbumId: String? = null; private set
    private var albumSort = prefs.getString("album_sort", "recents")!!
    /** Big cover tiles (default, like Spotify / YouTube Music / Symfonium) or a list. */
    private var albumGrid = prefs.getBoolean("album_tiles", true)

    val adapter = MediaAdapter()
    private val albumAdapter = AlbumAdapter()
    private var shown: List<VideoItem> = emptyList()

    init {
        if (images) {
            fab.text = "Add images"
            empty.text = "No images yet.\nTap “Add images” to pick photos or pictures from your device."
        }
        fab.setOnClickListener { if (showAlbums && openAlbumId == null) newAlbum() else onAdd() }
        chipAlbums.setOnClickListener {
            showAlbums = chipAlbums.isChecked
            openAlbumId = null
            refresh()
        }
        chipSort.setOnClickListener {
            val opts = sorts()
            choose("Sort", opts.map { it.second }, opts.indexOfFirst { it.first == sort }) {
                sort = opts[it].first
                prefs.edit().putString("${tab}_sort", sort).apply()
                if (sort == "color") measureThenRefresh() else refresh()
            }
        }
        chipReverse.setOnClickListener {
            reversed = chipReverse.isChecked
            prefs.edit().putBoolean("${tab}_rev", reversed).apply()
            refresh()
        }
        chipColor.setOnClickListener { pickColor() }
        chipRes.setOnClickListener { pickResolution() }
        chipAspect.setOnClickListener {
            choose("Aspect ratio", ImmichPage.ASPECTS.map { it.label }, aspectIndex) { aspectIndex = it; refresh() }
        }
        chipClear.setOnClickListener {
            colorPick = ""; resIndex = 0; resMode = "min"; aspectIndex = 0
            sort = "added"; reversed = false
            prefs.edit().putString("${tab}_sort", sort).putBoolean("${tab}_rev", false).apply()
            refresh()
        }
        albumSortBtn.setOnClickListener {
            choose("Sort albums by", ALBUM_SORTS.map { it.second }, ALBUM_SORTS.indexOfFirst { it.first == albumSort }) {
                albumSort = ALBUM_SORTS[it].first
                prefs.edit().putString("album_sort", albumSort).apply()
                refresh()
            }
        }
        albumViewBtn.setOnClickListener {
            albumGrid = !albumGrid
            prefs.edit().putBoolean("album_tiles", albumGrid).apply()
            refresh()
        }
        // Album tiles per row follow the width (rotation, foldables, tablets).
        list.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or2, _ ->
            if (r - l != or2 - ol && showAlbums && openAlbumId == null && albumGrid) list.post { refresh() }
        }
        root.findViewById<View>(R.id.albumBackBtn).setOnClickListener { closeAlbum() }
        root.findViewById<View>(R.id.albumMenuBtn).setOnClickListener { openAlbum()?.let { albumOptions(it) } }
        refresh()
    }

    // ---- what is shown ---------------------------------------------------------------

    private fun sorts() = buildList {
        add("added" to "Date added (newest first)"); add("name" to "Name")
        if (!images) add("length" to "Length")
        add("color" to "Colour"); add("aspect" to "Aspect ratio"); add("resolution" to "Resolution")
    }

    fun openAlbum(): Album? = Store.state.albums.firstOrNull { it.id == openAlbumId }

    /** The items the grid shows now (for "Select all" and the toolbar actions). Empty on the album list. */
    fun items(): List<VideoItem> = if (showAlbums && openAlbumId == null) emptyList() else shown

    private fun compute(): List<VideoItem> {
        val s = Store.state
        val album = openAlbum()
        // An album shows all its items (videos and images), in album order.
        var l = if (album != null) album.items.mapNotNull { Store.video(it) } else s.videos.filter { it.image == images }
        // filters
        if (colorPick.isNotEmpty()) l = l.filter { it.color != 0 && colorName(it.color) == colorPick }
        if (resIndex != 0) {
            val r = ImmichPage.RESOLUTIONS[resIndex]
            val (sw, sh) = screenSize(act)
            val (rw, rh) = if (r.screen) sw to sh else r.w to r.h
            val rl = maxOf(rw, rh); val rs = minOf(rw, rh)
            l = l.filter {
                val lo = maxOf(it.width, it.height); val sh2 = minOf(it.width, it.height)
                it.width > 0 && when (resMode) {
                    "exact" -> lo == rl && sh2 == rs
                    "max" -> lo <= rl && sh2 <= rs
                    else -> lo >= rl && sh2 >= rs
                }
            }
        }
        if (aspectIndex != 0) {
            val a = ImmichPage.ASPECTS[aspectIndex]
            val (sw, sh) = screenSize(act)
            val ratio = if (a.screen) sw.toFloat() / sh else a.ratio
            l = l.filter { it.width > 0 && it.height > 0 && kotlin.math.abs(it.width.toFloat() / it.height - ratio) <= ratio * a.tol }
        }
        // sorting
        val grey = setOf("grey", "white", "black")
        l = when (sort) {
            "name" -> l.sortedBy { it.name.lowercase() }
            "length" -> l.sortedByDescending { it.playLengthMs }
            // Rainbow order by colour family (red … pink, brown, then white, grey, black), unmeasured last.
            "color" -> l.sortedWith(compareBy<VideoItem> {
                if (it.color == 0) Int.MAX_VALUE else ImmichApi.COLORS.indexOfFirst { c -> c.first == colorName(it.color) }
            }.thenBy { if (it.color == 0 || colorName(it.color) in grey) -lum(it.color) else (hue(it.color) + 30f) % 360f })
            "aspect" -> l.sortedByDescending { if (it.height > 0) it.width.toFloat() / it.height else 0f }
            "resolution" -> l.sortedByDescending { it.width.toLong() * it.height }
            // Newest first: the library list is in the order items were added.
            else -> l.reversed()
        }
        if (reversed) l = l.reversed()
        return l
    }

    fun refresh() {
        val s = Store.state
        if (openAlbumId != null && openAlbum() == null) openAlbumId = null // deleted
        val albumList = showAlbums && openAlbumId == null
        chipAlbums.isChecked = showAlbums
        // Sorting/filter chips apply to items, not to the album list.
        listOf(chipSort, chipReverse, chipColor, chipRes, chipAspect).forEach { it.visibility = if (albumList) View.GONE else View.VISIBLE }
        albumBar.visibility = if (albumList) View.VISIBLE else View.GONE
        albumHeader.visibility = if (openAlbumId != null) View.VISIBLE else View.GONE
        updateChips(albumList)
        if (albumList) {
            fab.text = "New album"
            fab.setIconResource(R.drawable.ic_add)
            albumSortBtn.text = ALBUM_SORTS.first { it.first == albumSort }.second
            albumViewBtn.setImageResource(if (albumGrid) R.drawable.ic_view_list else R.drawable.ic_view_grid)
            albumViewBtn.contentDescription = if (albumGrid) "Show as list" else "Show as grid"
            albumAdapter.albums = sortedAlbums()
            val lm = list.layoutManager
            val cols = albumColumns()
            if (albumGrid && (lm !is GridLayoutManager || lm.spanCount != cols)) list.layoutManager = GridLayoutManager(act, cols)
            else if (!albumGrid && (lm !is LinearLayoutManager || lm is GridLayoutManager)) list.layoutManager = LinearLayoutManager(act)
            albumAdapter.grid = albumGrid
            if (list.adapter !== albumAdapter) list.adapter = albumAdapter else albumAdapter.notifyDataSetChanged()
            empty.text = "No albums yet.\nTap “New album”, or hold videos/images and tap the album button to add them to one."
            empty.visibility = if (s.albums.isEmpty()) View.VISIBLE else View.GONE
        } else {
            fab.text = if (images) "Add images" else "Add videos"
            shown = compute()
            val lm = list.layoutManager
            if (lm !is GridLayoutManager || lm.spanCount != 3) list.layoutManager = GridLayoutManager(act, 3)
            if (list.adapter !== adapter) list.adapter = adapter else adapter.notifyDataSetChanged()
            val album = openAlbum()
            if (album != null) {
                albumTitle.text = album.name
                albumSubtitle.text = albumInfo(album)
                empty.text = "This album is empty.\nHold videos or images in the Videos/Images tab, then tap the album button to add them."
                empty.visibility = if (album.items.none { Store.video(it) != null }) View.VISIBLE else View.GONE
            } else {
                empty.text = if (images) "No images yet.\nTap “Add images” to pick photos or pictures from your device."
                else "No videos yet.\nTap “Add videos” to pick some from your device."
                empty.visibility = if (s.videos.none { it.image == images }) View.VISIBLE
                else View.GONE
            }
            if (empty.visibility == View.GONE && shown.isEmpty()) {
                empty.text = "Nothing matches these filters."
                empty.visibility = View.VISIBLE
            }
        }
        onViewChanged()
    }

    /** Keep the album view across screen rotation. */
    fun save(out: android.os.Bundle) {
        out.putBoolean("${tab}_albums", showAlbums)
        out.putString("${tab}_album", openAlbumId)
    }

    fun restore(b: android.os.Bundle?) {
        if (b == null) return
        showAlbums = b.getBoolean("${tab}_albums")
        openAlbumId = b.getString("${tab}_album")
        refresh()
    }

    /** Back: leave the open album, then the album list. True if handled. */
    fun goBack(): Boolean {
        if (openAlbumId != null) { closeAlbum(); return true }
        if (showAlbums) { showAlbums = false; refresh(); return true }
        return false
    }

    fun canGoBack() = openAlbumId != null || showAlbums

    private fun closeAlbum() {
        openAlbumId = null
        selected.clear()
        refresh()
    }

    private fun updateChips(albumList: Boolean) {
        chipSort.text = "Sort: " + (sorts().firstOrNull { it.first == sort }?.second?.substringBefore(" (") ?: "Date added") + " ▾"
        chipReverse.isChecked = reversed
        chipColor.text = (if (colorPick.isEmpty()) "Colour" else colorPick.replaceFirstChar { it.uppercase() }) + " ▾"
        chipColor.chipIcon = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ImmichApi.COLORS.firstOrNull { it.first == colorPick }?.second ?: Color.TRANSPARENT)
            setStroke(2, Color.GRAY)
        }
        chipColor.isChipIconVisible = colorPick.isNotEmpty()
        chipRes.text = (if (resIndex == 0) "Resolution" else {
            val m = when (resMode) { "exact" -> "= "; "max" -> "≤ "; else -> "≥ " }
            m + ImmichPage.RESOLUTIONS[resIndex].label(act)
        }) + " ▾"
        chipAspect.text = (if (aspectIndex == 0) "Aspect ratio" else ImmichPage.ASPECTS[aspectIndex].label) + " ▾"
        chipClear.visibility = if (!albumList && (colorPick.isNotEmpty() || resIndex != 0 || aspectIndex != 0 || sort != "added" || reversed))
            View.VISIBLE else View.GONE
    }

    /** Colours are measured from thumbnails; make sure every item has one before sorting/filtering by it. */
    private fun measureThenRefresh() {
        val todo = Store.state.videos.filter { it.color == 0 }
        if (todo.isNotEmpty()) Toast.makeText(act, "Measuring colours…", Toast.LENGTH_SHORT).show()
        Thumbs.measureColors(act, todo) { if (!act.isDestroyed) refresh() }
        refresh()
    }

    // ---- dialogs ---------------------------------------------------------------------

    private fun choose(title: String, items: List<String>, checked: Int, then: (Int) -> Unit) {
        MaterialAlertDialogBuilder(act)
            .setTitle(title)
            .setSingleChoiceItems(items.toTypedArray(), checked) { d, i -> d.dismiss(); then(i) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickColor() {
        val dp = act.resources.displayMetrics.density
        val grid = GridLayout(act).apply { columnCount = 4; setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), 0) }
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        ImmichApi.COLORS.forEach { (name, fill) ->
            grid.addView(View(act).apply {
                val size = (52 * dp).toInt()
                layoutParams = GridLayout.LayoutParams().apply { width = size; height = size; setMargins((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt()) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fill)
                    setStroke((if (name == colorPick) 4 * dp else 1 * dp).toInt(), if (name == colorPick) Color.parseColor("#6750A4") else Color.GRAY)
                }
                contentDescription = name
                setOnClickListener {
                    colorPick = if (name == colorPick) "" else name // tap the chosen colour again to clear
                    dialog.dismiss()
                    measureThenRefresh()
                }
            })
        }
        dialog = MaterialAlertDialogBuilder(act)
            .setTitle("Colour")
            .setMessage("Videos and images whose overall colour is in this family.")
            .setView(grid)
            .setNegativeButton("Cancel", null)
            .apply { if (colorPick.isNotEmpty()) setNeutralButton("Any colour") { _, _ -> colorPick = ""; refresh() } }
            .show()
    }

    private fun pickResolution() {
        val r = ImmichPage.RESOLUTIONS
        val labels = r.indices.map { if (it == 0) "Any resolution" else r[it].label(act) }
        val modeLabel = { when (resMode) { "exact" -> "Exactly"; "max" -> "At most"; else -> "At least" } }
        val dialog = MaterialAlertDialogBuilder(act)
            .setTitle("Resolution")
            .setSingleChoiceItems(labels.toTypedArray(), resIndex) { d, i -> d.dismiss(); resIndex = i; refresh() }
            .setNeutralButton("${modeLabel()} ⟳", null) // cycles ≥ / = / ≤ without closing
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { b ->
            resMode = when (resMode) { "min" -> "exact"; "exact" -> "max"; else -> "min" }
            (b as Button).text = "${modeLabel()} ⟳"
            if (resIndex != 0) refresh()
        }
    }

    // ---- albums ----------------------------------------------------------------------

    /** As many album tiles per row as fit at about [ALBUM_TILE_DP] wide each (at least 2). */
    private fun albumColumns(): Int {
        val dm = act.resources.displayMetrics
        val w = (if (list.width > 0) list.width else dm.widthPixels) - list.paddingLeft - list.paddingRight
        return (w / (ALBUM_TILE_DP * dm.density)).toInt().coerceAtLeast(2)
    }

    private fun sortedAlbums(): List<Album> {
        val a = Store.state.albums
        return when (albumSort) {
            "added" -> a.sortedByDescending { it.created }
            "name" -> a.sortedBy { it.name.lowercase() }
            "count" -> a.sortedByDescending { al -> al.items.count { Store.video(it) != null } }
            else -> a.sortedByDescending { it.updated }
        }
    }

    private fun newAlbum() {
        askPlaylistName(act, "New album", "", hint = "Album name") { name ->
            Store.state.albums.add(Album(name = name))
            Store.save()
        }
    }

    private fun albumOptions(a: Album) {
        MaterialAlertDialogBuilder(act)
            .setTitle(a.name)
            .setItems(arrayOf("Rename", "Delete album")) { _, i ->
                if (i == 0) askPlaylistName(act, "Rename album", a.name, hint = "Album name") { n -> a.name = n; Store.save() }
                else MaterialAlertDialogBuilder(act)
                    .setTitle("Delete “${a.name}”?")
                    .setMessage("Only the album is deleted. Its videos and images stay in the app and on your device.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        Store.state.albums.removeAll { it.id == a.id }
                        if (openAlbumId == a.id) openAlbumId = null
                        Store.save()
                    }
                    .show()
            }
            .show()
    }

    /** Remove the selected items from the open album (they stay in the app). */
    fun removeSelectedFromAlbum(done: () -> Unit) {
        val a = openAlbum() ?: return
        val n = a.items.count { it in selected }
        if (n == 0) { Toast.makeText(act, "Select items to remove from the album", Toast.LENGTH_SHORT).show(); return }
        a.items.removeAll { it in selected }
        Store.save()
        Toast.makeText(act, "Removed $n from “${a.name}”", Toast.LENGTH_SHORT).show()
        done()
    }

    private inner class AlbumAdapter : RecyclerView.Adapter<AlbumAdapter.VH>() {
        var albums: List<Album> = emptyList()
        var grid = false

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.albumCover)
            val emptyIcon: View = v.findViewById(R.id.albumEmptyIcon)
            val name: TextView = v.findViewById(R.id.albumName)
            val info: TextView = v.findViewById(R.id.albumInfo)
        }

        override fun getItemViewType(position: Int) = if (grid) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(
            LayoutInflater.from(parent.context).inflate(if (viewType == 1) R.layout.item_album_tile else R.layout.item_album_row, parent, false),
        )
        override fun getItemCount() = albums.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val a = albums[position]
            h.name.text = a.name
            h.info.text = if (grid) albumInfo(a).removePrefix("Album · ") else albumInfo(a)
            // The first item is the cover.
            val first = a.items.firstNotNullOfOrNull { Store.video(it) }
            if (first != null) { Thumbs.load(h.cover, first); h.emptyIcon.visibility = View.GONE }
            else { h.cover.tag = null; h.cover.setImageDrawable(null); h.emptyIcon.visibility = View.VISIBLE }
            h.itemView.setOnClickListener {
                openAlbumId = a.id
                selected.clear()
                refresh()
            }
            h.itemView.setOnLongClickListener { albumOptions(a); true }
        }
    }

    // ---- item grid -------------------------------------------------------------------

    inner class MediaAdapter : RecyclerView.Adapter<MediaAdapter.VH>() {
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

        override fun getItemCount() = if (showAlbums && openAlbumId == null) 0 else shown.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val s = Store.state
            val v = shown.getOrNull(position) ?: return
            h.name.text = v.name
            h.duration.text = if (v.trimmed) "✂ " + formatDuration(v.playLengthMs) else formatDuration(v.durationMs)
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
            h.itemView.setOnClickListener { if (selecting()) onToggle(v) else onOpen(v) }
            h.itemView.setOnLongClickListener { onToggle(v); true }
        }
    }

    companion object {
        /** Target width of an album tile. */
        const val ALBUM_TILE_DP = 160
        val ALBUM_SORTS = listOf("recents" to "Recents", "added" to "Recently added", "name" to "Alphabetical", "count" to "Most items")

        fun albumInfo(a: Album): String {
            val items = a.items.mapNotNull { Store.video(it) }
            val v = items.count { !it.image }; val i = items.size - v
            val parts = listOfNotNull(
                if (v > 0) "$v video${if (v == 1) "" else "s"}" else null,
                if (i > 0) "$i image${if (i == 1) "" else "s"}" else null,
            )
            return "Album · " + parts.ifEmpty { listOf("empty") }.joinToString(" · ")
        }

        private fun rgb(c: Int) = floatArrayOf(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)
        fun colorName(c: Int) = ImmichApi.colorName(rgb(c))
        private fun hue(c: Int): Float { val hsv = FloatArray(3); Color.colorToHSV(c, hsv); return hsv[0] }
        private fun lum(c: Int): Float { val r = rgb(c); return (maxOf(r[0], r[1], r[2]) + minOf(r[0], r[1], r[2])) / 2 }
    }
}

/** Add [ids] to albums the user picks (or a new one). */
fun chooseAlbums(act: AppCompatActivity, ids: List<String>, done: () -> Unit) {
    if (ids.isEmpty()) { Toast.makeText(act, "Select items to add", Toast.LENGTH_SHORT).show(); return }
    val s = Store.state
    val albums = s.albums.sortedByDescending { it.updated }
    fun addTo(targets: List<Album>) {
        val now = System.currentTimeMillis()
        targets.forEach { a ->
            ids.forEach { if (it !in a.items) a.items.add(it) }
            a.updated = now
        }
        Store.save()
        Toast.makeText(act, "Added ${ids.size} to ${if (targets.size == 1) "“${targets[0].name}”" else "${targets.size} albums"}", Toast.LENGTH_SHORT).show()
        done()
    }
    fun create() = askPlaylistName(act, "New album", "", hint = "Album name") { name ->
        val a = Album(name = name); s.albums.add(a); addTo(listOf(a))
    }
    if (albums.isEmpty()) { create(); return }
    val checked = BooleanArray(albums.size)
    MaterialAlertDialogBuilder(act)
        .setTitle("Add ${ids.size} to albums")
        .setMultiChoiceItems(albums.map { it.name }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
        .setNeutralButton("New album") { _, _ -> create() }
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Add") { _, _ -> albums.filterIndexed { i, _ -> checked[i] }.takeIf { it.isNotEmpty() }?.let { addTo(it) } }
        .show()
}
