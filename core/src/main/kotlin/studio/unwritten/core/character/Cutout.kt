package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** ARGB pixels of one image. */
class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    init { require(argb.size == width * height) }
}

/** Platform image decode/encode for character processing (Android Bitmap, JVM ImageIO). */
interface PixelIO {
    /** Decodes with orientation applied and the long side scaled down to at most [maxDim]; null if not an image. */
    fun read(file: java.io.File, maxDim: Int): Pixels?
    fun writePng(p: Pixels, file: java.io.File)
}

/**
 * How a character draft is prepared from the reference images. All processing is local and deterministic:
 * it never invents new features, so the character's identity (face, proportions, clothing, colours) is
 * exactly that of the uploaded references.
 */
@Serializable
enum class DraftStyle {
    /** The reference as uploaded (orientation-corrected), trimmed to the character with even padding. */
    ORIGINAL,
    /** Background removed (flood fill from the image border), for placing the character directly into scenes. */
    CUTOUT,
    /** Cut-out with an outline around the silhouette, a common style for 2D mascots. */
    STICKER,
}

@Serializable
data class DraftRecipe(
    val style: DraftStyle = DraftStyle.CUTOUT,
    /** Colour distance (0–255) below which border-connected pixels count as background. */
    val tolerance: Int = 36,
    val outlineColor: Int = 0xFFFFFFFF.toInt(),
    /** Outline width as a percentage of the character's long side. */
    val outlinePercent: Double = 1.2,
    /** User's note for this draft (shown in the comparison; not interpreted by a model). */
    val note: String = "",
)

object Cutout {
    fun process(src: Pixels, recipe: DraftRecipe): Pixels = when (recipe.style) {
        DraftStyle.ORIGINAL -> trim(src, opaqueTrim = false)
        DraftStyle.CUTOUT -> trim(removeBackground(src, recipe.tolerance), opaqueTrim = true)
        DraftStyle.STICKER -> {
            val cut = trim(removeBackground(src, recipe.tolerance), opaqueTrim = true)
            outline(cut, max(2, (max(cut.width, cut.height) * recipe.outlinePercent / 100.0).roundToInt()), recipe.outlineColor)
        }
    }

