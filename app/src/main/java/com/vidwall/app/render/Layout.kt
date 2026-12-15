package com.vidwall.app.render

import android.graphics.RectF
import com.vidwall.app.model.Placement
import com.vidwall.app.model.ScaleMode
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Geometry for the four scale modes, in screen pixels. */
object Layout {

    /** Rotation in 0..360. */
    fun normalize(deg: Float): Float = ((deg % 360f) + 360f) % 360f

    /** Whole quarter turns (0..3) closest to the rotation. */
    fun quarter(deg: Float): Int = ((normalize(deg) / 90f).roundToInt()) % 4

    /** What is left after the quarter turns: -45..45 degrees. */
    fun fine(deg: Float): Float {
        var f = normalize(deg) - quarter(deg) * 90f
        if (f > 180f) f -= 360f
        if (f < -180f) f += 360f
        return f
    }

    /** Size of the content as it stands on screen: width and height swap at 90 and 270 degrees. */
    fun contentSize(p: Placement, vw: Int, vh: Int): Pair<Int, Int> =
        if (quarter(p.rotation) % 2 == 1) vh to vw else vw to vh

    /**
     * The four corners to draw, in triangle-strip order bottom-left, bottom-right, top-left, top-right:
     * screen pixels (x, y) and texture coordinates (u, v; v = 0 at the bottom of the picture).
     */
    class Geometry(val x: FloatArray, val y: FloatArray, val u: FloatArray, val v: FloatArray)

    fun geometry(p: Placement, vw: Int, vh: Int, sw: Int, sh: Int): Geometry {
        val (cw, ch) = contentSize(p, vw, vh)
        val r = quad(p, cw, ch, sw, sh)
        var a = r.width()
        var b = r.height()
        val cx = r.centerX()
        val cy = r.centerY()
        val f = fine(p.rotation)
        val rad = Math.toRadians(f.toDouble())
        if (f != 0f && a > 0f && b > 0f) {
            val c = abs(cos(rad)).toFloat()
            val s = abs(sin(rad)).toFloat()
            val k = when (p.mode) {
                // Grow just enough that the tilted picture still covers the screen (no empty corners).
                ScaleMode.COVER, ScaleMode.FILL -> {
                    val w = sw + 2 * abs(cx - sw / 2f)
                    val h = sh + 2 * abs(cy - sh / 2f)
                    max(1f, max((w * c + h * s) / a, (w * s + h * c) / b))
                }
                // Shrink so the whole tilted picture stays visible.
                ScaleMode.FIT -> min(1f, min(sw / (a * c + b * s), sh / (a * s + b * c)))
                ScaleMode.FREE -> 1f
            }
            a *= k; b *= k
        }
        // Corners around the centre (y points down), strip order BL, BR, TL, TR, turned clockwise by f.
        val dx = floatArrayOf(-a / 2, a / 2, -a / 2, a / 2)
        val dy = floatArrayOf(b / 2, b / 2, -b / 2, -b / 2)
        val cs = cos(rad).toFloat()
        val sn = sin(rad).toFloat()
        val x = FloatArray(4) { cx + dx[it] * cs - dy[it] * sn }
        val y = FloatArray(4) { cy + dx[it] * sn + dy[it] * cs }
        // Texture: content corners clockwise TL, TR, BR, BL. Turning the content q quarters clockwise puts
        // content corner (i - q) at screen corner i. Strip corners BL, BR, TL, TR are clockwise 3, 2, 0, 1.
        val cu = floatArrayOf(0f, 1f, 1f, 0f)
        val cv = floatArrayOf(1f, 1f, 0f, 0f)
        val q = quarter(p.rotation)
        val order = intArrayOf(3, 2, 0, 1)
        // Mirror left-right as seen on screen: swap the left and right corners' texture (BL<->BR, TL<->TR).
        val src = if (p.mirror) intArrayOf(1, 0, 3, 2) else intArrayOf(0, 1, 2, 3)
        val u = FloatArray(4) { val k = ((order[src[it]] - q) % 4 + 4) % 4; cu[k] }
        val v = FloatArray(4) { val k = ((order[src[it]] - q) % 4 + 4) % 4; cv[k] }
        return Geometry(x, y, u, v)
    }

    fun quad(p: Placement, vw: Int, vh: Int, sw: Int, sh: Int): RectF {
        val w = sw.toFloat()
        val h = sh.toFloat()
        if (vw <= 0 || vh <= 0 || p.mode == ScaleMode.FILL) return RectF(0f, 0f, w, h)
        val fit = min(w / vw, h / vh)
        val cover = max(w / vw, h / vh)
        return when (p.mode) {
            ScaleMode.FIT -> centered(vw * fit, vh * fit, w / 2, h / 2)
            ScaleMode.COVER -> {
                val qw = vw * cover * p.coverZoom
                val qh = vh * cover * p.coverZoom
                val ox = (qw - w) / 2
                val oy = (qh - h) / 2
                centered(qw, qh, w / 2 + p.coverX * ox, h / 2 + p.coverY * oy)
            }
            ScaleMode.FREE -> {
                val qw = vw * fit * p.freeScale
                val qh = vh * fit * p.freeScale
                centered(qw, qh, w / 2 + p.freeX * w, h / 2 + p.freeY * h)
            }
            ScaleMode.FILL -> RectF(0f, 0f, w, h)
        }
    }

    private fun centered(qw: Float, qh: Float, cx: Float, cy: Float) =
        RectF(cx - qw / 2, cy - qh / 2, cx + qw / 2, cy + qh / 2)

    /** Move the video by a finger delta (pixels). Cover stays inside the screen, Free goes anywhere. */
    fun pan(p: Placement, videoW: Int, videoH: Int, sw: Int, sh: Int, dx: Float, dy: Float) {
        if (sw <= 0 || sh <= 0) return
        val (vw, vh) = contentSize(p, videoW, videoH)
        when (p.mode) {
            ScaleMode.COVER -> {
                if (vw <= 0 || vh <= 0) return
                val cover = max(sw.toFloat() / vw, sh.toFloat() / vh) * p.coverZoom
                val ox = (vw * cover - sw) / 2
                val oy = (vh * cover - sh) / 2
                if (ox > 0.5f) p.coverX = (p.coverX + dx / ox).coerceIn(-1f, 1f)
                if (oy > 0.5f) p.coverY = (p.coverY + dy / oy).coerceIn(-1f, 1f)
            }
            ScaleMode.FREE -> {
                p.freeX = (p.freeX + dx / sw).coerceIn(-3f, 3f)
                p.freeY = (p.freeY + dy / sh).coerceIn(-3f, 3f)
            }
            else -> Unit
        }
    }

    fun zoom(p: Placement, factor: Float) {
        when (p.mode) {
            ScaleMode.COVER -> p.coverZoom = (p.coverZoom * factor).coerceIn(1f, 8f)
            ScaleMode.FREE -> p.freeScale = (p.freeScale * factor).coerceIn(0.05f, 10f)
            else -> Unit
        }
    }
}
