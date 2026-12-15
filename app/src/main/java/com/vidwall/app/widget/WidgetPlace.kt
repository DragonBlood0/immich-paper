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
    class Place(val rect: Rect, val dw: Int, val dh: Int)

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
        prefs(ctx).edit().putString("w$id", "${r.left},${r.top},${r.right},${r.bottom},$dw,$dh").apply()
    }

    fun get(ctx: Context, id: Int): Place? {
        val v = prefs(ctx).getString("w$id", null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return null
        if (v.size != 6) return null
        return Place(Rect(v[0], v[1], v[2], v[3]), v[4], v[5])
    }

    fun forget(ctx: Context, id: Int) {
        prefs(ctx).edit().remove("w$id").apply()
    }
}
