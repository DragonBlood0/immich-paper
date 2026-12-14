package com.vidwall.app.playback

import android.content.Context
import com.vidwall.app.data.Store
import com.vidwall.app.model.AppState
import com.vidwall.app.model.PlaylistSettings
import com.vidwall.app.model.VideoItem

/** High level actions shared by the app, shortcuts, tiles and the wallpaper itself. */
object Controller {

    /** Videos shown before the current one, most recent last (for "Previous"). */
    private val history = ArrayList<String>()

    /** The video the wallpaper should be showing right now. */
    fun current(s: AppState = Store.state): VideoItem? =
        if (Scheduler.playlistActive(s)) Store.video(s.activePlaylist()!!.currentId)
        else Store.video(s.activeVideoId) ?: s.videos.firstOrNull()

    /** Make sure the active playlist points at a valid video. Returns true if it changed. */
    fun ensurePlaylistCurrent(s: AppState = Store.state): Boolean {
        if (!Scheduler.playlistActive(s)) return false
        val p = s.activePlaylist()!!
        val cur = p.currentId
        if (cur != null && Store.video(cur) != null && p.entries.any { it.videoId == cur }) return false
        p.currentId = Scheduler.next(p, null, false)
        return true
    }

    private fun remember(id: String?) {
        if (id == null) return
        if (history.lastOrNull() != id) history.add(id)
        if (history.size > 100) history.removeAt(0)
    }

    /** Show [id] now (inside the active playlist if it is part of it, else as the single video). */
    private fun show(s: AppState, id: String) {
        val p = s.activePlaylist()
        if (p != null && p.entries.any { it.videoId == id }) p.currentId = id
        else { s.activePlaylistId = null; s.activeVideoId = id }
    }

    /**
     * Skip to the next (or a random) video. With a playlist playing it follows the playlist
     * rules; otherwise it cycles through the whole library. Wallpapers update via Store listeners.
     */
    fun skip(ctx: Context, random: Boolean): VideoItem? {
        Store.init(ctx)
        val s = Store.state
        remember(current(s)?.id)
        if (Scheduler.playlistActive(s)) {
            val p = s.activePlaylist()!!
            p.currentId = Scheduler.next(p, p.currentId, random)
        } else {
            val vids = s.videos
            if (vids.isEmpty()) return null
            val cur = vids.indexOfFirst { it.id == s.activeVideoId }
            val next = if (random && vids.size > 1) vids.filterIndexed { i, _ -> i != cur }.random()
            else vids[(cur + 1).mod(vids.size)]
            s.activeVideoId = next.id
        }
        Store.save()
        return current(s)
    }

    /** Go back to the previously shown video (or the one before in list order). */
    fun previous(ctx: Context): VideoItem? {
        Store.init(ctx)
        val s = Store.state
        val cur = current(s) ?: return null
        while (history.isNotEmpty()) {
            val id = history.removeAt(history.size - 1)
            if (id != cur.id && Store.video(id) != null) {
                show(s, id)
                Store.save()
                return current(s)
            }
        }
        // No history: step back in list order.
        val p = s.activePlaylist()
        val ids = if (Scheduler.playlistActive(s)) p!!.entries.map { it.videoId }.filter { Store.video(it) != null }
        else s.videos.map { it.id }
        if (ids.size < 2) return cur
        val i = ids.indexOf(cur.id)
        show(s, ids[(i - 1).mod(ids.size)])
        Store.save()
        return current(s)
    }

    /** Start playing a playlist (optionally from a given video, or shuffled). */
    fun playPlaylist(ctx: Context, p: PlaylistSettings, fromVideoId: String? = null, shuffle: Boolean = false) {
        Store.init(ctx)
        val s = Store.state
        remember(current(s)?.id)
        s.activePlaylistId = p.id
        p.currentId = when {
            fromVideoId != null -> fromVideoId
            shuffle -> Scheduler.next(p, null, true)
            p.currentId != null && p.entries.any { it.videoId == p.currentId } -> p.currentId
            else -> Scheduler.next(p, null, false)
        }
        Store.save()
    }

    /** Stop the playlist and show a single video. */
    fun playSingle(ctx: Context, videoId: String) {
        Store.init(ctx)
        val s = Store.state
        remember(current(s)?.id)
        s.activePlaylistId = null
        s.activeVideoId = videoId
        Store.save()
    }
}
