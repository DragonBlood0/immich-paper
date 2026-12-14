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

/** The Playlist tab: all playlists. Tap one to open it. */
class PlaylistPage(private val act: AppCompatActivity, root: View) {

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

    private inner class ListAdapter : RecyclerView.Adapter<ListAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val cover: View = view.findViewById(R.id.cover)
            val name: TextView = view.findViewById(R.id.plName)
            val info: TextView = view.findViewById(R.id.plInfo)
            val playing: View = view.findViewById(R.id.plPlaying)
            val play: ImageButton = view.findViewById(R.id.plPlay)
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
            h.itemView.setOnClickListener { openPlaylist(act, p) }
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
