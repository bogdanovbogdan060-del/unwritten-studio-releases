package studio.unwritten.core.character

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Exact, high-quality image downscaling for character images.
 *
 * Every source pixel contributes to the output in proportion to the area it covers (a box filter with fractional
 * coverage), averaged in linear light with premultiplied alpha. The result has:
 * - no aliasing or dropped detail, whatever the scale factor (unlike bilinear or nearest-neighbour sampling);
 * - no dark or light fringes at transparent edges;
 * - exact colours in flat regions: an area of one colour stays exactly that colour, byte for byte.
 *
 * Images are never enlarged: if the source already fits, an unchanged copy is returned. Memory use is a few rows
 * of floats beyond the input and output, so large originals can be reduced on a phone.
 */
object Resample {
    private val toLinear = FloatArray(256) { i -> val c = i / 255.0; (if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)).toFloat() }

    /** Nearest 8-bit sRGB code for a linear value: exact inverse of [toLinear] for every code. */
    internal fun toSrgb(lin: Float): Int {
        if (lin <= 0f) return 0
        if (lin >= 1f) return 255
        var lo = 0; var hi = 255
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (toLinear[mid] <= lin) lo = mid else hi = mid }
        return if (lin - toLinear[lo] <= toLinear[hi] - lin) lo else hi
    }

    /** Output size with the long side at most [maxDim], keeping the aspect ratio. */
    fun fit(width: Int, height: Int, maxDim: Int): Pair<Int, Int> {
        val long = max(width, height)
        if (long <= maxDim) return width to height
        val s = maxDim.toDouble() / long
        return max(1, (width * s).roundToInt()) to max(1, (height * s).roundToInt())
    }

    /** Reduces [src] so its long side is at most [maxDim]. */
    fun downscale(src: Pixels, maxDim: Int): Pixels {
        val (w, h) = fit(src.width, src.height, maxDim)
        return resize(src, w, h)
    }

    /** Area-averaged resize to exactly [outW]×[outH]; both must be no larger than the source. */
    fun resize(src: Pixels, outW: Int, outH: Int): Pixels {
        require(outW in 1..src.width && outH in 1..src.height) { "downscale only" }
        if (outW == src.width && outH == src.height) return Pixels(outW, outH, src.argb.copyOf())
        val sw = src.width; val sh = src.height
        val sx = sw.toDouble() / outW; val sy = sh.toDouble() / outH
        // Horizontal spans: for each output column, the first source column and the weights of each covered column.
        val colStart = IntArray(outW); val colWeights = arrayOfNulls<FloatArray>(outW)
        for (ox in 0 until outW) {
            val a = ox * sx; val b = (ox + 1) * sx
            val first = floor(a).toInt(); val last = min(sw - 1, (kotlin.math.ceil(b) - 1).toInt())
            colStart[ox] = first
            colWeights[ox] = FloatArray(last - first + 1) { k -> val x = first + k; ((min(b, x + 1.0) - max(a, x.toDouble())) / sx).toFloat() }
        }
        val row = FloatArray(outW * 4) // one source row, resampled horizontally (premultiplied linear RGBA)
        val acc = FloatArray(outW * 4)
        val out = IntArray(outW * outH)
        var cachedY = -1
        fun loadRow(y: Int) {
            if (y == cachedY) return
            cachedY = y
            val base = y * sw
            for (ox in 0 until outW) {
                var r = 0f; var g = 0f; var bl = 0f; var al = 0f
                val ws = colWeights[ox]!!; val x0 = colStart[ox]
                for (k in ws.indices) {
                    val c = src.argb[base + x0 + k]
                    val a = (c ushr 24) / 255f * ws[k]
                    if (a == 0f) continue
                    r += toLinear[c shr 16 and 255] * a; g += toLinear[c shr 8 and 255] * a; bl += toLinear[c and 255] * a; al += a
                }
                val o = ox * 4; row[o] = r; row[o + 1] = g; row[o + 2] = bl; row[o + 3] = al
            }
        }
        for (oy in 0 until outH) {
            java.util.Arrays.fill(acc, 0f)
            val a = oy * sy; val b = (oy + 1) * sy
            val first = floor(a).toInt(); val last = min(sh - 1, (kotlin.math.ceil(b) - 1).toInt())
            for (y in first..last) {
                val wy = ((min(b, y + 1.0) - max(a, y.toDouble())) / sy).toFloat()
                if (wy <= 0f) continue
                loadRow(y)
                for (i in acc.indices) acc[i] += row[i] * wy
            }
            for (ox in 0 until outW) {
                val o = ox * 4; val al = acc[o + 3]
                out[oy * outW + ox] = if (al <= 0.5f / 255f) 0 else {
                    val alpha = (al * 255f).roundToInt().coerceIn(0, 255)
                    (alpha shl 24) or (toSrgb(acc[o] / al) shl 16) or (toSrgb(acc[o + 1] / al) shl 8) or toSrgb(acc[o + 2] / al)
                }
            }
        }
        return Pixels(outW, outH, out)
    }
}
