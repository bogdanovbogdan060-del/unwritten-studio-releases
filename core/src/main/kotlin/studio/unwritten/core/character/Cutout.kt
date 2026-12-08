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
    /**
     * Also remove backdrop-coloured areas the character encloses (for example between an arm and the body).
     * Off by default: such areas can be part of the character (eyes, teeth, a white shirt on a white backdrop).
     */
    val removeEnclosed: Boolean = false,
    /**
     * Processing engine. 1: the original cut-out (one-pixel ramp), kept so older drafts stay reproducible.
     * 2: refined edges (estimated coverage with the backdrop colour removed from edge pixels). New drafts use
     * [CURRENT_ENGINE]; records written before engine 2 load as 1.
     */
    val engine: Int = 1,
    /**
     * Also use snapshots of the 3D model. Off by default when the character has other references: snapshots are
     * derived from the model, and drafts should come from the original drawings. A character whose only
     * references are snapshots always uses them.
     */
    val includeModelSnapshots: Boolean = false,
) {
    companion object { const val CURRENT_ENGINE = 2 }
}

/** What background removal did to one image, with warnings worth showing before approval. */
@Serializable
data class CutoutReport(
    /** The backdrop colour that was removed (opaque ARGB), 0 if none. */
    val backdrop: Int = 0,
    val removedPercent: Double = 0.0,
    /** Backdrop-coloured area enclosed by the character (removed only with [DraftRecipe.removeEnclosed]). */
    val enclosedPercent: Double = 0.0,
    /** Edge pixels given partial transparency. */
    val softEdgePixels: Int = 0,
    val warnings: List<CutoutWarning> = emptyList(),
)

@Serializable
enum class CutoutWarning {
    /** The image already had transparency; it was kept as it is. */
    ALREADY_TRANSPARENT,
    /** Almost nothing matched the border colour: the image probably has no plain backdrop. */
    NO_BACKDROP_FOUND,
    /** A very dark backdrop: dark outlines or hair may be removed along with it. */
    DARK_BACKDROP,
    /** Much of the outline is close to the backdrop colour, so the edge may be uneven. */
    LOW_CONTRAST_EDGES,
    /** Backdrop-coloured areas enclosed by the character were kept (they may need removing). */
    ENCLOSED_BACKDROP_KEPT,
    /** Enclosed backdrop-coloured areas were removed: check that no part of the character was removed. */
    ENCLOSED_BACKDROP_REMOVED,
    /** The character touches the image edge, so it is probably cropped. */
    TOUCHES_EDGE,
}

/** Processed pixels and what was done. */
class CutoutResult(val pixels: Pixels, val report: CutoutReport?)

object Cutout {
    /** Processes with the recipe's engine and reports what background removal did (null for [DraftStyle.ORIGINAL]). */
    fun processWithReport(src: Pixels, recipe: DraftRecipe): CutoutResult {
        if (recipe.engine < 2 || recipe.style == DraftStyle.ORIGINAL) return CutoutResult(process(src, recipe), null)
        val cut = refined(src, recipe.tolerance, recipe.removeEnclosed)
        val trimmed = trim(cut.pixels, opaqueTrim = true)
        val p = if (recipe.style == DraftStyle.STICKER)
            outline(trimmed, max(2, (max(trimmed.width, trimmed.height) * recipe.outlinePercent / 100.0).roundToInt()), recipe.outlineColor)
        else trimmed
        return CutoutResult(p, cut.report)
    }

    /** Engine-1 processing (kept unchanged so earlier drafts stay reproducible). */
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

    private fun luminance(c: Int) = 0.2126 * (c shr 16 and 255) + 0.7152 * (c shr 8 and 255) + 0.0722 * (c and 255)

