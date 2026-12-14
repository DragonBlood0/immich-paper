package com.vidwall.app.render

import android.graphics.RectF
import com.vidwall.app.model.Placement
import com.vidwall.app.model.ScaleMode
import kotlin.math.max
import kotlin.math.min

/** Geometry for the four scale modes, in screen pixels. */
object Layout {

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
    fun pan(p: Placement, vw: Int, vh: Int, sw: Int, sh: Int, dx: Float, dy: Float) {
        if (sw <= 0 || sh <= 0) return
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
