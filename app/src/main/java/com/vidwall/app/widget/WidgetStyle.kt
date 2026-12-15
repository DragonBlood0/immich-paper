package com.vidwall.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

/** How the "Now playing" widget looks. Shared by every placed widget. */
data class WidgetStyle(
    /** true: blurred current video behind a colour layer; false: plain colour. */
    val videoBackground: Boolean = false,
    /** Background (or tint) colour, RGB. */
    val color: Int = DEFAULT_COLOR,
    /** 0..100: opacity of the colour layer. */
    val opacity: Int = 100,
    /** 0..100: blur strength of the video background. */
    val blur: Int = 60,
    /** "auto", "light" or "dark" text and icons. */
    val text: String = "auto",
    /** Show the seek strip (videos). */
    val showSeek: Boolean = true,
    /** Show the name of a playing image / video. */
    val showImageName: Boolean = true,
    val showVideoName: Boolean = true,
    /** How often the blurred background follows the wallpaper: "smooth", "balanced" or "saver". */
    val liveRate: String = "smooth",
) {
    fun save(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean("video", videoBackground).putInt("color", color).putInt("opacity", opacity)
            .putInt("blur", blur).putString("text", text)
            .putBoolean("seek", showSeek).putBoolean("imgName", showImageName).putBoolean("vidName", showVideoName)
            .putString("rate", liveRate).apply()
    }

    companion object {
        const val DEFAULT_COLOR = 0x293042 // Symfonium-like slate blue
        private const val OLD_DEFAULT_COLOR = 0x1B1D24

        val SWATCHES = intArrayOf(
            0x293042, 0x1B1D24, 0x000000, 0x3C3F4A, 0xFFFFFF, 0xE9E3F5,
            0x2B3A67, 0x4A2B67, 0x0E4D4A, 0x1F5130, 0x6B3A12, 0x6E1E2B,
        )

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("widget_style", Context.MODE_PRIVATE)

        fun load(ctx: Context): WidgetStyle {
            val p = prefs(ctx)
            return WidgetStyle(
                p.getBoolean("video", false),
                // The old default colour/opacity move to the new defaults (a colour the user picked stays).
                p.getInt("color", DEFAULT_COLOR).let { if (it == OLD_DEFAULT_COLOR) DEFAULT_COLOR else it },
                p.getInt("opacity", 100).let { if (it == 90 && p.getInt("color", DEFAULT_COLOR) == OLD_DEFAULT_COLOR) 100 else it },
                p.getInt("blur", 60), p.getString("text", "auto") ?: "auto",
                p.getBoolean("seek", true), p.getBoolean("imgName", true), p.getBoolean("vidName", true),
                p.getString("rate", "smooth") ?: "smooth",
            )
        }

        /** Blur by shrinking hard, box-blurring the small image and scaling it back up smoothly. */
        fun blurred(src: Bitmap, strength: Int): Bitmap {
            val t = strength.coerceIn(0, 100) / 100f
            val longSide = (200 - 176 * t).roundToInt().coerceAtLeast(16) // 200px (sharp) .. 24px (very soft)
            val scale = longSide.toFloat() / maxOf(src.width, src.height)
            var small = Bitmap.createScaledBitmap(
                src, (src.width * scale).roundToInt().coerceAtLeast(2), (src.height * scale).roundToInt().coerceAtLeast(2), true,
            )
            if (t > 0f) small = boxBlur(small, if (t < 0.3f) 1 else 2, 3)
            val upScale = 240f / maxOf(small.width, small.height)
            return Bitmap.createScaledBitmap(small, (small.width * upScale).roundToInt(), (small.height * upScale).roundToInt(), true)
        }

        private fun boxBlur(b: Bitmap, r: Int, passes: Int): Bitmap {
            val w = b.width; val h = b.height
            var px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
            var tmp = IntArray(w * h)
            repeat(passes) {
                blurLine(px, tmp, w, h, r, true)
                blurLine(tmp, px, w, h, r, false)
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }

        private fun blurLine(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
            val lines = if (horizontal) h else w
            val len = if (horizontal) w else h
            for (l in 0 until lines) {
                for (i in 0 until len) {
                    var rs = 0; var gs = 0; var bs = 0; var n = 0
                    for (k in -r..r) {
                        val j = (i + k).coerceIn(0, len - 1)
                        val c = if (horizontal) src[l * w + j] else src[j * w + l]
                        rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF; n++
                    }
                    val out = (0xFF shl 24) or ((rs / n) shl 16) or ((gs / n) shl 8) or (bs / n)
                    if (horizontal) dst[l * w + i] = out else dst[i * w + l] = out
                }
            }
        }

        fun averageColor(b: Bitmap): Int {
            val s = Bitmap.createScaledBitmap(b, 1, 1, true)
            return s.getPixel(0, 0) or (0xFF shl 24)
        }

        /**
         * Should text/icons be dark? [videoAvg] is the playing video's average colour: it is behind the
         * widget either way (blurred copy, or the live wallpaper itself showing through the colour).
         */
        fun darkContent(style: WidgetStyle, videoAvg: Int?): Boolean = when (style.text) {
            "light" -> false
            "dark" -> true
            else -> {
                val layer = style.color or (0xFF shl 24)
                val base = videoAvg ?: Color.DKGRAY
                val bg = ColorUtils.blendARGB(base, layer, style.opacity / 100f)
                ColorUtils.calculateLuminance(bg) > 0.5
            }
        }
    }
}