    /**
     * Engine-2 background removal.
     *
     * Like [removeBackground], only the backdrop reachable from the image border is removed (plus, if asked,
     * enclosed backdrop-coloured areas of a meaningful size), and pixels inside the character are never changed.
     * The difference is the edge: in a band of up to two pixels along the cut, each pixel's coverage is estimated
     * from where its colour lies between the backdrop and the nearest solid character colour, and the backdrop's
     * contribution is removed from its colour (no halo of the old background when placed on a new one). Pixels
     * that are at least as far from the backdrop as the character colour beside them stay exactly as they were.
     */
    fun refined(src: Pixels, tolerance: Int, removeEnclosed: Boolean): CutoutResult {
        val w = src.width; val h = src.height; val a = src.argb; val n = w * h
        if (a.any { (it ushr 24) < 250 }) return CutoutResult(Pixels(w, h, a.copyOf()), CutoutReport(warnings = listOf(CutoutWarning.ALREADY_TRANSPARENT)))
        val bg = borderColor(src)
        // state: 0 kept, 1 removed, 2 enclosed backdrop-coloured (visited, kept)
        val state = ByteArray(n)
        val stack = IntArray(n); var sp = 0
        fun near(i: Int) = dist(a[i], bg) <= tolerance
        fun seed(i: Int) { if (state[i] == 0.toByte() && near(i)) { state[i] = 1; stack[sp++] = i } }
        for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
        for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
        while (sp > 0) {
            val i = stack[--sp]; val x = i % w
            if (x > 0) seed(i - 1); if (x < w - 1) seed(i + 1); if (i >= w) seed(i - w); if (i < n - w) seed(i + w)
        }
        // Enclosed backdrop-coloured components (not reachable from the border).
        val minArea = max(16, n / 2000)
        var enclosed = 0
        fun flood(s: Int, from: Byte, to: Byte): Int {
            var cn = 0; sp = 0; state[s] = to; stack[sp++] = s
            while (sp > 0) {
                val i = stack[--sp]; cn++; val x = i % w
                fun push(j: Int) { if (state[j] == from && near(j)) { state[j] = to; stack[sp++] = j } }
                if (x > 0) push(i - 1); if (x < w - 1) push(i + 1); if (i >= w) push(i - w); if (i < n - w) push(i + w)
            }
            return cn
        }
        for (s in 0 until n) {
            if (state[s] != 0.toByte() || !near(s)) continue
            val cn = flood(s, 0, 2)
            if (cn >= minArea) { enclosed += cn; if (removeEnclosed) flood(s, 2, 1) }
        }
        val removed = BooleanArray(n) { state[it] == 1.toByte() }
        // Edge band: kept pixels within two pixels of the cut, stamped from the removed pixels along it.
        val band = BooleanArray(n)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (!removed[i]) continue
            val cut = (x > 0 && !removed[i - 1]) || (x < w - 1 && !removed[i + 1]) || (y > 0 && !removed[i - w]) || (y < h - 1 && !removed[i + w])
            if (!cut) continue
            for (dy in -2..2) for (dx in -2..2) {
                val xx = x + dx; val yy = y + dy
                if (xx in 0 until w && yy in 0 until h && !removed[yy * w + xx]) band[yy * w + xx] = true
            }
        }
        val out = a.copyOf()
        for (i in 0 until n) if (removed[i]) out[i] = 0
        val br = bg shr 16 and 255; val bgG = bg shr 8 and 255; val bb = bg and 255
        var soft = 0; var lowContrast = 0; var bandCount = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (!band[i]) continue
            bandCount++
            // nearest solid character colour (kept, outside the band) within 4 px
            var f = -1; var best = Int.MAX_VALUE
            for (dy in -4..4) for (dx in -4..4) {
                val xx = x + dx; val yy = y + dy
                if (xx !in 0 until w || yy !in 0 until h) continue
                val j = yy * w + xx
                if (removed[j] || band[j]) continue
                val d2 = dx * dx + dy * dy
                if (d2 < best) { best = d2; f = j }
            }
            val c = a[i]
            val cr = (c shr 16 and 255) - br; val cg = (c shr 8 and 255) - bgG; val cb = (c and 255) - bb
            val fc = if (f >= 0) a[f] else c
            val fr = (fc shr 16 and 255) - br; val fg = (fc shr 8 and 255) - bgG; val fb = (fc and 255) - bb
            val ff = fr * fr + fg * fg + fb * fb
            val minContrast = max(tolerance * 3 / 2, 40)
            val alpha: Double = if (ff < minContrast * minContrast) {
                // too little contrast to estimate coverage: the engine-1 ramp, applied only right at the cut
                lowContrast++
                val adjacent = (x > 0 && removed[i - 1]) || (x < w - 1 && removed[i + 1]) || (y > 0 && removed[i - w]) || (y < h - 1 && removed[i + w])
                val d = dist(c, bg)
                if (!adjacent || d >= tolerance * 2) 1.0 else ((d - tolerance).coerceAtLeast(0) / tolerance.toDouble()).coerceIn(96 / 255.0, 1.0)
            } else ((cr * fr + cg * fg + cb * fb).toDouble() / ff).coerceIn(0.0, 1.0)
            if (alpha >= 0.985) continue // solid: unchanged, byte for byte
            soft++
            if (alpha < 0.03) { out[i] = 0; continue }
            fun un(ch: Int, b: Int) = ((ch - (1 - alpha) * b) / alpha).roundToInt().coerceIn(0, 255)
            out[i] = ((alpha * 255).roundToInt() shl 24) or (un(c shr 16 and 255, br) shl 16) or (un(c shr 8 and 255, bgG) shl 8) or un(c and 255, bb)
        }
        var removedCount = 0; for (r in removed) if (r) removedCount++
        var edgeKept = 0
        for (x in 0 until w) { if (!removed[x]) edgeKept++; if (!removed[(h - 1) * w + x]) edgeKept++ }
        for (y in 1 until h - 1) { if (!removed[y * w]) edgeKept++; if (!removed[y * w + w - 1]) edgeKept++ }
        val warnings = buildList {
            if (removedCount < n * 0.02) add(CutoutWarning.NO_BACKDROP_FOUND)
            if (luminance(bg) < 50) add(CutoutWarning.DARK_BACKDROP)
            if (bandCount > 0 && lowContrast > bandCount * 0.2) add(CutoutWarning.LOW_CONTRAST_EDGES)
            if (enclosed >= n * 0.002) add(if (removeEnclosed) CutoutWarning.ENCLOSED_BACKDROP_REMOVED else CutoutWarning.ENCLOSED_BACKDROP_KEPT)
            if (removedCount >= n * 0.02 && edgeKept > 2 * (w + h) * 0.01) add(CutoutWarning.TOUCHES_EDGE)
        }
        val pct = { k: Int -> (k * 1000.0 / n).roundToInt() / 10.0 }
        return CutoutResult(Pixels(w, h, out), CutoutReport(bg, pct(removedCount), pct(enclosed), soft, warnings))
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
