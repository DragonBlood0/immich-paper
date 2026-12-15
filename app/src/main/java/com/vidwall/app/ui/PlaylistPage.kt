package com.vidwall.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.Scheduler

/**
 * The Playlist tab: all playlists. Tap one to open it. Hold one (or use the toolbar's select button)
 * for select mode: each row gets a checkbox, and the selected playlists can be deleted.
 */
class PlaylistPage(
    private val act: AppCompatActivity,
    root: View,
    /** Ids of the selected playlists (shared with the toolbar). */
    private val selected: MutableSet<String>,
    /** Whether select mode is on. */
    private val selecting: () -> Boolean,
    /** Called after the selection changed. */
    private val onSelectionChanged: () -> Unit,
) {

    private val empty: TextView = root.findViewById(R.id.emptyPlaylists)
    private val adapter = ListAdapter()

    init {
        val list = root.findViewById<RecyclerView>(R.id.playlists)
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        root.findViewById<View>(R.id.newPlaylistBtn).setOnClickListener {
            createPlaylist(act) { openPlaylist(act, it) }
        }
        refresh()
    }

    fun refresh() {
        empty.visibility = if (Store.state.playlists.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun toggle(id: String) {
        if (!selected.remove(id)) selected.add(id)
        onSelectionChanged()
    }

    fun selectAll() {
        val ids = Store.state.playlists.map { it.id }
        if (selected.containsAll(ids)) selected.clear() else selected.addAll(ids)
        onSelectionChanged()
    }

    /** Ask, then delete the selected playlists. [done] runs after deleting. */
    fun deleteSelected(done: () -> Unit) {
        val s = Store.state
        val doomed = s.playlists.filter { it.id in selected }
        if (doomed.isEmpty()) {
            Toast.makeText(act, "Select playlists to delete", Toast.LENGTH_SHORT).show()
            return
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(act)
            .setTitle(if (doomed.size == 1) "Delete “${doomed[0].name}”?" else "Delete ${doomed.size} playlists?")
            .setMessage("Only the playlists are deleted. Their videos and images stay in the app and on your device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                val ids = doomed.map { it.id }.toSet()
                s.playlists.removeAll { it.id in ids }
                if (s.activePlaylistId in ids) s.activePlaylistId = null
                Store.save()
                done()
            }
            .show()
    }

    fun notifyChanged() = adapter.notifyDataSetChanged()

    private inner class ListAdapter : RecyclerView.Adapter<ListAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val cover: View = view.findViewById(R.id.cover)
            val name: TextView = view.findViewById(R.id.plName)
            val info: TextView = view.findViewById(R.id.plInfo)
            val playing: View = view.findViewById(R.id.plPlaying)
            val play: ImageButton = view.findViewById(R.id.plPlay)
            val check: com.google.android.material.checkbox.MaterialCheckBox = view.findViewById(R.id.plCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_playlist, parent, false))

        override fun getItemCount() = Store.state.playlists.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val s = Store.state
            val p = s.playlists[position]
            val active = s.activePlaylistId == p.id && Scheduler.playlistActive(s)
            h.name.text = p.name
            h.name.setTextColor(
                if (active) com.google.android.material.color.MaterialColors.getColor(h.name, androidx.appcompat.R.attr.colorPrimary)
                else com.google.android.material.color.MaterialColors.getColor(h.name, com.google.android.material.R.attr.colorOnSurface),
            )
            h.info.text = (if (active) "Playing  ·  " else "") + playlistInfo(p)
            h.playing.visibility = if (active) View.VISIBLE else View.GONE
            h.play.setImageResource(if (active) R.drawable.ic_stop else R.drawable.ic_play)
            h.play.contentDescription = if (active) "Stop playlist" else "Play playlist"
            bindCover(h.cover, p)
            val sel = selecting()
            h.check.visibility = if (sel) View.VISIBLE else View.GONE
            h.play.visibility = if (sel) View.GONE else View.VISIBLE
            h.check.setOnCheckedChangeListener(null)
            h.check.isChecked = p.id in selected
            h.check.setOnCheckedChangeListener { _, on ->
                if (on) selected.add(p.id) else selected.remove(p.id)
                onSelectionChanged()
            }
            h.itemView.isActivated = p.id in selected
            h.itemView.setOnClickListener { if (selecting()) toggle(p.id) else openPlaylist(act, p) }
            h.itemView.setOnLongClickListener { toggle(p.id); true }
            h.play.setOnClickListener {
                if (active) {
                    s.activePlaylistId = null
                    Store.save()
                } else if (p.entries.none { Store.video(it.videoId) != null }) {
                    Toast.makeText(act, "“${p.name}” is empty", Toast.LENGTH_SHORT).show()
                } else {
                    Controller.playPlaylist(act, p)
                }
            }
        }
    }
}
