package studio.unwritten.core.character

import studio.unwritten.core.channels.CharacterMode
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.model.*
import studio.unwritten.core.visual.*
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Presenter built from the channel's own reference image. The image is never redrawn, restyled or
 * distorted: it is scaled uniformly, optionally cropped to the shot framing, and brought to life only
 * through motion (entrance, breathing, sway, narration-driven glow). This keeps the character identical
 * in every video. Poses and expressions cannot be synthesised from a still image; they map to motion.
 */
class ReferenceImagePresenter(private val images: List<PresenterImage>) : Presenter {
    init { require(images.isNotEmpty()) { "at least one reference image" } }
    private val cache = HashMap<String, Image?>()
    private val sizes = HashMap<String, Pair<Int, Int>?>()

    fun pick(framing: CharacterFraming): PresenterImage {
        val wanted = when (framing) { CharacterFraming.CLOSE -> ReferenceView.PORTRAIT; CharacterFraming.FULL_BODY -> ReferenceView.FULL_BODY; else -> null }
        return images.firstOrNull { it.view == wanted } ?: images.firstOrNull { it.view == ReferenceView.PRIMARY } ?: images.first()
    }

    override fun draw(c: Canvas2D, pose: CharacterPose, expr: CharacterExpression, frame: CharacterFraming, t: Double, voice: Float, anchorX: Float, seed: Int) {
        val W = 1920f; val H = 1080f
        val ref = pick(frame)
        val full = sizes.getOrPut(ref.path) { runCatching { c.loadImage(ref.path) }.getOrNull()?.let { it.width to it.height } } ?: return
        val img = object : Image { override val width = full.first; override val height = full.second }
        // Visible vertical region of the image (fractions from the top). Portrait views and landscape images are shown whole.
        val (top, bottom) = when {
            ref.view == ReferenceView.PORTRAIT || img.width >= img.height -> 0f to 1f
            frame == CharacterFraming.MEDIUM -> 0f to 0.62f
            frame == CharacterFraming.CLOSE -> 0f to 0.40f
            else -> 0f to 1f
        }
        val boxBottom = if (frame == CharacterFraming.FULL_BODY || (top == 0f && bottom == 1f)) H * 0.95f else H
        val boxHeight = if (frame == CharacterFraming.FULL_BODY || (top == 0f && bottom == 1f)) H * 0.84f else H * 0.94f
        var scale = boxHeight / ((bottom - top) * img.height)
        scale = min(scale, W * 0.52f / img.width) // never wider than half the frame
        val dw = img.width * scale; val dh = img.height * scale
        val regionH = (bottom - top) * dh
        val boxTop = boxBottom - regionH
        val destTop = boxTop - top * dh

        val enter = Ease.outCubic(t / 0.7).toFloat()
        val lean = when (pose) { CharacterPose.POINTING -> -1.5f; CharacterPose.PRESENTING -> 1.0f; else -> 0f }
        val breathe = 1f + 0.008f * sin(2 * PI * t / 4.2).toFloat() + 0.006f * voice
        val sway = 0.5f * sin(2 * PI * t / 7.0).toFloat()

        c.save()
        c.translate(anchorX, boxBottom + (1 - enter) * 40f)
        c.rotate((lean + sway) * enter)
        c.scale(breathe, breathe)
        c.translate(-anchorX, -boxBottom)
        c.saveLayer(enter)
        // narration-driven glow behind the character
        val gy = boxTop + regionH * 0.3f
        c.drawCircle(anchorX, gy, dw * 0.75f, Paint(shader = Shader.Radial(anchorX, gy, dw * 0.75f,
            intArrayOf(Colors.withAlpha(Colors.GOLD, 0.18f + 0.22f * voice), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
        val l = anchorX - dw / 2
        // Drawn from a copy reduced by area averaging to about the size on screen (in steps, so a shot reuses one
        // copy): sharp and free of aliasing, where bilinear sampling of a much larger image drops detail.
        val step = 96
        val needH = (((dh * 1.03f).toInt() / step) + 1) * step
        val drawn = cache.getOrPut("${ref.path}@$needH") {
            runCatching { if (needH * 10 < img.height * 9) c.loadImage(ref.path, Int.MAX_VALUE, needH) else c.loadImage(ref.path) }.getOrNull()
        } ?: return
        if (ref.hasAlpha) {
            if (frame == CharacterFraming.FULL_BODY) c.drawOval(anchorX - dw * 0.45f, boxBottom - 18f, anchorX + dw * 0.45f, boxBottom + 18f,
                Paint(shader = Shader.Radial(anchorX, boxBottom, dw * 0.45f, intArrayOf(Colors.withAlpha(Colors.BLACK, 0.7f), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
            c.save(); c.clipRect(l - 2f, boxTop, l + dw + 2f, boxBottom); c.drawImage(drawn, l, destTop, l + dw, destTop + dh); c.restore()
        } else {
            // Opaque photo or render: shown in a framed panel so its background reads as intentional.
            c.drawRoundRect(l + 14f, boxTop + 18f, l + dw + 14f, boxBottom + 18f, 18f, Paint(color = Colors.BLACK, alpha = 0.55f))
            c.save(); c.clipRect(l, boxTop, l + dw, boxBottom); c.drawImage(drawn, l, destTop, l + dw, destTop + dh); c.restore()
            c.drawRoundRect(l, boxTop, l + dw, boxBottom, 18f, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 4f, alpha = 0.6f + 0.4f * voice))
        }
        c.restore()
        c.restore()
    }
}

object Presenters {
    /** The presenter a production uses; legacy projects (no channel) keep the globally approved built-in character. */
    fun of(settings: ProductionSettings, legacyBuiltin: CharacterSpec = CharacterSpec()): Presenter = when (settings.presenter.mode) {
        CharacterMode.REFERENCE_IMAGE -> settings.presenter.rig
            ?.takeIf { r -> settings.presenter.rigDir?.let { d -> r.parts.all { java.io.File(d, it.file).isFile } } == true }
            ?.let { RigPresenter(it, settings.presenter.rigDir!!) }
            ?: ReferenceImagePresenter(settings.presenter.images)
        else -> CharacterRenderer(settings.presenter.builtin ?: legacyBuiltin)
    }
}
