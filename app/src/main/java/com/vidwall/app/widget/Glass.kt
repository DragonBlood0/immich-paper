package com.vidwall.app.widget

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * "Liquid glass" widget background, drawn on the CPU from the wallpaper behind the widget:
 *  - [content]: lightly blurred, a little brighter and more saturated, and bent near the rounded edges
 *    like a thick lens (with a faint colour fringe). Changes with the video.
 *  - [rim]: a thin specular highlight along the edge, lit from the top left, plus a soft inner glow.
 *    Depends only on the widget's size, so it is drawn once and sent as its own layer.
 */
object Glass {

    /** Signed distance into a rounded rectangle (positive inside) and the outward normal at the nearest edge. */
    private class Edge { var dist = 0f; var nx = 0f; var ny = 0f }

    private fun edge(x: Float, y: Float, w: Int, h: Int, r: Float, out: Edge) {
        val px = x - w / 2f
        val py = y - h / 2f
        val qx = abs(px) - (w / 2f - r)
        val qy = abs(py) - (h / 2f - r)
        if (qx > 0f && qy > 0f) {
            val l = hypot(qx, qy).coerceAtLeast(1e-3f)
            out.dist = r - l; out.nx = qx / l * sign(px); out.ny = qy / l * sign(py)
        } else if (qx > qy) {
            out.dist = r - qx; out.nx = if (px >= 0) 1f else -1f; out.ny = 0f
        } else {
            out.dist = r - qy; out.nx = 0f; out.ny = if (py >= 0) 1f else -1f
        }
    }

    /**
     * The moving glass content for a widget of [wPx]×[hPx] screen pixels with corner radius [radiusPx].
     * [crop] is the wallpaper right behind the widget (any resolution, same shape).
     */
    fun content(crop: Bitmap, wPx: Int, hPx: Int, radiusPx: Float, blur: Int, fast: Boolean = false): Bitmap {
        // Mid-swipe the motion hides detail: a smaller image is quicker to draw and to send.
        val k = (if (fast) 150f else 260f) / max(wPx, hPx)
        val w = (wPx * k).roundToInt().coerceAtLeast(8)
        val h = (hPx * k).roundToInt().coerceAtLeast(8)
        val r = (radiusPx * k).coerceIn(1f, min(w, h) / 2f)
        // Glass is clearer than frosted blur: use about half the chosen blur.
        val soft = WidgetStyle.blurred(crop, (blur * 0.5f).roundToInt())
        val base = Bitmap.createScaledBitmap(soft, w, h, true)
        val src = IntArray(w * h)
        base.getPixels(src, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        val band = min(w, h) * 0.24f // how far in from the edge the bending reaches
        val bend = band * 0.85f
        val e = Edge()
        fun at(x: Float, y: Float): Int {
            val xi = x.roundToInt().coerceIn(0, w - 1)
            val yi = y.roundToInt().coerceIn(0, h - 1)
            return src[yi * w + xi]
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val fx = x + 0.5f
                val fy = y + 0.5f
                edge(fx, fy, w, h, r, e)
                var t = (1f - e.dist / band).coerceIn(0f, 1f)
                t *= t
                val off = bend * t
                // Sample further in than the pixel: the edge shows a squeezed copy of what's inside it.
                val sx = fx - e.nx * off
                val sy = fy - e.ny * off
                val fringe = off * 0.08f // a faint colour fringe where the bending is strong
                val cr = (at(sx + e.nx * fringe, sy + e.ny * fringe) shr 16) and 0xFF
                val c = at(sx, sy)
                val cg = (c shr 8) and 0xFF
                val cb = at(sx - e.nx * fringe, sy - e.ny * fringe) and 0xFF
                // A touch more saturation and light, like looking through clear glass.
                val l = 0.299f * cr + 0.587f * cg + 0.114f * cb
                fun tone(v: Int) = ((l + (v - l) * 1.25f) * 1.05f + 10f).roundToInt().coerceIn(0, 255)
                out[y * w + x] = (0xFF shl 24) or (tone(cr) shl 16) or (tone(cg) shl 8) or tone(cb)
            }
        }
        if (base !== soft) base.recycle()
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private var rimKey: String? = null
    private var rimCache: Bitmap? = null

    /** The static edge highlight for a widget of [wPx]×[hPx] with corner radius [radiusPx] (cached). */
    @Synchronized
    fun rim(wPx: Int, hPx: Int, radiusPx: Float): Bitmap {
        val key = "$wPx×$hPx×$radiusPx"
        rimCache?.takeIf { rimKey == key }?.let { return it }
        val k = min(1f, 520f / max(wPx, hPx)) // half-ish resolution is plenty for a soft light
        val w = (wPx * k).roundToInt().coerceAtLeast(8)
        val h = (hPx * k).roundToInt().coerceAtLeast(8)
        val r = (radiusPx * k).coerceIn(1f, min(w, h) / 2f)
        val px = IntArray(w * h)
        val e = Edge()
        // Light from the top left.
        val lx = -0.6f
        val ly = -0.8f
        val line = 1.3f * k * 2f // thin bright line, ~1–2 screen px
        val glow = 14f * k * 2f
        for (y in 0 until h) {
            for (x in 0 until w) {
                edge(x + 0.5f, y + 0.5f, w, h, r, e)
                if (e.dist < 0f) continue
                val facing = e.nx * lx + e.ny * ly // 1 = faces the light, -1 = the far side
                // Both the lit edge and (weaker) the opposite edge catch light, like a real glass slab.
                val spec = 0.25f + 0.75f * max(facing, -facing * 0.55f)
                var a = exp(-e.dist / line) * 0.85f * spec
                a += exp(-e.dist / glow) * 0.22f * max(facing, 0f)
                // A faint sheen over the top of the glass.
                val top = 1f - y.toFloat() / h
                a += 0.06f * top * top
                val alpha = (a.coerceIn(0f, 1f) * 255).roundToInt()
                if (alpha > 0) px[y * w + x] = (alpha shl 24) or 0xFFFFFF
            }
        }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        rimKey = key
        rimCache = bmp
        return bmp
    }
}
