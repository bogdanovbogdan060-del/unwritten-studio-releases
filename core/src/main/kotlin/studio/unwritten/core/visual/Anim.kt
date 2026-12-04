package studio.unwritten.core.visual

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

object Ease {
    fun clamp01(t: Double) = t.coerceIn(0.0, 1.0)
    fun outCubic(t: Double) = 1 - (1 - clamp01(t)).pow(3)
    fun inOutCubic(t: Double): Double { val x = clamp01(t); return if (x < 0.5) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2 }
    fun inOutSine(t: Double) = -(cos(PI * clamp01(t)) - 1) / 2
    fun outBack(t: Double): Double { val x = clamp01(t); val c1 = 1.70158; val c3 = c1 + 1; return 1 + c3 * (x - 1).pow(3) + c1 * (x - 1).pow(2) }
    fun outExpo(t: Double) = if (t >= 1) 1.0 else 1 - 2.0.pow(-10 * clamp01(t))
    /** 0→1 over [start, start+len] seconds. */
    fun window(t: Double, start: Double, len: Double) = clamp01((t - start) / len)
    fun pulse(t: Double, hz: Double) = (sin(2 * PI * hz * t) + 1) / 2
}

/** Deterministic hash noise (no state) so any frame can be re-rendered identically after a crash. */
object Noise {
    fun hash(x: Int, y: Int = 0, seed: Int = 0): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0x7fffffff) / 2147483647f
    }
    fun smooth(t: Double, seed: Int = 0): Float {
        val i = kotlin.math.floor(t).toInt(); val f = (t - i).toFloat()
        val a = hash(i, 0, seed); val b = hash(i + 1, 0, seed)
        val u = f * f * (3 - 2 * f)
        return a + (b - a) * u
    }
}

object TextLayout {
    fun wrap(c: Canvas2D, text: String, paint: Paint, maxWidth: Float): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var cur = StringBuilder()
        for (w in words) {
            val cand = if (cur.isEmpty()) w else "$cur $w"
            if (c.measureText(cand, paint) <= maxWidth || cur.isEmpty()) { cur = StringBuilder(cand) } else { lines += cur.toString(); cur = StringBuilder(w) }
        }
        if (cur.isNotEmpty()) lines += cur.toString()
        return lines
    }

    /** Shrinks the font until the text fits in [maxLines] lines of [maxWidth]. */
    fun fit(c: Canvas2D, text: String, paint: Paint, maxWidth: Float, maxLines: Int, minSize: Float = 20f): Pair<Paint, List<String>> {
        var p = paint
        while (true) {
            val lines = wrap(c, text, p, maxWidth)
            if (lines.size <= maxLines || p.font!!.size <= minSize) return p to lines.take(maxLines + 1)
            p = p.copy(font = p.font!!.copy(size = p.font.size * 0.92f))
        }
    }

    fun formatValue(v: Double, decimals: Int = 1): String {
        val a = kotlin.math.abs(v)
        val (d, s) = when { a >= 1e12 -> v / 1e12 to "T"; a >= 1e9 -> v / 1e9 to "B"; a >= 1e6 -> v / 1e6 to "M"; a >= 1e3 -> v / 1e3 to "K"; else -> v to "" }
        return if (s.isEmpty() && d == kotlin.math.floor(d)) "%.0f".format(d) else "%.${decimals}f%s".format(d, s)
    }
}
