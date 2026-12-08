package studio.unwritten.core.visual

/** Platform-neutral 2D drawing API. Implemented by android.graphics.Canvas (app) and java.awt.Graphics2D (harness). */
interface Canvas2D {
    val width: Int
    val height: Int
    fun save()
    fun restore()
    /** Begins an offscreen group composited with [alpha] at the matching [restore]. */
    fun saveLayer(alpha: Float)
    fun translate(dx: Float, dy: Float)
    fun scale(sx: Float, sy: Float)
    fun rotate(degrees: Float)
    fun clipRect(l: Float, t: Float, r: Float, b: Float)
    fun clear(color: Int)
    fun drawRect(l: Float, t: Float, r: Float, b: Float, paint: Paint)
    fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, radius: Float, paint: Paint)
    fun drawOval(l: Float, t: Float, r: Float, b: Float, paint: Paint)
    fun drawCircle(cx: Float, cy: Float, r: Float, paint: Paint) = drawOval(cx - r, cy - r, cx + r, cy + r, paint)
    fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, paint: Paint)
    fun drawPath(path: Path, paint: Paint)
    /** Draws text with its baseline at y; horizontal anchor per [Paint.align]. */
    fun drawText(text: String, x: Float, y: Float, paint: Paint)
    fun measureText(text: String, paint: Paint): Float
    fun drawImage(image: Image, l: Float, t: Float, r: Float, b: Float, alpha: Float = 1f)
    fun createImage(width: Int, height: Int, argb: IntArray): Image
    fun loadImage(path: String): Image?
    /**
     * Loads an image reduced (never enlarged) to fit within [maxWidth]×[maxHeight] with exact area averaging, for
     * images drawn much smaller than their size. Canvases without this ability return the full image.
     */
    fun loadImage(path: String, maxWidth: Int, maxHeight: Int): Image? = loadImage(path)
}

interface Image { val width: Int; val height: Int }

enum class PaintStyle { FILL, STROKE }
enum class Align { LEFT, CENTER, RIGHT }
enum class FontFamily { SERIF, SANS, MONO }

data class Font(val family: FontFamily, val size: Float, val bold: Boolean = false, val italic: Boolean = false)

sealed class Shader {
    data class Linear(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val colors: IntArray, val stops: FloatArray) : Shader()
    data class Radial(val cx: Float, val cy: Float, val radius: Float, val colors: IntArray, val stops: FloatArray) : Shader()
}

data class Paint(
    val color: Int = Colors.WHITE,
    val style: PaintStyle = PaintStyle.FILL,
    val strokeWidth: Float = 1f,
    val shader: Shader? = null,
    val font: Font? = null,
    val align: Align = Align.LEFT,
    val alpha: Float = 1f,
    val roundCap: Boolean = true,
) {
    fun withAlpha(a: Float) = copy(alpha = (alpha * a).coerceIn(0f, 1f))
}

/** Device-independent vector path. */
class Path {
    sealed class Op {
        data class Move(val x: Float, val y: Float) : Op()
        data class Line(val x: Float, val y: Float) : Op()
        data class Quad(val cx: Float, val cy: Float, val x: Float, val y: Float) : Op()
        data class Cubic(val c1x: Float, val c1y: Float, val c2x: Float, val c2y: Float, val x: Float, val y: Float) : Op()
        object Close : Op()
    }
    val ops = ArrayList<Op>()
    fun moveTo(x: Float, y: Float) = apply { ops += Op.Move(x, y) }
    fun lineTo(x: Float, y: Float) = apply { ops += Op.Line(x, y) }
    fun quadTo(cx: Float, cy: Float, x: Float, y: Float) = apply { ops += Op.Quad(cx, cy, x, y) }
    fun cubicTo(c1x: Float, c1y: Float, c2x: Float, c2y: Float, x: Float, y: Float) = apply { ops += Op.Cubic(c1x, c1y, c2x, c2y, x, y) }
    fun close() = apply { ops += Op.Close }

    companion object {
        fun polygon(pts: List<Pair<Float, Float>>): Path = Path().apply {
            pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }; close()
        }
    }
}

object Colors {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF000000.toInt()
    const val INK = 0xFF0A0A0C.toInt()
    const val CHARCOAL = 0xFF16161A.toInt()
    const val GRAPHITE = 0xFF26262C.toInt()
    const val GOLD = 0xFFD4AF37.toInt()
    const val GOLD_LIGHT = 0xFFF1D27A.toInt()
    const val GOLD_DEEP = 0xFF8C6E1E.toInt()
    const val IVORY = 0xFFEDE6D6.toInt()
    const val PAPER = 0xFFE9E2D0.toInt()
    const val MUTED = 0xFF8A8578.toInt()
    const val RED = 0xFFB3261E.toInt()
    const val TRANSPARENT = 0x00000000

    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    fun withAlpha(c: Int, a: Float) = (((c ushr 24) * a.coerceIn(0f, 1f)).toInt() shl 24) or (c and 0x00FFFFFF)
    fun lerp(a: Int, b: Int, t: Float): Int {
        fun ch(c: Int, s: Int) = (c ushr s) and 0xFF
        fun mix(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).toInt().coerceIn(0, 255)
        return (mix(24) shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
    fun luminance(c: Int): Double {
        fun lin(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin((c shr 16) and 0xFF) + 0.7152 * lin((c shr 8) and 0xFF) + 0.0722 * lin(c and 0xFF)
    }
    fun contrast(a: Int, b: Int): Double { val la = luminance(a); val lb = luminance(b); return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05) }
}
