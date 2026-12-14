package com.vidwall.app.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.vidwall.app.R
import com.vidwall.app.immich.ImmichAlbum
import com.vidwall.app.immich.ImmichApi
import com.vidwall.app.immich.ImmichAsset
import com.vidwall.app.immich.ImmichConfig
import com.vidwall.app.immich.ImmichDownloads
import com.vidwall.app.immich.ImmichFilters
import com.vidwall.app.immich.ImmichThumbs
import java.util.concurrent.Executors

/**
 * The Immich tab: search the user's Immich library (smart search, file name, album, recent, random),
 * filter (favorites, type, colour, resolution, aspect ratio), sort, favorite, download and set as wallpaper.
 */
class ImmichPage(
    private val act: AppCompatActivity,
    root: View,
    /** Select mode, shared with the activity's toolbar: ids of the selected assets. */
    private val selected: MutableSet<String>,
    private val onSelectionChanged: () -> Unit,
) {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val connectBox: View = root.findViewById(R.id.connectBox)
    private val search: TextInputEditText = root.findViewById(R.id.searchInput)
    private val status: TextView = root.findViewById(R.id.immichStatus)
    private val loading: ProgressBar = root.findViewById(R.id.immichLoading)
    private val chipMode: Chip = root.findViewById(R.id.chipMode)
    private val chipAlbum: Chip = root.findViewById(R.id.chipAlbum)
    private val chipFav: Chip = root.findViewById(R.id.chipFav)
    private val chipType: Chip = root.findViewById(R.id.chipType)
    private val chipColor: Chip = root.findViewById(R.id.chipColor)
    private val chipRes: Chip = root.findViewById(R.id.chipRes)
    private val chipAspect: Chip = root.findViewById(R.id.chipAspect)
    private val chipSort: Chip = root.findViewById(R.id.chipSort)
    private val chipReverse: Chip = root.findViewById(R.id.chipReverse)
    private val chipClear: Chip = root.findViewById(R.id.chipClear)
    val adapter = GridAdapter()

    // search state
    private var mode = "recent"
    private var album: ImmichAlbum? = null
    private var favoritesOnly = false
    private var media = "images" // the library starts on Images, like the desktop plugin
    private var colorPick = ""
    private var resIndex = 0
    private var resMode = "min"
    private var aspectIndex = 0
    private var sort = "default"
    private var reversed = false

    private var raw = mutableListOf<ImmichAsset>() // server order
    var results: List<ImmichAsset> = emptyList(); private set
    private var nextPage: Int? = null
    private var busy = false
    private var seq = 0
    private var scannedTotal = 0
    private var connectedKey = ""
    private var albums: List<ImmichAlbum>? = null

    private val downloadsListener: () -> Unit = { adapter.notifyDataSetChanged() }

    init {
        val grid = root.findViewById<RecyclerView>(R.id.immichGrid)
        val lm = GridLayoutManager(act, 3)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (position == results.size) 3 else 1
        }
        grid.layoutManager = lm
        grid.adapter = adapter
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                // Infinite scroll for unfiltered results; filtered scans keep the button (they can be slow).
                if (dy > 0 && !busy && nextPage != null && !filters().active(emptySet()) &&
                    lm.findLastVisibleItemPosition() >= results.size - 6) load(more = true)
            }
        })

        root.findViewById<View>(R.id.connectBtn).setOnClickListener { openSettings() }
        root.findViewById<TextInputLayout>(R.id.searchLayout).setEndIconOnClickListener { submitSearch() }
        search.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { submitSearch(); true } else false
        }
        chipMode.setOnClickListener { pickMode() }
        chipAlbum.setOnClickListener { pickAlbum() }
        chipFav.setOnClickListener { favoritesOnly = chipFav.isChecked; updateChips(); load() }
        chipType.setOnClickListener {
            choose("Type", TYPES.map { it.second }, TYPES.indexOfFirst { it.first == media }) { media = TYPES[it].first; load() }
        }
        chipColor.setOnClickListener { pickColor() }
        chipRes.setOnClickListener { pickResolution() }
        chipAspect.setOnClickListener {
            choose("Aspect ratio", ASPECTS.map { it.label }, aspectIndex) { aspectIndex = it; load() }
        }
        chipSort.setOnClickListener {
            choose("Sort", SORTS.map { it.second }, SORTS.indexOfFirst { it.first == sort }) { sort = SORTS[it].first; applySort() }
        }
        chipReverse.setOnClickListener { reversed = chipReverse.isChecked; applySort() }
        chipClear.setOnClickListener {
            favoritesOnly = false; media = "images"; colorPick = ""; resIndex = 0; resMode = "min"; aspectIndex = 0
            sort = "default"; reversed = false
            load()
        }
        updateChips()
    }

    // ---- lifecycle -------------------------------------------------------------------

    fun onStart() {
        ImmichDownloads.addListener(downloadsListener)
        refresh()
    }

    fun onStop() = ImmichDownloads.removeListener(downloadsListener)

    /** Called when the tab shows and when settings may have changed. */
    fun refresh() {
        val cfg = ImmichConfig.load(act)
        connectBox.visibility = if (cfg.configured) View.GONE else View.VISIBLE
        val key = "${cfg.base}|${cfg.apiKey.hashCode()}|${cfg.insecureTls}|${cfg.orientation}|${cfg.minWidth}|${cfg.pageSize}|${cfg.hiddenAlbums.sorted()}"
        if (cfg.configured && key != connectedKey) {
            if (connectedKey.substringBefore('|') != key.substringBefore('|')) { albums = null; album = null }
            connectedKey = key
            load()
        }
        adapter.notifyDataSetChanged()
    }

    fun openSettings() = act.startActivity(Intent(act, ImmichSettingsActivity::class.java))

    // ---- search ----------------------------------------------------------------------

    private fun submitSearch() {
        val q = search.text?.toString()?.trim().orEmpty()
        (act.getSystemService(InputMethodManager::class.java))?.hideSoftInputFromWindow(search.windowToken, 0)
        // Typing in Recent / Random / Album means "search for this".
        if (q.isNotEmpty() && mode != "smart" && mode != "filename") mode = "smart"
        if (q.isEmpty() && (mode == "smart" || mode == "filename")) mode = "recent"
        load()
    }

    fun filters(): ImmichFilters {
        val cfg = ImmichConfig.load(act)
        val (sw, sh) = screenSize(act)
        val res = RESOLUTIONS[resIndex]
        val (rw, rh) = when {
            res.screen -> sw to sh
            else -> res.w to res.h
        }
        val asp = ASPECTS[aspectIndex]
        val ratio = if (asp.screen) sw.toFloat() / sh else asp.ratio
        return ImmichFilters(
            favoritesOnly = favoritesOnly, media = media, color = colorPick,
            resW = rw, resH = rh, resMode = resMode,
            aspect = ratio, aspectTol = asp.tol,
            orientation = cfg.orientation, minWidth = cfg.minWidth,
        )
    }

    fun load(more: Boolean = false) {
        updateChips()
        val cfg = ImmichConfig.load(act)
        if (!cfg.configured) return
        if (more && (busy || nextPage == null)) return
        val my = ++seq
        busy = true
        val page = if (more) nextPage!! else 1
        if (!more) {
            raw.clear(); results = emptyList(); nextPage = null; scannedTotal = 0
            adapter.notifyDataSetChanged()
            loading.visibility = View.VISIBLE
            status.text = ""
        } else adapter.notifyItemChanged(results.size)
        val q = search.text?.toString()?.trim().orEmpty()
        val f = filters()
        val m = mode
        val albumId = album?.id.orEmpty()
        io.execute {
            val r = runCatching { ImmichApi(cfg).search(m, q, albumId, page, f) }
            main.post {
                if (my != seq) return@post
                busy = false
                loading.visibility = View.GONE
                r.onSuccess { res ->
                    res.items.forEach { ImmichAssets.byId[it.id] = it }
                    val known = raw.map { it.id }.toHashSet()
                    raw.addAll(res.items.filter { it.id !in known })
                    nextPage = res.nextPage
                    scannedTotal += res.rawCount
                    applySort()
                    val what = when (media) { "videos" -> "videos"; "all" -> "items"; else -> "photos" }
                    status.text = when {
                        results.isEmpty() && res.nextPage != null -> "No matches in the first $scannedTotal $what. Load more searches further."
                        results.isEmpty() -> "Nothing found."
                        f.active(emptySet()) || cfg.hiddenAlbums.isNotEmpty() -> "${results.size} $what (searched $scannedTotal)"
                        else -> "${results.size} $what"
                    }
                }.onFailure {
                    status.text = "${it.message}\nCheck the server and API key in Settings → Immich settings."
                    adapter.notifyDataSetChanged()
                }
            }
        }
    }

    private fun applySort() {
        updateChips()
        val grey = setOf("grey", "white", "black")
        var list: List<ImmichAsset> = when (sort) {
            // Rainbow order of the average colour, greyscale photos last.
            "color" -> raw.sortedWith(compareBy<ImmichAsset> { if (it.hue < 0) 2 else if (it.colorName in grey) 1 else 0 }
                .thenBy { if (it.colorName in grey) -it.lum else it.hue })
            "aspect" -> raw.sortedByDescending { it.ratio }
            "resolution" -> raw.sortedByDescending { it.pixels }
            else -> raw.toList()
        }
        if (reversed) list = list.reversed()
        results = list
        adapter.notifyDataSetChanged()
    }

    // ---- chips -----------------------------------------------------------------------

    private fun updateChips() {
        chipMode.text = MODES.first { it.first == mode }.second + " ▾"
        chipAlbum.visibility = if (mode == "album") View.VISIBLE else View.GONE
        chipAlbum.text = (album?.name ?: "Choose album") + " ▾"
        chipFav.isChecked = favoritesOnly
        chipType.text = TYPES.first { it.first == media }.second + " ▾"
        chipColor.text = if (colorPick.isEmpty()) "Colour ▾" else colorPick.replaceFirstChar { it.uppercase() } + " ▾"
        chipColor.chipIcon = if (colorPick.isEmpty()) null else GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ImmichApi.COLORS.first { it.first == colorPick }.second)
            setStroke(2, Color.GRAY)
        }
        chipColor.isChipIconVisible = colorPick.isNotEmpty()
        chipRes.text = (if (resIndex == 0) "Resolution" else resLabel(resIndex)) + " ▾"
        chipAspect.text = (if (aspectIndex == 0) "Aspect ratio" else ASPECTS[aspectIndex].label) + " ▾"
        chipSort.text = "Sort: " + SORTS.first { it.first == sort }.second + " ▾"
        chipReverse.isChecked = reversed
        chipClear.visibility = if (favoritesOnly || media != "images" || colorPick.isNotEmpty() || resIndex != 0 || aspectIndex != 0 ||
            sort != "default" || reversed) View.VISIBLE else View.GONE
        for (c in listOf(chipType, chipColor, chipRes, chipAspect, chipSort)) c.isCheckable = false
        val active = ColorStateList.valueOf(com.google.android.material.color.MaterialColors.getColor(chipMode, com.google.android.material.R.attr.colorSecondaryContainer))
        fun mark(c: Chip, on: Boolean) { c.chipBackgroundColor = if (on) active else null }
        mark(chipType, media != "images"); mark(chipColor, colorPick.isNotEmpty()); mark(chipRes, resIndex != 0)
        mark(chipAspect, aspectIndex != 0); mark(chipSort, sort != "default")
    }

    private fun resLabel(i: Int): String {
        val sign = when (resMode) { "exact" -> ""; "max" -> "≤ "; else -> "≥ " }
        return sign + RESOLUTIONS[i].label(act)
    }

    private fun choose(title: String, items: List<String>, checked: Int, then: (Int) -> Unit) {
        MaterialAlertDialogBuilder(act)
            .setTitle(title)
            .setSingleChoiceItems(items.toTypedArray(), checked) { d, i -> d.dismiss(); then(i) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickMode() {
        choose("Search mode", MODES.map { it.second }, MODES.indexOfFirst { it.first == mode }) { i ->
            mode = MODES[i].first
            when (mode) {
                "album" -> if (album == null) pickAlbum() else load()
                "smart", "filename" -> {
                    updateChips()
                    if (search.text.isNullOrBlank()) {
                        search.requestFocus()
                        act.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, 0)
                        status.text = if (mode == "smart") "Describe what you're looking for, e.g. “snowy forest at dawn”." else "Type part of a file name."
                    } else load()
                }
                else -> load()
            }
        }
    }

    private fun pickAlbum() {
        val cfg = ImmichConfig.load(act)
        val cached = albums
        if (cached != null) { showAlbums(cached, cfg); return }
        loading.visibility = View.VISIBLE
        io.execute {
            val r = runCatching { ImmichApi(cfg).albums() }
            main.post {
                loading.visibility = View.GONE
                r.onSuccess { albums = it; showAlbums(it, cfg) }
                    .onFailure { Toast.makeText(act, it.message, Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun showAlbums(all: List<ImmichAlbum>, cfg: ImmichConfig) {
        val visible = all.filter { it.id !in cfg.hiddenAlbums } // hidden albums leave the picker too
        if (visible.isEmpty()) { Toast.makeText(act, "No albums", Toast.LENGTH_SHORT).show(); return }
        choose("Album", visible.map { "${it.name}  (${it.count})" }, visible.indexOfFirst { it.id == album?.id }) {
            album = visible[it]; mode = "album"; load()
        }
    }

    private fun pickColor() {
        val dp = act.resources.displayMetrics.density
        val grid = GridLayout(act).apply { columnCount = 4; setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), 0) }
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        fun swatch(name: String, fill: Int?) = View(act).apply {
            val size = (52 * dp).toInt()
            layoutParams = GridLayout.LayoutParams().apply { width = size; height = size; setMargins((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt()) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill ?: Color.TRANSPARENT)
                setStroke((if (name == colorPick) 4 * dp else 1 * dp).toInt(), if (name == colorPick) Color.parseColor("#6750A4") else Color.GRAY)
            }
            contentDescription = name.ifEmpty { "Any colour" }
            setOnClickListener {
                // Tapping the selected colour again clears it.
                colorPick = if (name == colorPick) "" else name
                dialog.dismiss(); load()
            }
        }
        ImmichApi.COLORS.forEach { (n, c) -> grid.addView(swatch(n, c)) }
        dialog = MaterialAlertDialogBuilder(act)
            .setTitle("Colour")
            .setMessage("Photos whose overall colour (from Immich's thumbhash) is in this family.")
            .setView(grid)
            .setNeutralButton("Any colour") { _, _ -> colorPick = ""; load() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickResolution() {
        val labels = RESOLUTIONS.indices.map { if (it == 0) "Any resolution" else RESOLUTIONS[it].label(act) }
        val modeLabel = { when (resMode) { "exact" -> "Exactly"; "max" -> "At most"; else -> "At least" } }
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        dialog = MaterialAlertDialogBuilder(act)
            .setTitle("Resolution")
            .setSingleChoiceItems(labels.toTypedArray(), resIndex) { d, i -> d.dismiss(); resIndex = i; load() }
            .setNeutralButton("${modeLabel()} ⟳", null) // cycles ≥ / = / ≤ without closing
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { b ->
            resMode = when (resMode) { "min" -> "exact"; "exact" -> "max"; else -> "min" }
            (b as Button).text = "${modeLabel()} ⟳"
            if (resIndex != 0) load()
        }
    }

    // ---- select mode -----------------------------------------------------------------

    fun selectAll() {
        if (selected.size == results.size) selected.clear() else results.forEach { selected.add(it.id) }
        onSelectionChanged()
    }

    /** Download the selected items (they appear in the Images / Videos tabs). */
    fun downloadSelected(then: ((List<String>) -> Unit)? = null) {
        val assets = results.filter { it.id in selected }
        if (assets.isEmpty()) return
        val ids = mutableListOf<String>()
        var left = assets.size
        val toFetch = assets.count { !ImmichDownloads.isLocal(it.id) }
        if (toFetch > 0) Toast.makeText(act, "Downloading $toFetch item${if (toFetch == 1) "" else "s"}…", Toast.LENGTH_SHORT).show()
        assets.forEach { a ->
            ImmichDownloads.start(act, a) { item, error ->
                if (item != null) ids += item.id
                else if (error != "Cancelled") Toast.makeText(act.applicationContext, "${a.name}: $error", Toast.LENGTH_LONG).show()
                if (--left == 0) {
                    if (then != null) then(ids)
                    else if (toFetch > 0) Toast.makeText(act.applicationContext, "Downloaded ${ids.size} to the Images / Videos tabs", Toast.LENGTH_SHORT).show()
                }
            }
        }
        selected.clear()
        onSelectionChanged()
    }

    // ---- grid ------------------------------------------------------------------------

    inner class GridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.thumb)
            val kind: TextView = view.findViewById(R.id.kind)
            val state: TextView = view.findViewById(R.id.state)
            val heart: ImageButton = view.findViewById(R.id.heartBtn)
            val download: ImageButton = view.findViewById(R.id.downloadBtn)
            val selFrame: View = view.findViewById(R.id.selFrame)
            val selCheck: View = view.findViewById(R.id.selCheck)
            var asset: ImmichAsset? = null

            init {
                // Same as the Videos / Images tabs: tap opens the preview with its settings, hold selects.
                view.setOnClickListener {
                    val a = asset ?: return@setOnClickListener
                    if (selected.isNotEmpty()) toggle(a) else openEditor(a)
                }
                view.setOnLongClickListener { asset?.let { toggle(it) }; true }
            }
        }

        inner class More(view: View) : RecyclerView.ViewHolder(view) {
            val btn: Button = view.findViewById(R.id.loadMoreBtn)
        }

        override fun getItemCount() = results.size + if (nextPage != null) 1 else 0
        override fun getItemViewType(position: Int) = if (position < results.size) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == 0) VH(inf.inflate(R.layout.item_immich, parent, false))
            else More(inf.inflate(R.layout.item_load_more, parent, false))
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            if (h is More) {
                h.btn.isEnabled = !busy
                h.btn.text = if (busy) "Loading…" else "Load more"
                h.btn.setOnClickListener { load(more = true) }
                return
            }
            h as VH
            val a = results[position]
            h.asset = a
            ImmichThumbs.load(h.thumb, a.id)
            h.kind.text = when (a.kind) {
                "video" -> "▶ " + formatDuration(a.durationMs)
                "gif" -> "GIF"
                else -> ""
            }
            h.kind.visibility = if (h.kind.text.isEmpty()) View.GONE else View.VISIBLE
            val progress = downloadProgress(a)
            val local = progress == null && ImmichDownloads.isLocal(a.id)
            h.state.text = progress ?: if (local) "✓ On phone" else ""
            h.state.visibility = if (h.state.text.isEmpty()) View.GONE else View.VISIBLE
            h.heart.setImageResource(if (a.favorite) R.drawable.ic_heart_filled else R.drawable.ic_heart)
            h.heart.contentDescription = if (a.favorite) "Unfavorite in Immich" else "Favorite in Immich"
            h.heart.setOnClickListener { toggleImmichFavorite(act, a) { notifyItemChanged(h.bindingAdapterPosition) } }
            h.download.setImageResource(when {
                progress != null -> R.drawable.ic_close
                local -> R.drawable.ic_done
                else -> R.drawable.ic_download
            })
            h.download.contentDescription = when { progress != null -> "Cancel download"; local -> "On this phone"; else -> "Download" }
            h.download.setOnClickListener {
                when {
                    ImmichDownloads.job(a.id) != null -> ImmichDownloads.cancel(a.id)
                    ImmichDownloads.isLocal(a.id) -> openEditor(a)
                    else -> ImmichDownloads.start(act, a) { item, error ->
                        if (item == null && error != "Cancelled") Toast.makeText(act.applicationContext, error, Toast.LENGTH_LONG).show()
                    }
                }
            }
            val isSel = a.id in selected
            h.selFrame.visibility = if (isSel) View.VISIBLE else View.GONE
            h.selCheck.visibility = if (isSel) View.VISIBLE else View.GONE
        }
    }

    private fun toggle(a: ImmichAsset) {
        if (!selected.remove(a.id)) selected.add(a.id)
        onSelectionChanged()
    }

    /** The usual preview screen (Fill / Fit / Cover / Free, volume, Playlists, Apply); streams items not downloaded yet. */
    private fun openEditor(a: ImmichAsset) {
        val local = ImmichDownloads.local(a.id)
        val i = Intent(act, EditorActivity::class.java)
        if (local != null) i.putExtra(EditorActivity.EXTRA_ID, local.id) else i.putExtra(EditorActivity.EXTRA_IMMICH_ID, a.id)
        act.startActivity(i)
    }

    // ---- option tables (same presets as the desktop plugin) ----------------------------

    class Res(val key: String, val w: Int = 0, val h: Int = 0, val name: String = "", val screen: Boolean = false) {
        fun label(ctx: android.content.Context): String = when {
            screen -> screenSize(ctx).let { "My screen (${it.first}×${it.second})" }
            else -> "$w×$h" + if (name.isNotEmpty()) " ($name)" else ""
        }
    }

    class Aspect(val label: String, val ratio: Float = 0f, val tol: Float = 0.04f, val screen: Boolean = false)

    companion object {
        val MODES = listOf("smart" to "Smart search", "filename" to "File name", "album" to "Album", "recent" to "Recent", "random" to "Random")
        val TYPES = listOf("all" to "All types", "images" to "Images", "videos" to "Videos")
        val SORTS = listOf("default" to "Default", "color" to "Colour", "aspect" to "Aspect ratio", "resolution" to "Resolution")
        val RESOLUTIONS = listOf(
            Res("any"), Res("screen", screen = true),
            Res("hd", 1280, 720, "HD"), Res("wxga", 1366, 768), Res("hdplus", 1600, 900, "HD+"),
            Res("fhd", 1920, 1080, "Full HD"), Res("qhd", 2560, 1440, "QHD"), Res("uwqhd", 3440, 1440),
            Res("4k", 3840, 2160, "4K"), Res("5k", 5120, 2880, "5K"),
        )
        val ASPECTS = listOf(
            Aspect("Any aspect ratio"), Aspect("Same as my screen", tol = 0.04f, screen = true),
            Aspect("9:16", 9f / 16, 0.03f), Aspect("16:9", 16f / 9, 0.03f), Aspect("16:10", 16f / 10, 0.03f),
            Aspect("21:9", 43f / 18, 0.05f), Aspect("32:9", 32f / 9, 0.04f), Aspect("3:2", 3f / 2, 0.03f),
            Aspect("4:3", 4f / 3, 0.03f), Aspect("1:1", 1f, 0.03f),
        )
    }
}
