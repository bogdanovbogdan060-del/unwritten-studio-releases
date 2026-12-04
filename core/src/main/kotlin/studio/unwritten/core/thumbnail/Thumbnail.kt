package studio.unwritten.core.thumbnail

import kotlinx.serialization.Serializable
import studio.unwritten.core.character.Presenter
import studio.unwritten.core.model.*
import studio.unwritten.core.visual.*
import java.io.File

/** Renders offscreen and reads pixels back (Bitmap on Android, BufferedImage in the harness). */
interface Rasterizer {
    fun render(width: Int, height: Int, draw: (Canvas2D) -> Unit): IntArray
    fun savePng(argb: IntArray, width: Int, height: Int, out: File)
}

@Serializable
data class ThumbnailVariant(
    val id: String, val concept: String, val path: String, val text: String,
    val textContrast: Double, val smallTextContrast: Double, val smallTextHeightPx: Double, val wordCount: Int, val score: Double, val notes: List<String>,
)

/**
 * Produces several thumbnail concepts, measures readability on the actual rendered pixels at full size
 * and at YouTube's small 168×94 size, and ranks them. Figures shown are only taken from sourced claims.
 */
class ThumbnailEngine(private val raster: Rasterizer, private val character: Presenter) {
    private val W = 1280; private val H = 720

    private data class Design(val id: String, val concept: String, val text: String, val textBox: FloatArray, val draw: (Canvas2D) -> Unit)

    /** Variants ranked by measured readability; a channel's preferred design (if it could be made) comes first. */
    fun produce(script: Script, dossier: ResearchDossier, thumbText: String, outDir: File, preferredDesign: String? = null): List<ThumbnailVariant> =
        produceAll(script, dossier, thumbText, outDir).let { all ->
            val pref = preferredDesign?.let { id -> all.firstOrNull { it.id == id } }
            if (pref != null) listOf(pref) + (all - pref) else all
        }

    private fun produceAll(script: Script, dossier: ResearchDossier, thumbText: String, outDir: File): List<ThumbnailVariant> {
        outDir.mkdirs()
        val words = thumbText.split(' ').filter { it.isNotBlank() }.take(4).joinToString(" ").uppercase().ifBlank { script.title.split(' ').take(3).joinToString(" ").uppercase() }
        val figure = dossier.claims.filter { it.displayable && it.status != ClaimStatus.ALLEGATION }.flatMap { c -> c.numbers.map { it to c } }
            .firstOrNull { (n, _) -> n.contains('$') || n.contains('€') || Regex("(?i)billion|million|milliarden|millones").containsMatchIn(n) }
        val doc = dossier.sources.firstOrNull { it.kind.tier <= 6 }
        val designs = buildList {
            add(Design("presenter", "Channel presenter + headline", words, floatArrayOf(70f, 180f, 1100f, 640f)) { c -> presenter(c, words) })
            if (figure != null) {
                val display = ScenePlanner.parseDisplayNumber(figure.first, script.language)
                if (display != null) {
                    val txt = display.prefix + (if (display.decimals > 0) "%.${display.decimals}f" else "%,.0f").format(display.value) + display.suffix
                    add(Design("figure", "Sourced headline figure (${figure.second.id})", txt, floatArrayOf(60f, 140f, 1220f, 560f)) { c -> figureDesign(c, txt, words) })
                }
            }
            if (doc != null) add(Design("document", "Primary document + stamp", words, floatArrayOf(40f, 440f, 1240f, 700f)) { c -> documentDesign(c, words, doc) })
            add(Design("contrast", "High-contrast type with crown", words, floatArrayOf(60f, 200f, 1220f, 620f)) { c -> contrastDesign(c, words) })
        }
        return designs.map { d ->
            val px = raster.render(W, H, d.draw)
            val path = File(outDir, "thumb_${d.id}.png")
            raster.savePng(px, W, H, path)
            evaluate(d, px, path)
        }.sortedByDescending { it.score }
    }

