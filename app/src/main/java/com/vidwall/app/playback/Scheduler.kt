package com.vidwall.app.playback

import com.vidwall.app.data.Store
import com.vidwall.app.model.AppState
import com.vidwall.app.model.LongVideoPolicy
import com.vidwall.app.model.PlayOrder
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.PlaylistSettings
import com.vidwall.app.model.VideoItem
import java.util.Calendar

/** Decides which playlist video comes next and how long it stays. */
object Scheduler {

    /** How the engine should treat the video currently playing. */
    enum class Plan {
        /** Single wallpaper (playlist off): loop forever. */
        LOOP_FOREVER,
        /** Switch exactly when the interval elapses (looping if the video is shorter). */
        SWITCH_AT_INTERVAL,
        /** Video is shorter than the interval: loop, and once the interval is over finish the current loop. */
        LOOP_THEN_FINISH,
        /** Longer than the interval but allowed to play full: play once, then switch. */
        PLAY_ONCE,
        /** Longer than the play-in-full maximum: play for that maximum (at least the interval), then switch. */
        SWITCH_AT_LIMIT,
    }

    /** How long a video over the play-in-full maximum plays: the maximum, but never less than the interval. */
    fun cutAfterMs(p: PlaylistSettings): Long = maxOf(p.limitMs, p.intervalMs)

    private val bag = ArrayDeque<String>()
    private var bagOwner: String? = null

    fun nowMinute(): Int {
        val c = Calendar.getInstance()
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    fun inWindow(e: PlaylistEntry, minute: Int): Boolean {
        if (!e.hasWindow) return true
        return if (e.startMin <= e.endMin) minute >= e.startMin && minute < e.endMin
        else minute >= e.startMin || minute < e.endMin // wraps past midnight
    }

    fun playlistActive(s: AppState): Boolean =
        s.activePlaylist()?.entries?.any { Store.video(it.videoId) != null } == true

    /**
     * Videos are never skipped for being long any more (the "skip" choice was removed): a video over the
     * play-in-full limit is cut at the interval instead. Kept so callers stay simple.
     */
    @Suppress("UNUSED_PARAMETER")
    fun tooLong(p: PlaylistSettings, durationMs: Long): Boolean = false

    /** Entries allowed right now, by the time-of-day rule. */
    private fun candidates(p: PlaylistSettings, minute: Int): List<PlaylistEntry> {
        val all = p.entries.filter { Store.video(it.videoId) != null }
        if (p.order != PlayOrder.TIME_OF_DAY) return all
        val timed = all.filter { it.hasWindow && inWindow(it, minute) }
        if (timed.isNotEmpty()) return timed
        val anytime = all.filter { !it.hasWindow }
        return anytime.ifEmpty { all }
    }

    /** Candidates minus skipped long videos (if everything would be skipped, keep them all). */
    fun pool(p: PlaylistSettings, minute: Int = nowMinute()): List<PlaylistEntry> {
        val c = candidates(p, minute)
        val ok = c.filter { !tooLong(p, Store.video(it.videoId)!!.playLengthMs) }
        return ok.ifEmpty { c }
    }

    fun isEligibleNow(p: PlaylistSettings, id: String, minute: Int = nowMinute()) = pool(p, minute).any { it.videoId == id }

    fun next(p: PlaylistSettings, currentId: String?, random: Boolean, minute: Int = nowMinute()): String? {
        val pool = pool(p, minute)
        if (pool.isEmpty()) return null
        val ids = pool.map { it.videoId }.distinct()
        if (random || p.order == PlayOrder.RANDOM) {
            if (ids.size == 1) return ids[0]
            if (bagOwner != p.id) { bag.clear(); bagOwner = p.id }
            // Shuffle bag: every video plays once before any repeats.
            repeat(2) {
                while (bag.isNotEmpty()) {
                    val id = bag.removeFirst()
                    if (id in ids && id != currentId) return id
                }
                bag.addAll(ids.shuffled())
            }
            return ids.filter { it != currentId }.random()
        }
        // Sorted / time of day: follow the user's order.
        val all = p.entries
        val cur = all.indexOfFirst { it.videoId == currentId }
        for (k in 1..all.size) {
            val e = all[(cur + k).mod(all.size)]
            if (e.videoId in ids) return e.videoId
        }
        return ids.first()
    }

    fun plan(s: AppState, v: VideoItem): Plan {
        if (!playlistActive(s)) return Plan.LOOP_FOREVER
        if (v.image) return Plan.SWITCH_AT_INTERVAL // a still image simply stays for the interval
        val p = s.activePlaylist()!!
        val d = v.playLengthMs // only the chosen section plays
        if (!p.playFull || d <= 0) return Plan.SWITCH_AT_INTERVAL
        if (d <= p.intervalMs) return Plan.LOOP_THEN_FINISH
        // Over the maximum: play for the maximum length, then go on.
        if (p.limitEnabled && d > p.limitMs) return Plan.SWITCH_AT_LIMIT
        return Plan.PLAY_ONCE
    }
}
