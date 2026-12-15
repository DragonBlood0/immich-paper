package com.vidwall.app.playback

import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-process link between the wallpaper engine and the widget: the engine publishes the played
 * position of the current video, and the widget's seek strip asks the engine to jump.
 */
object PlaybackBus {
    @Volatile var itemId: String? = null
        private set
    @Volatile var positionMs = 0L
        private set
    @Volatile var durationMs = 0L
        private set

    private val seekers = CopyOnWriteArraySet<(Float) -> Unit>()

    fun publish(id: String?, pos: Long, dur: Long) {
        itemId = id; positionMs = pos; durationMs = dur
    }

    /** Played fraction (0..1) of [id], or null when unknown. */
    fun fraction(id: String?): Float? =
        if (id != null && id == itemId && durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else null

    fun addSeeker(s: (Float) -> Unit) { seekers.add(s) }
    fun removeSeeker(s: (Float) -> Unit) { seekers.remove(s) }

    /** Jump the playing video to [fraction] of its length. */
    fun seek(fraction: Float) = seekers.forEach { it(fraction.coerceIn(0f, 1f)) }
}