    private fun evaluate(d: Design, px: IntArray, path: File): ThumbnailVariant {
        val notes = ArrayList<String>()
        val full = regionContrast(px, W, H, d.textBox, 1.0)
        val small = downscale(px, W, H, 168, 94)
        val smallC = regionContrast(small, 168, 94, d.textBox, 168.0 / W)
        // text height estimate at small size from the design's headline font (≥120 px at 1280 wide)
        val smallTextPx = 150.0 * 94 / H
        val wc = d.text.split(' ').count { it.isNotBlank() }
        var score = 50.0
        score += (minOf(full, 12.0) / 12.0) * 20
        score += (minOf(smallC, 9.0) / 9.0) * 20
        if (wc <= 4) score += 10 else notes += "more than 4 words"
        if (smallC < 3.0) notes += "headline weak at 168×94"
        if (full < 4.5) notes += "headline contrast below 4.5:1"
        return ThumbnailVariant(d.id, d.concept, path.absolutePath, d.text, full, smallC, smallTextPx, wc, score, notes)
    }

    /** Contrast between the brightest and darkest 10% of pixels in the text region (WCAG formula). */
    private fun regionContrast(px: IntArray, w: Int, h: Int, box: FloatArray, scale: Double): Double {
        val l = (box[0] * scale).toInt().coerceIn(0, w - 1); val t = (box[1] * scale).toInt().coerceIn(0, h - 1)
        val r = (box[2] * scale).toInt().coerceIn(l + 1, w); val b = (box[3] * scale).toInt().coerceIn(t + 1, h)
        val lum = ArrayList<Double>()
        for (y in t until b step maxOf(1, (b - t) / 80)) for (x in l until r step maxOf(1, (r - l) / 120)) lum += Colors.luminance(px[y * w + x])
        if (lum.size < 4) return 1.0
        lum.sort()
        val lo = lum.subList(0, lum.size / 10).average(); val hi = lum.subList(lum.size * 9 / 10, lum.size).average()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun downscale(px: IntArray, w: Int, h: Int, nw: Int, nh: Int): IntArray = IntArray(nw * nh) { i ->
        val x = i % nw; val y = i / nw
        val x0 = x * w / nw; val y0 = y * h / nh; val x1 = maxOf(x0 + 1, (x + 1) * w / nw); val y1 = maxOf(y0 + 1, (y + 1) * h / nh)
        var r = 0; var g = 0; var b = 0; var n = 0
        for (yy in y0 until y1) for (xx in x0 until x1) { val c = px[yy * w + xx]; r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++ }
        (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
    }

    private fun base(c: Canvas2D) {
        c.scale(c.width / 1920f, c.height / 1080f)
        c.drawRect(0f, 0f, 1920f, 1080f, Paint(shader = Shader.Radial(1300f, 420f, 1500f, intArrayOf(0xFF2B2312.toInt(), 0xFF0B0A0C.toInt(), Colors.BLACK), floatArrayOf(0f, 0.5f, 1f))))
    }

    private fun headline(c: Canvas2D, text: String, x: Float, y: Float, maxW: Float, size: Float = 190f, maxLines: Int = 3) {
        val words = text.split(' ')
        val (p, lines) = TextLayout.fit(c, text, Paint(color = Colors.WHITE, font = Font(FontFamily.SANS, size, bold = true)), maxW, maxLines, 90f)
        val lh = p.font!!.size * 1.02f
        lines.forEachIndexed { i, l ->
            val isLast = i == lines.lastIndex
            val pp = if (isLast && words.size > 1) p.copy(color = Colors.GOLD_LIGHT) else p
            c.drawText(l, x + 6f, y + i * lh + 8f, pp.copy(color = Colors.BLACK, alpha = 0.8f))
            c.drawText(l, x, y + i * lh, pp)
        }
    }

    private fun presenter(c: Canvas2D, words: String) {
        base(c)
        character.draw(c, CharacterPose.POINTING, CharacterExpression.SKEPTICAL, CharacterFraming.CLOSE, 2.0, 1f, 1500f)
        c.drawRect(0f, 0f, 1100f, 1080f, Paint(shader = Shader.Linear(0f, 0f, 1100f, 0f, intArrayOf(Colors.withAlpha(Colors.BLACK, 0.85f), Colors.TRANSPARENT), floatArrayOf(0.6f, 1f))))
        headline(c, words, 90f, 420f, 1000f)
    }

    private fun figureDesign(c: Canvas2D, figure: String, words: String) {
        base(c)
        for (i in 0 until 12) c.drawRect(120f + i * 140f, 1080f - (80f + i * i * 6f), 200f + i * 140f, 1080f, Paint(color = Colors.GOLD_DEEP, alpha = 0.25f))
        val (p, _) = TextLayout.fit(c, figure, Paint(color = Colors.GOLD_LIGHT, font = Font(FontFamily.SERIF, 360f, bold = true), align = Align.CENTER), 1700f, 1, 140f)
        c.drawText(figure, 966f, 618f, p.copy(color = Colors.BLACK, alpha = 0.8f))
        c.drawText(figure, 960f, 610f, p)
        val (sp, sl) = TextLayout.fit(c, words, Paint(color = Colors.WHITE, font = Font(FontFamily.SANS, 110f, bold = true), align = Align.CENTER), 1700f, 1, 60f)
        c.drawText(sl.first(), 960f, 820f, sp)
    }

    private fun documentDesign(c: Canvas2D, words: String, doc: Source) {
        base(c)
        c.save(); c.translate(1000f, 380f); c.rotate(-5f)
        c.drawRect(-700f, -330f, 700f, 330f, Paint(color = Colors.PAPER))
        for (k in 0 until 9) c.drawRect(-600f, -250f + k * 56f, 600f - (k % 3) * 120f, -232f + k * 56f, Paint(color = 0xFF3A3328.toInt(), alpha = 0.55f))
        c.drawRect(-610f, -86f, 420f, -50f, Paint(color = Colors.GOLD_LIGHT, alpha = 0.8f))
        c.save(); c.translate(380f, 160f); c.rotate(-14f)
        val sp = Paint(color = Colors.RED, font = Font(FontFamily.SANS, 96f, bold = true), align = Align.CENTER)
        val label = when (doc.kind) { SourceKind.COURT -> "COURT RECORD"; SourceKind.SEC_FILING -> "SEC FILING"; else -> "ON RECORD" }
        val w = c.measureText(label, sp) + 60f
        c.drawRoundRect(-w / 2, -100f, w / 2, 30f, 14f, Paint(color = Colors.RED, style = PaintStyle.STROKE, strokeWidth = 12f))
        c.drawText(label, 0f, 0f, sp)
        c.restore(); c.restore()
        c.drawRect(0f, 640f, 1920f, 1080f, Paint(shader = Shader.Linear(0f, 640f, 0f, 1080f, intArrayOf(Colors.TRANSPARENT, Colors.BLACK), floatArrayOf(0f, 0.45f))))
        headline(c, words, 80f, 900f, 1760f, 170f, 1)
    }

    private fun contrastDesign(c: Canvas2D, words: String) {
        c.scale(c.width / 1920f, c.height / 1080f)
        c.drawRect(0f, 0f, 1920f, 1080f, Paint(color = Colors.BLACK))
        c.drawRect(1300f, 0f, 1920f, 1080f, Paint(shader = Shader.Linear(1300f, 0f, 1920f, 1080f, intArrayOf(Colors.GOLD_DEEP, Colors.GOLD_LIGHT), floatArrayOf(0f, 1f))))
        val crown = Path().moveTo(1450f, 700f).lineTo(1420f, 400f).lineTo(1530f, 560f).lineTo(1610f, 330f).lineTo(1690f, 560f).lineTo(1800f, 400f).lineTo(1770f, 700f).close()
        c.drawPath(crown, Paint(color = Colors.BLACK, alpha = 0.85f))
        headline(c, words, 90f, 420f, 1150f)
    }
}
