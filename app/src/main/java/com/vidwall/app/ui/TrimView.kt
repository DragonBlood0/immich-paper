package com.vidwall.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Video-editor style trim bar: a strip of frames, a handle at each end of the chosen section (the rest
 * is dimmed), and a playhead. Drag a handle to move that end, or drag anywhere else to scrub.
 */
class TrimView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    enum class Part { START, END, PLAYHEAD }

    interface Listener {
        /** A drag started on [part] (the preview should pause). */
        fun onDragStart(part: Part)
        /** [part] moved to [ms] while dragging. */
        fun onDrag(part: Part, ms: Long)
        /** The finger was lifted. */
        fun onDragEnd(part: Part)
    }

    var listener: Listener? = null
    var durationMs = 0L
        set(v) { field = v; invalidate() }
    var startMs = 0L
        private set
    var endMs = 0L
        private set
    var positionMs = 0L
        set(v) { field = v; invalidate() }
    /** Shortest section allowed. */
    var minSectionMs = 1000L

    private val frames = ArrayList<Bitmap>()
    private val dp = resources.displayMetrics.density
    private val handleW = 16 * dp
    private val accent = 0xFFFFC94A.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var dragging: Part? = null
    private val src = Rect()
    private val dst = RectF()

    fun setSection(start: Long, end: Long) {
        startMs = start; endMs = end
        invalidate()
    }

    fun setFrames(list: List<Bitmap>) {
        frames.clear(); frames.addAll(list)
        invalidate()
    }

    private val left get() = handleW
    private val right get() = width - handleW
    private fun xOf(ms: Long): Float = if (durationMs <= 0) left else left + (right - left) * (ms.toFloat() / durationMs)
    private fun msOf(x: Float): Long =
        if (durationMs <= 0) 0L else (((x - left) / (right - left)).coerceIn(0f, 1f) * durationMs).toLong()

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val top = 4 * dp
        val bottom = h - 4 * dp
        // Frame strip (or a plain track while the frames load).
        paint.style = Paint.Style.FILL
        paint.color = 0xFF2A2D36.toInt()
        c.drawRoundRect(left, top, right, bottom, 6 * dp, 6 * dp, paint)
        if (frames.isNotEmpty()) {
            val cellW = (right - left) / frames.size
            frames.forEachIndexed { i, b ->
                // centre-crop each frame into its cell
                val cellAspect = cellW / (bottom - top)
                val bw = b.width; val bh = b.height
                if (bw.toFloat() / bh > cellAspect) {
                    val w = (bh * cellAspect).toInt(); src.set((bw - w) / 2, 0, (bw + w) / 2, bh)
                } else {
                    val hh = (bw / cellAspect).toInt(); src.set(0, (bh - hh) / 2, bw, (bh + hh) / 2)
                }
                dst.set(left + i * cellW, top, left + (i + 1) * cellW + 0.5f, bottom)
                c.drawBitmap(b, src, dst, framePaint)
            }
        }
        if (durationMs <= 0) return
        val xs = xOf(startMs)
        val xe = xOf(endMs)
        // Dim what doesn't play.
        paint.color = 0xB0000000.toInt()
        c.drawRect(left, top, xs, bottom, paint)
        c.drawRect(xe, top, right, bottom, paint)
        // Section frame: top and bottom lines plus a handle on each end.
        paint.color = accent
        c.drawRect(xs, top - 2 * dp, xe, top + 1 * dp, paint)
        c.drawRect(xs, bottom - 1 * dp, xe, bottom + 2 * dp, paint)
        c.drawRoundRect(xs - handleW, top - 2 * dp, xs, bottom + 2 * dp, 5 * dp, 5 * dp, paint)
        c.drawRoundRect(xe, top - 2 * dp, xe + handleW, bottom + 2 * dp, 5 * dp, 5 * dp, paint)
        paint.color = 0xFF3A2A00.toInt()
        val gy = h / 2
        c.drawRoundRect(xs - handleW / 2 - 1.5f * dp, gy - 9 * dp, xs - handleW / 2 + 1.5f * dp, gy + 9 * dp, 2 * dp, 2 * dp, paint)
        c.drawRoundRect(xe + handleW / 2 - 1.5f * dp, gy - 9 * dp, xe + handleW / 2 + 1.5f * dp, gy + 9 * dp, 2 * dp, 2 * dp, paint)
        // Playhead.
        val xp = xOf(positionMs.coerceIn(0L, durationMs))
        paint.color = 0xFFFFFFFF.toInt()
        c.drawRoundRect(xp - 1.5f * dp, 0f, xp + 1.5f * dp, h, 1.5f * dp, 1.5f * dp, paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (durationMs <= 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val xs = xOf(startMs) - handleW / 2
                val xe = xOf(endMs) + handleW / 2
                val slop = 28 * dp
                val ds = abs(e.x - xs)
                val de = abs(e.x - xe)
                val part = when {
                    ds <= slop && ds <= de -> Part.START
                    de <= slop -> Part.END
                    else -> Part.PLAYHEAD
                }
                dragging = part
                listener?.onDragStart(part)
                move(part, e.x)
            }
            MotionEvent.ACTION_MOVE -> dragging?.let { move(it, e.x) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging?.let { listener?.onDragEnd(it) }
                dragging = null
            }
        }
        return true
    }

    private fun move(part: Part, x: Float) {
        val gap = minOf(minSectionMs, durationMs)
        when (part) {
            Part.START -> {
                // The handle sits left of the section start: aim at its inner edge.
                startMs = msOf(x + handleW / 2).coerceIn(0L, (endMs - gap).coerceAtLeast(0L))
                positionMs = startMs
                listener?.onDrag(part, startMs)
            }
            Part.END -> {
                endMs = msOf(x - handleW / 2).coerceIn((startMs + gap).coerceAtMost(durationMs), durationMs)
                positionMs = endMs
                listener?.onDrag(part, endMs)
            }
            Part.PLAYHEAD -> {
                positionMs = msOf(x).coerceIn(startMs, endMs)
                listener?.onDrag(part, positionMs)
            }
        }
        invalidate()
    }
}
