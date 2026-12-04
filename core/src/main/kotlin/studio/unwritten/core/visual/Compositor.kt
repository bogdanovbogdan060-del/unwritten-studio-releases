package studio.unwritten.core.visual

import studio.unwritten.core.edit.SubtitleCue
import studio.unwritten.core.model.*
import kotlin.math.PI
import kotlin.math.sin

/**
 * Renders the final picture for any timestamp: active scene(s) with camera motion, transitions,
 * film finishing (vignette, grain, gold watermark) and burned-in subtitles.
 * Stateless per frame so rendering can resume from any checkpoint.
 */
class Compositor(
    private val plan: ScenePlan,
    private val ctx: RenderContext,
    private val subtitles: List<SubtitleCue>,
    private val burnSubtitles: Boolean,
    private val branding: BrandingSettings = BrandingSettings(),
) {
    private var logo: Image? = null
    private var logoLoaded = false
    private val W = SceneRenderer.W
    private val H = SceneRenderer.H
    private var grain: List<Image>? = null
    private val starts = plan.scenes.map { it.startSec }.toDoubleArray()

    private fun sceneIndexAt(t: Double): Int {
        var lo = 0; var hi = starts.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (starts[mid] <= t) lo = mid else hi = mid - 1 }
        return lo
    }

    private fun transitionLen(type: TransitionType) = when (type) {
        TransitionType.CUT -> 0.0; TransitionType.CROSSFADE -> 0.6; TransitionType.DIP_TO_BLACK -> 0.9
        TransitionType.GOLD_WIPE -> 0.7; TransitionType.PUSH_LEFT -> 0.55; TransitionType.ZOOM_THROUGH -> 0.6
    }

    fun drawFrame(c: Canvas2D, t: Double) {
        if (grain == null) grain = makeGrain(c)
        c.save()
        c.scale(c.width / W, c.height / H)
        c.clear(Colors.BLACK)
        val i = sceneIndexAt(t)
        val cur = plan.scenes[i]
        val tl = transitionLen(cur.transitionIn)
        val local = t - cur.startSec
        if (i > 0 && local < tl && tl > 0) {
            val prev = plan.scenes[i - 1]
            val p = Ease.inOutCubic(local / tl).toFloat()
            drawTransition(c, cur.transitionIn, p, { drawScene(c, prev, t) }, { drawScene(c, cur, t) })
        } else drawScene(c, cur, t)
        finishing(c, t)
        if (burnSubtitles) drawSubtitle(c, t)
        c.restore()
    }

    private fun drawScene(c: Canvas2D, s: Scene, absT: Double) {
        val t = absT - s.startSec
        val d = s.durationSec.coerceAtLeast(0.01)
        val k = Ease.inOutSine(t / d).toFloat()
        c.save()
        when (s.camera) {
            CameraMove.STATIC -> {}
            CameraMove.PUSH_IN -> zoomAround(c, 1f + 0.06f * k)
            CameraMove.PULL_OUT -> zoomAround(c, 1.06f - 0.06f * k)
            CameraMove.PAN_LEFT -> { zoomAround(c, 1.06f); c.translate(40f - 80f * k, 0f) }
            CameraMove.PAN_RIGHT -> { zoomAround(c, 1.06f); c.translate(-40f + 80f * k, 0f) }
            CameraMove.DRIFT_UP -> { zoomAround(c, 1.05f); c.translate(0f, 22f - 44f * k) }
            CameraMove.DRIFT_DOWN -> { zoomAround(c, 1.05f); c.translate(0f, -22f + 44f * k) }
        }
        SceneRenderer.draw(c, s, t, absT, ctx)
        c.restore()
    }

    private fun zoomAround(c: Canvas2D, z: Float) { c.translate(W / 2, H / 2); c.scale(z, z); c.translate(-W / 2, -H / 2) }

    private fun drawTransition(c: Canvas2D, type: TransitionType, p: Float, a: () -> Unit, b: () -> Unit) {
        when (type) {
            TransitionType.CUT -> b()
            TransitionType.CROSSFADE -> { a(); c.saveLayer(p); b(); c.restore() }
            TransitionType.DIP_TO_BLACK -> {
                if (p < 0.5f) { a(); c.drawRect(0f, 0f, W, H, Paint(color = Colors.BLACK, alpha = p * 2)) }
                else { b(); c.drawRect(0f, 0f, W, H, Paint(color = Colors.BLACK, alpha = (1 - p) * 2)) }
            }
            TransitionType.GOLD_WIPE -> {
                val x = W * p
                c.save(); c.clipRect(x, 0f, W, H); a(); c.restore()
                c.save(); c.clipRect(0f, 0f, x, H); b(); c.restore()
                c.drawRect(x - 3f, 0f, x + 3f, H, Paint(color = Colors.GOLD_LIGHT))
                c.drawRect(x - 60f, 0f, x, H, Paint(shader = Shader.Linear(x - 60f, 0f, x, 0f, intArrayOf(Colors.TRANSPARENT, Colors.withAlpha(Colors.GOLD, 0.35f)), floatArrayOf(0f, 1f))))
            }
            TransitionType.PUSH_LEFT -> {
                c.save(); c.translate(-W * p, 0f); a(); c.restore()
                c.save(); c.translate(W * (1 - p), 0f); b(); c.restore()
            }
            TransitionType.ZOOM_THROUGH -> {
                if (p < 0.5f) { c.save(); zoomAround(c, 1f + p * 1.2f); a(); c.restore(); c.drawRect(0f, 0f, W, H, Paint(color = Colors.WHITE, alpha = p * 0.5f)) }
                else { c.save(); zoomAround(c, 1.25f - (p - 0.5f) * 0.5f); b(); c.restore(); c.drawRect(0f, 0f, W, H, Paint(color = Colors.WHITE, alpha = (1 - p) * 0.5f)) }
            }
        }
    }

    private fun makeGrain(c: Canvas2D): List<Image> = (0 until 4).map { k ->
        val w = 480; val h = 270
        val px = IntArray(w * h) { i -> val v = (Noise.hash(i, k, 99) * 255).toInt(); (0x16 shl 24) or (v shl 16) or (v shl 8) or v }
        c.createImage(w, h, px)
    }

    private fun finishing(c: Canvas2D, t: Double) {
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Radial(W / 2, H / 2, W * 0.72f, intArrayOf(Colors.TRANSPARENT, Colors.TRANSPARENT, Colors.withAlpha(Colors.BLACK, 0.55f)), floatArrayOf(0f, 0.62f, 1f))))
        grain?.let { g -> c.drawImage(g[((t * 24).toInt()) % g.size], 0f, 0f, W, H, 0.55f) }
        // subtle flicker-free gold watermark
        // Channel branding: spaced watermark text and, when provided, the channel logo beside it.
        // Channel branding: spaced watermark text in the channel accent colour, and the logo beside it.
        val accent = branding.accentColor or (0xFF shl 24)
        val left = branding.logoPosition == studio.unwritten.core.channels.LogoPosition.TOP_LEFT
        val bottom = branding.logoPosition == studio.unwritten.core.channels.LogoPosition.BOTTOM_RIGHT
        val wm = Paint(color = accent, font = Font(FontFamily.SANS, 22f, bold = true), align = if (left) Align.LEFT else Align.RIGHT, alpha = 0.32f)
        val text = branding.watermark.uppercase().take(32).toCharArray().joinToString(" ")
        val tw = c.measureText(text, wm)
        // bottom placement stays above the subtitle area
        val baseY = if (bottom) H - 200f else 64f
        if (text.isNotBlank()) {
            val x = if (left) 60f else W - 60f
            c.drawText(text, x, baseY, wm)
            val (l, r) = if (left) 60f to 60f + tw else W - 60f - tw to W - 60f
            c.drawRect(l, baseY + 10f, r, baseY + 12f, Paint(color = accent, alpha = 0.25f + 0.05f * sin(t * PI / 4).toFloat()))
        }
        if (!logoLoaded) { logoLoaded = true; logo = branding.logoPath?.let { runCatching { c.loadImage(it) }.getOrNull() } }
        logo?.let { img ->
            val h = 56f; val w = h * img.width / img.height
            val top = baseY - 32f
            if (left) {
                val l = if (text.isNotBlank()) 60f + tw + 18f else 60f
                c.drawImage(img, l, top, l + w, top + h, 0.55f)
            } else {
                val right = if (text.isNotBlank()) W - 60f - tw - 18f else W - 60f
                c.drawImage(img, right - w, top, right, top + h, 0.55f)
            }
        }
    }

    private val subStarts by lazy { subtitles.map { it.startSec }.toDoubleArray() }

    private fun drawSubtitle(c: Canvas2D, t: Double) {
        if (subtitles.isEmpty()) return
        var lo = 0; var hi = subStarts.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (subStarts[mid] <= t) lo = mid else hi = mid - 1 }
        val cue = subtitles[lo]
        if (t < cue.startSec || t > cue.endSec) return
        val size = branding.subtitleSize.px
        val p = Paint(color = Colors.WHITE, font = Font(FontFamily.SANS, size, bold = true), align = Align.CENTER)
        val lines = cue.lines
        val lh = size * 1.26f
        val maxW = lines.maxOf { c.measureText(it, p) }
        val top = H - 44f - lines.size * lh
        c.drawRoundRect(W / 2 - maxW / 2 - 26f, top - 8f, W / 2 + maxW / 2 + 26f, top + lines.size * lh + 14f, 10f, Paint(color = Colors.BLACK, alpha = 0.62f))
        lines.forEachIndexed { k, l -> c.drawText(l, W / 2, top + (k + 1) * lh - 10f, p) }
    }
}
