package com.vidwall.app.playback

import android.content.Context
import com.vidwall.app.data.Store
import com.vidwall.app.model.AppState
import com.vidwall.app.model.VideoItem

/** High level actions shared by the app, shortcuts, tiles and the wallpaper itself. */
object Controller {

    /** The video the wallpaper should be showing right now. */
    fun current(s: AppState = Store.state): VideoItem? =
        if (Scheduler.playlistActive(s)) Store.video(s.playlist.currentId)
        else Store.video(s.activeVideoId) ?: s.videos.firstOrNull()

    /** Make sure the playlist points at a valid video. Returns true if it changed. */
    fun ensurePlaylistCurrent(s: AppState = Store.state): Boolean {
        if (!Scheduler.playlistActive(s)) return false
        val cur = s.playlist.currentId
        if (cur != null && Store.video(cur) != null && s.playlist.entries.any { it.videoId == cur }) return false
        s.playlist.currentId = Scheduler.next(s, null, false)
        return true
    }

    /**
     * Skip to the next (or a random) video. With the playlist on it follows the playlist
     * rules; otherwise it cycles through the whole library. Wallpapers update via Store listeners.
     */
    fun skip(ctx: Context, random: Boolean): VideoItem? {
        Store.init(ctx)
        val s = Store.state
        if (Scheduler.playlistActive(s)) {
            s.playlist.currentId = Scheduler.next(s, s.playlist.currentId, random)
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
}
