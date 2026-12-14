package com.vidwall.app.ui

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.LongVideoPolicy
import com.vidwall.app.model.PlayOrder
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.PlaylistSettings
import com.vidwall.app.playback.Scheduler
import java.util.Collections


/** The Playlist tab: the playlist's videos in play order. Settings live in [PlaylistSettingsActivity]. */
class PlaylistPage(private val act: AppCompatActivity, private val root: View) {

    private val p: PlaylistSettings get() = Store.state.playlist
    private val summary: TextView = root.findViewById(R.id.playlistSummary)
    private val timeHint: TextView = root.findViewById(R.id.timeHint)
    private val emptyEntries: TextView = root.findViewById(R.id.emptyEntries)
    private val adapter = EntryAdapter()
    private lateinit var touchHelper: ItemTouchHelper

    init {
        val list = root.findViewById<RecyclerView>(R.id.entries)
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition
                val to = b.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                Collections.swap(p.entries, from, to)
                adapter.notifyItemMoved(from, to)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun isLongPressDragEnabled() = true
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                adapter.notifyDataSetChanged()
                save()
            }
        })
        touchHelper.attachToRecyclerView(list)
        root.findViewById<View>(R.id.addBtn).setOnClickListener { showAddDialog() }
        refresh()
    }

    /** Called when the stored state changed. */
    fun refresh() {
        updateDerived()
        adapter.notifyDataSetChanged()
    }

    private fun save() {
        Store.save()
        updateDerived()
    }

    private fun updateDerived() {
        val order = when (p.order) {
            PlayOrder.SORTED -> "in order"
            PlayOrder.RANDOM -> "random"
            PlayOrder.TIME_OF_DAY -> "by time of day"
        }
        summary.text = (if (p.enabled) "Playlist ON" else "Playlist OFF (turn it on in settings, top right)") +
            "  ·  ${p.entries.size} videos  ·  $order  ·  every ${formatSpan(p.intervalMs)}" +
            if (p.playFull) "  ·  full videos" else ""
        timeHint.visibility = if (p.order == PlayOrder.TIME_OF_DAY) View.VISIBLE else View.GONE
        emptyEntries.visibility = if (p.entries.isEmpty()) View.VISIBLE else View.GONE
    }

    // ---- entries ----------------------------------------------------------------

    private fun showAddDialog() {
        val s = Store.state
        val available = s.videos.filter { v -> p.entries.none { it.videoId == v.id } }
        if (s.videos.isEmpty()) {
            Toast.makeText(act, "Add videos in the Videos tab first", Toast.LENGTH_LONG).show()
            return
        }
        if (available.isEmpty()) {
            Toast.makeText(act, "All your videos are already in the playlist", Toast.LENGTH_SHORT).show()
            return
        }
        val checked = BooleanArray(available.size)
        MaterialAlertDialogBuilder(act)
            .setTitle("Add to playlist")
            .setMultiChoiceItems(available.map { "${it.name}  (${formatDuration(it.durationMs)})" }.toTypedArray(), checked) { _, i, c ->
                checked[i] = c
            }
            .setNeutralButton("Add all") { _, _ ->
                available.forEach { p.entries.add(PlaylistEntry(it.id)) }
                save(); adapter.notifyDataSetChanged()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                available.filterIndexed { i, _ -> checked[i] }.forEach { p.entries.add(PlaylistEntry(it.id)) }
                save(); adapter.notifyDataSetChanged()
            }
            .show()
    }

    private fun move(from: Int, to: Int) {
        if (to < 0 || to >= p.entries.size) return
        Collections.swap(p.entries, from, to)
        adapter.notifyItemMoved(from, to)
        adapter.notifyItemChanged(from)
        adapter.notifyItemChanged(to)
        save()
    }

    private fun editWindow(e: PlaylistEntry) {
        MaterialAlertDialogBuilder(act)
            .setTitle("When should this video play?")
            .setItems(arrayOf("Choose a time range…", "Any time")) { _, which ->
                if (which == 1) {
                    e.startMin = -1; e.endMin = -1; save(); adapter.notifyDataSetChanged()
                } else {
                    pickTime("From", if (e.startMin >= 0) e.startMin else 8 * 60) { start ->
                        pickTime("Until", if (e.endMin >= 0) e.endMin else 12 * 60) { end ->
                            if (start == end) {
                                Toast.makeText(act, "Start and end can't be the same", Toast.LENGTH_SHORT).show()
                            } else {
                                e.startMin = start; e.endMin = end; save(); adapter.notifyDataSetChanged()
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun pickTime(title: String, initial: Int, done: (Int) -> Unit) {
        TimePickerDialog(act, { _, h, m -> done(h * 60 + m) }, initial / 60, initial % 60, DateFormat.is24HourFormat(act))
            .apply { setTitle(title) }
            .show()
    }

    private inner class EntryAdapter : RecyclerView.Adapter<EntryAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val handle: ImageView = view.findViewById(R.id.handle)
            val thumb: ImageView = view.findViewById(R.id.thumb)
            val name: TextView = view.findViewById(R.id.name)
            val details: TextView = view.findViewById(R.id.details)
            val up: View = view.findViewById(R.id.upBtn)
            val down: View = view.findViewById(R.id.downBtn)
            val time: View = view.findViewById(R.id.timeBtn)
            val remove: View = view.findViewById(R.id.removeBtn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_playlist_entry, parent, false))

        override fun getItemCount() = p.entries.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(h: VH, position: Int) {
            val e = p.entries[position]
            val v = Store.video(e.videoId)
            h.name.text = "${position + 1}. ${v?.name ?: "(missing video)"}"
            val parts = mutableListOf(formatDuration(v?.durationMs ?: 0))
            if (p.order == PlayOrder.TIME_OF_DAY) {
                parts += if (e.hasWindow) "${formatMinuteOfDay(e.startMin)} – ${formatMinuteOfDay(e.endMin)}" else "any time"
            }
            if (v != null && Scheduler.tooLong(p, v.durationMs)) parts += "skipped: too long"
            else if (v != null && p.playFull && p.limitEnabled && p.policy == LongVideoPolicy.CUT &&
                v.durationMs > p.intervalMs && v.durationMs > p.limitMs) parts += "cut at ${formatSpan(p.intervalMs)}"
            else if (v != null && p.playFull && v.durationMs > p.intervalMs) parts += "plays in full"
            if (Store.state.playlist.currentId == e.videoId && Scheduler.playlistActive(Store.state)) parts += "▶ now"
            h.details.text = parts.joinToString("  ·  ")
            if (v != null) Thumbs.load(h.thumb, v) else h.thumb.setImageDrawable(null)
            h.time.visibility = if (p.order == PlayOrder.TIME_OF_DAY) View.VISIBLE else View.GONE

            h.handle.setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(h)
                false
            }
            h.up.setOnClickListener { h.bindingAdapterPosition.let { if (it >= 0) move(it, it - 1) } }
            h.down.setOnClickListener { h.bindingAdapterPosition.let { if (it >= 0) move(it, it + 1) } }
            h.time.setOnClickListener { editWindow(e) }
            h.remove.setOnClickListener {
                val pos = h.bindingAdapterPosition
                if (pos >= 0) {
                    p.entries.removeAt(pos)
                    notifyDataSetChanged()
                    save()
                }
            }
        }
    }
}
