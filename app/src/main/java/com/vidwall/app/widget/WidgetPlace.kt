package com.vidwall.app.widget

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager

/**
 * Where each placed widget is on the screen, learned from a tap on it (Android doesn't tell an app
 * where its widget sits). Stored with the screen size, so a rotated screen falls back to a guess.
 */
object WidgetPlace {
    /** [pageOffset]: the launcher's wallpaper scroll offset when it was tapped (-1 = unknown). */
    class Place(val rect: Rect, val dw: Int, val dh: Int, val pageOffset: Float = -1f)

    /**
     * The launcher's current wallpaper scroll offset and the step between pages (from the wallpaper's
     * onOffsetsChanged). While swiping between pages, the widget moves by (tapOffset - now) / step screens.
     */
    @Volatile var xOffset = -1f
        private set
    @Volatile var xStep = 0f
        private set
    @Volatile private var velocity = 0f // offset per ms
    @Volatile private var movedAt = 0L

    /** How far ahead to draw while swiping: about the time a widget redraw takes to reach the screen. */
    private const val LEAD_MS = 55f

    /** From the wallpaper's onOffsetsChanged: the new offset, and how fast it is moving. */
    fun setOffset(offset: Float, step: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = (now - movedAt).coerceAtLeast(1L)
        if (xOffset >= 0f && dt < 100) {
            val v = (offset - xOffset) / dt
            velocity = velocity * 0.4f + v * 0.6f // smoothed
        } else {
            velocity = 0f
        }
        xOffset = offset
        xStep = step
        movedAt = now
    }

    /** True while the home screen is being swiped. */
    fun moving() = android.os.SystemClock.uptimeMillis() - movedAt < 120

    /** Where the pages will be when a background drawn now reaches the screen. */
    private fun predictedOffset(): Float {
        val o = xOffset
        if (!moving() || o < 0f) return o
        return (o + velocity * LEAD_MS).coerceIn(0f, 1f)
    }

    /** Widget [p]'s rect right now, following a page swipe. */
    fun current(p: Place): Rect {
        val r = Rect(p.rect)
        val step = xStep
        val now = predictedOffset()
        if (p.pageOffset >= 0f && now >= 0f && step > 0f) {
            r.offset(((p.pageOffset - now) / step * p.dw).toInt(), 0)
        }
        return r
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("widget_place", Context.MODE_PRIVATE)

    /** Full screen size in pixels (the wallpaper covers all of it). */
    fun screen(ctx: Context): Pair<Int, Int> {
        val wm = ctx.getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val p = android.graphics.Point()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p)
            p.x to p.y
        }
    }

    fun save(ctx: Context, id: Int, r: Rect) {
        val (dw, dh) = screen(ctx)
        prefs(ctx).edit().putString("w$id", "${r.left},${r.top},${r.right},${r.bottom},$dw,$dh,$xOffset").apply()
    }

    fun get(ctx: Context, id: Int): Place? {
        val parts = prefs(ctx).getString("w$id", null)?.split(',') ?: return null
        val v = parts.take(6).mapNotNull { it.toIntOrNull() }
        if (v.size != 6) return null
        return Place(Rect(v[0], v[1], v[2], v[3]), v[4], v[5], parts.getOrNull(6)?.toFloatOrNull() ?: -1f)
    }

    fun forget(ctx: Context, id: Int) {
        prefs(ctx).edit().remove("w$id").apply()
    }
}
