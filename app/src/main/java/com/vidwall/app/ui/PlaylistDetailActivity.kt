package com.vidwall.app.ui

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.LongVideoPolicy
import com.vidwall.app.model.PlayOrder
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.PlaylistSettings
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.Scheduler
import java.util.Collections

/**
 * One playlist, opened like a music-app playlist: cover, name, Play / Shuffle,
 * then its videos top to bottom. Tap a video to play the playlist from there.
 */
class PlaylistDetailActivity : AppCompatActivity() {

    private lateinit var p: PlaylistSettings
    private lateinit var toolbar: MaterialToolbar
    private val adapter = DetailAdapter()
    private lateinit var touchHelper: ItemTouchHelper
    private val listener: () -> Unit = { onStoreChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val pl = Store.state.playlist(intent.getStringExtra(EXTRA_ID))
        if (pl == null) { finish(); return }
        p = pl

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_playlist_detail)
        findViewById<View>(R.id.root).padForSystemBars()
        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.playlist_detail)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_rename -> askPlaylistName(this, "Rename playlist", p.name) { p.name = it; Store.save() }
                R.id.action_delete -> confirmDelete()
            }
            true
        }

        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        // Show the playlist name in the toolbar once the big title scrolls away.
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val first = (rv.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                toolbar.title = if (first > 0) p.name else ""
            }
        })
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder) =
                if (vh is DetailAdapter.HeaderVH) 0 else super.getMovementFlags(rv, vh)
            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition - 1
                val to = b.bindingAdapterPosition - 1
                if (from < 0 || to < 0) return false
                Collections.swap(p.entries, from, to)
                adapter.notifyItemMoved(from + 1, to + 1)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun isLongPressDragEnabled() = true
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                adapter.notifyDataSetChanged()
                Store.save()
            }
        })
        touchHelper.attachToRecyclerView(list)
    }

    override fun onStart() {
        super.onStart()
        if (!::p.isInitialized) return
        Store.addListener(listener)
        onStoreChanged()
    }

    override fun onStop() {
        Store.removeListener(listener)
        super.onStop()
    }

    private fun onStoreChanged() {
        if (Store.state.playlist(p.id) == null) { finish(); return }
        adapter.notifyDataSetChanged()
    }

    private fun isPlaying(): Boolean {
        val s = Store.state
        return s.activePlaylistId == p.id && Scheduler.playlistActive(s)
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete “${p.name}”?")
            .setMessage("Only the playlist is deleted. The videos stay in the app and on your device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                val s = Store.state
                s.playlists.removeAll { it.id == p.id }
                if (s.activePlaylistId == p.id) s.activePlaylistId = null
                Store.save()
                finish()
            }
            .show()
    }

    private fun showAddDialog() {
        val s = Store.state
        if (s.videos.isEmpty()) {
            Toast.makeText(this, "Add videos in the Videos tab first", Toast.LENGTH_LONG).show()
            return
        }
        val available = s.videos.filter { v -> p.entries.none { it.videoId == v.id } }
        if (available.isEmpty()) {
            Toast.makeText(this, "All your videos are already in this playlist", Toast.LENGTH_SHORT).show()
            return
        }
        val checked = BooleanArray(available.size)
        MaterialAlertDialogBuilder(this)
            .setTitle("Add to “${p.name}”")
            .setMultiChoiceItems(available.map { "${it.name}  (${if (it.image) "image" else formatDuration(it.durationMs)})" }.toTypedArray(), checked) { _, i, c ->
                checked[i] = c
            }
            .setNeutralButton("Add all") { _, _ ->
                available.forEach { p.entries.add(PlaylistEntry(it.id)) }
                Store.save()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                available.filterIndexed { i, _ -> checked[i] }.forEach { p.entries.add(PlaylistEntry(it.id)) }
                Store.save()
            }
            .show()
    }

    private fun move(from: Int, to: Int) {
        if (from < 0 || to < 0 || to >= p.entries.size) return
        Collections.swap(p.entries, from, to)
        Store.save()
    }

    private fun editWindow(e: PlaylistEntry) {
        MaterialAlertDialogBuilder(this)
            .setTitle("When should this video play?")
            .setItems(arrayOf("Choose a time range…", "Any time")) { _, which ->
                if (which == 1) {
                    e.startMin = -1; e.endMin = -1; Store.save()
                } else {
                    pickTime("From", if (e.startMin >= 0) e.startMin else 8 * 60) { start ->
                        pickTime("Until", if (e.endMin >= 0) e.endMin else 12 * 60) { end ->
                            if (start == end) {
                                Toast.makeText(this, "Start and end can't be the same", Toast.LENGTH_SHORT).show()
                            } else {
                                e.startMin = start; e.endMin = end; Store.save()
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun pickTime(title: String, initial: Int, done: (Int) -> Unit) {
        TimePickerDialog(this, { _, h, m -> done(h * 60 + m) }, initial / 60, initial % 60, DateFormat.is24HourFormat(this))
            .apply { setTitle(title) }
            .show()
    }

    private fun rulesText(): String {
        val order = when (p.order) {
            PlayOrder.SORTED -> "In order"
            PlayOrder.RANDOM -> "Shuffle"
            PlayOrder.TIME_OF_DAY -> "By time of day"
        }
        return "$order  ·  changes every ${formatSpan(p.intervalMs)}" + if (p.playFull) "  ·  full videos" else ""
    }

    private inner class DetailAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        inner class HeaderVH(view: View) : RecyclerView.ViewHolder(view) {
            val cover: View = view.findViewById(R.id.cover)
            val name: TextView = view.findViewById(R.id.hName)
            val info: TextView = view.findViewById(R.id.hInfo)
            val rules: TextView = view.findViewById(R.id.hRules)
            val shuffle: ImageButton = view.findViewById(R.id.hShuffle)
            val add: View = view.findViewById(R.id.hAdd)
            val settings: View = view.findViewById(R.id.hSettings)
            val play: FloatingActionButton = view.findViewById(R.id.hPlay)
            val timeHint: View = view.findViewById(R.id.hTimeHint)
            val empty: View = view.findViewById(R.id.hEmpty)
        }

        inner class EntryVH(view: View) : RecyclerView.ViewHolder(view) {
            val handle: ImageView = view.findViewById(R.id.handle)
            val thumb: ImageView = view.findViewById(R.id.thumb)
            val name: TextView = view.findViewById(R.id.name)
            val details: TextView = view.findViewById(R.id.details)
            val up: View = view.findViewById(R.id.upBtn)
            val down: View = view.findViewById(R.id.downBtn)
            val time: View = view.findViewById(R.id.timeBtn)
            val remove: View = view.findViewById(R.id.removeBtn)
        }

        override fun getItemViewType(position: Int) = if (position == 0) 0 else 1
        override fun getItemCount() = p.entries.size + 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == 0) HeaderVH(inf.inflate(R.layout.header_playlist_detail, parent, false))
            else EntryVH(inf.inflate(R.layout.item_playlist_entry, parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is HeaderVH) bindHeader(holder) else bindEntry(holder as EntryVH, position - 1)
        }

        private fun bindHeader(h: HeaderVH) {
            val playing = isPlaying()
            bindCover(h.cover, p)
            h.name.text = p.name
            h.info.text = (if (playing) "Playing as wallpaper  ·  " else "") + playlistInfo(p)
            h.rules.text = rulesText()
            val shuffleOn = p.order == PlayOrder.RANDOM
            h.shuffle.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(h.shuffle, if (shuffleOn) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurfaceVariant),
            )
            h.shuffle.contentDescription = if (shuffleOn) "Shuffle on" else "Shuffle off"
            h.shuffle.setOnClickListener {
                p.order = if (p.order == PlayOrder.RANDOM) PlayOrder.SORTED else PlayOrder.RANDOM
                Store.save()
                Toast.makeText(this@PlaylistDetailActivity, if (p.order == PlayOrder.RANDOM) "Shuffle on" else "Shuffle off", Toast.LENGTH_SHORT).show()
            }
            h.add.setOnClickListener { showAddDialog() }
            h.settings.setOnClickListener {
                startActivity(Intent(this@PlaylistDetailActivity, PlaylistSettingsActivity::class.java).putExtra(PlaylistSettingsActivity.EXTRA_ID, p.id))
            }
            h.play.setImageResource(if (playing) R.drawable.ic_stop else R.drawable.ic_play)
            h.play.contentDescription = if (playing) "Stop playlist" else "Play playlist"
            h.play.setOnClickListener {
                if (playing) {
                    Store.state.activePlaylistId = null
                    Store.save()
                } else if (p.entries.none { Store.video(it.videoId) != null }) {
                    Toast.makeText(this@PlaylistDetailActivity, "Add some videos first", Toast.LENGTH_SHORT).show()
                } else {
                    Controller.playPlaylist(this@PlaylistDetailActivity, p)
                    Toast.makeText(this@PlaylistDetailActivity, "Playing “${p.name}”", Toast.LENGTH_SHORT).show()
                }
            }
            h.timeHint.visibility = if (p.order == PlayOrder.TIME_OF_DAY) View.VISIBLE else View.GONE
            h.empty.visibility = if (p.entries.isEmpty()) View.VISIBLE else View.GONE
        }

        @SuppressLint("ClickableViewAccessibility")
        private fun bindEntry(h: EntryVH, index: Int) {
            val e = p.entries[index]
            val v = Store.video(e.videoId)
            val now = isPlaying() && p.currentId == e.videoId
            h.name.text = (if (now) "▶ " else "") + (v?.name ?: "(missing video)")
            h.name.setTextColor(
                MaterialColors.getColor(h.name, if (now) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface),
            )
            val parts = mutableListOf(if (v?.image == true) "Image" else formatDuration(v?.durationMs ?: 0))
            if (p.order == PlayOrder.TIME_OF_DAY) {
                parts += if (e.hasWindow) "${formatMinuteOfDay(e.startMin)} – ${formatMinuteOfDay(e.endMin)}" else "any time"
            }
            if (v != null && Scheduler.tooLong(p, v.durationMs)) parts += "skipped: too long"
            else if (v != null && p.playFull && p.limitEnabled && p.policy == LongVideoPolicy.CUT &&
                v.durationMs > p.intervalMs && v.durationMs > p.limitMs) parts += "cut at ${formatSpan(p.intervalMs)}"
            else if (v != null && p.playFull && v.durationMs > p.intervalMs) parts += "plays in full"
            h.details.text = parts.joinToString("  ·  ")
            if (v != null) Thumbs.load(h.thumb, v) else h.thumb.setImageDrawable(null)
            h.time.visibility = if (p.order == PlayOrder.TIME_OF_DAY) View.VISIBLE else View.GONE

            // Tap: play the playlist from this video. Double tap: open the video's preview to edit it.
            val gestures = GestureDetector(this@PlaylistDetailActivity, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (v != null) {
                        Controller.playPlaylist(this@PlaylistDetailActivity, p, fromVideoId = v.id)
                        Toast.makeText(this@PlaylistDetailActivity, "Playing “${v.name}”", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (v != null) startActivity(
                        Intent(this@PlaylistDetailActivity, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, v.id),
                    )
                    return true
                }
            })
            h.itemView.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev); false }
            h.itemView.setOnClickListener { } // keeps the touch ripple; actions come from the gestures above
            h.handle.setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(h)
                false
            }
            h.up.setOnClickListener { h.bindingAdapterPosition.let { if (it > 0) move(it - 1, it - 2) } }
            h.down.setOnClickListener { h.bindingAdapterPosition.let { if (it > 0) move(it - 1, it) } }
            h.time.setOnClickListener { editWindow(e) }
            h.remove.setOnClickListener {
                val pos = h.bindingAdapterPosition - 1
                if (pos >= 0) {
                    p.entries.removeAt(pos)
                    if (p.currentId == e.videoId) p.currentId = null
                    Store.save()
                }
            }
        }
    }

    companion object { const val EXTRA_ID = "playlist" }
}