    private fun dist(a: Int, b: Int): Int =
        max(abs((a shr 16 and 255) - (b shr 16 and 255)), max(abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a and 255) - (b and 255))))

    /** Most common border colour (quantised), i.e. the backdrop of a typical character reference. */
    fun borderColor(p: Pixels): Int {
        val counts = HashMap<Int, Int>()
        fun add(c: Int) { if ((c ushr 24) > 200) { val q = c and 0x00F0F0F0; counts[q] = (counts[q] ?: 0) + 1 } }
        for (x in 0 until p.width) { add(p.argb[x]); add(p.argb[(p.height - 1) * p.width + x]) }
        for (y in 0 until p.height) { add(p.argb[y * p.width]); add(p.argb[y * p.width + p.width - 1]) }
        val q = counts.maxByOrNull { it.value }?.key ?: return 0
        // average the real colours of that bucket
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        fun acc(c: Int) { if ((c and 0x00F0F0F0) == q && (c ushr 24) > 200) { r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255; n++ } }
        for (x in 0 until p.width) { acc(p.argb[x]); acc(p.argb[(p.height - 1) * p.width + x]) }
        for (y in 0 until p.height) { acc(p.argb[y * p.width]); acc(p.argb[y * p.width + p.width - 1]) }
        return (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }

    /**
     * Makes the border-connected backdrop transparent. Only pixels reachable from the image edge through
     * backdrop-coloured pixels are removed, so colours inside the character are never touched even if they
     * match the backdrop. Edges get a one-pixel soft alpha ramp. Images that already have transparency are kept.
     */
    fun removeBackground(src: Pixels, tolerance: Int): Pixels {
        val w = src.width; val h = src.height; val a = src.argb
        val out = a.copyOf()
        if (a.any { (it ushr 24) < 250 }) return Pixels(w, h, out)
        val bg = borderColor(src)
        val removed = BooleanArray(w * h)
        val stack = IntArray(w * h); var sp = 0
        fun seed(i: Int) { if (!removed[i] && dist(a[i], bg) <= tolerance) { removed[i] = true; stack[sp++] = i } }
        for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
        for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
        while (sp > 0) {
            val i = stack[--sp]; val x = i % w; val y = i / w
            if (x > 0) seed(i - 1); if (x < w - 1) seed(i + 1); if (y > 0) seed(i - w); if (y < h - 1) seed(i + w)
        }
        for (i in out.indices) if (removed[i]) out[i] = 0
        // soft edge: kept pixels next to removed ones become partially transparent if close to the backdrop colour
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (removed[i]) continue
            val edge = (x > 0 && removed[i - 1]) || (x < w - 1 && removed[i + 1]) || (y > 0 && removed[i - w]) || (y < h - 1 && removed[i + w])
            if (!edge) continue
            val d = dist(a[i], bg)
            if (d < tolerance * 2) {
                val alpha = (255 * (d - tolerance).coerceAtLeast(0) / tolerance.toDouble()).roundToInt().coerceIn(96, 255)
                out[i] = (alpha shl 24) or (a[i] and 0x00FFFFFF)
            }
        }
        return Pixels(w, h, out)
    }

    /** Crops to the visible character with 4 % padding. For opaque images without a backdrop, trims the backdrop colour. */
    fun trim(src: Pixels, opaqueTrim: Boolean): Pixels {
        val w = src.width; val h = src.height
        val hasAlpha = src.argb.any { (it ushr 24) < 250 }
        val bg = if (hasAlpha) 0 else borderColor(src)
        fun visible(c: Int) = if (hasAlpha) (c ushr 24) > 16 else !opaqueTrim || dist(c, bg) > 24
        if (!hasAlpha && !opaqueTrim) return Pixels(w, h, src.argb.copyOf())
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) if (visible(src.argb[y * w + x])) { minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y) }
        if (maxX < 0) return Pixels(w, h, src.argb.copyOf())
        val pad = (max(maxX - minX, maxY - minY) * 0.04).roundToInt()
        val l = max(0, minX - pad); val t = max(0, minY - pad); val r = min(w - 1, maxX + pad); val b = min(h - 1, maxY + pad)
        val nw = r - l + 1; val nh = b - t + 1
        val out = IntArray(nw * nh)
        for (y in 0 until nh) System.arraycopy(src.argb, (t + y) * w + l, out, y * nw, nw)
        return Pixels(nw, nh, out)
    }

    /** Draws an outline of [width] px around the opaque silhouette (behind it), growing the canvas to fit. */
    fun outline(src: Pixels, width: Int, color: Int): Pixels {
        val pad = width + 2
        val w = src.width + 2 * pad; val h = src.height + 2 * pad
        val mask = BooleanArray(w * h)
        for (y in 0 until src.height) for (x in 0 until src.width) if ((src.argb[y * src.width + x] ushr 24) > 96) mask[(y + pad) * w + x + pad] = true
        // distance-limited dilation with a circular brush (two-pass: rows then columns via precomputed offsets)
        val offsets = ArrayList<Int>()
        for (dy in -width..width) for (dx in -width..width) if (dx * dx + dy * dy <= width * width) offsets += dy * w + dx
        val grown = BooleanArray(w * h)
        for (y in pad until h - pad) for (x in pad until w - pad) {
            val i = y * w + x
            if (!mask[i]) continue
            // only boundary pixels need stamping
            if (mask[i - 1] && mask[i + 1] && mask[i - w] && mask[i + w]) { grown[i] = true; continue }
            for (o in offsets) grown[i + o] = true
        }
        val out = IntArray(w * h)
        for (i in out.indices) if (grown[i]) out[i] = color
        for (y in 0 until src.height) for (x in 0 until src.width) {
            val c = src.argb[y * src.width + x]; val a = c ushr 24
            if (a == 0) continue
            val i = (y + pad) * w + x + pad
            out[i] = if (a >= 250 || out[i] == 0) c else blend(out[i], c)
        }
        return Pixels(w, h, out)
    }

    private fun blend(dst: Int, src: Int): Int {
        val a = (src ushr 24) / 255.0
        fun ch(s: Int) = ((src shr s and 255) * a + (dst shr s and 255) * (1 - a)).roundToInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
