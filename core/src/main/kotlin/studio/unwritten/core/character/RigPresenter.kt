package studio.unwritten.core.character

import studio.unwritten.core.model.*
import studio.unwritten.core.visual.*
import java.io.File
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Presenter drawn from the character's cut-out rig: the user's own part images, unchanged, turned about their joints.
 * Poses ease in at the start of a shot, the mouth follows the narration (when the rig has an open-mouth variant),
 * the eyes blink (when it has a closed-eyes variant) and the expression picks the variants. Framing matches
 * [ReferenceImagePresenter], so switching between the two keeps the character in the same place.
 */
class RigPresenter(private val rig: CharacterRig, private val dir: String) : Presenter {
    private val cache = HashMap<String, Image?>()
    private val chains = rig.parts.associate { it.id to Rigging.chain(rig, it) }

    /** Bounds of the rest pose (canvas pixels): left, top, right, bottom. */
    private val bounds: FloatArray = run {
        val shown = rig.parts.filter { Rigging.visible(it, Rigging.rest(rig).variants) }.ifEmpty { rig.parts }
        floatArrayOf(shown.minOf { it.x }.toFloat(), shown.minOf { it.y }.toFloat(), shown.maxOf { it.x + it.width }.toFloat(), shown.maxOf { it.y + it.height }.toFloat())
    }

    /** Angles and variants at time [t] of a shot (also used by tests). */
    fun state(pose: CharacterPose, expr: CharacterExpression, t: Double, voice: Float): RigState {
        val ease = Ease.outCubic(t / 0.6).toFloat()
        val target = Rigging.poseAngles(rig, pose)
        val angles = HashMap<String, Float>()
        for ((id, a) in target) angles[id] = a * ease
        // a slow idle movement of the head, within its limits
        rig.parts.firstOrNull { it.name.lowercase().replace(Regex("[^a-z]"), "") == "head" }?.let { h ->
            angles[h.id] = ((angles[h.id] ?: 0f) + 1.5f * sin(2 * PI * t / 5.3).toFloat()).coerceIn(h.minAngle, h.maxAngle)
        }
        return RigState(angles, Rigging.live(rig, Rigging.expressionVariants(rig, expr), t, voice))
    }

    override fun draw(c: Canvas2D, pose: CharacterPose, expr: CharacterExpression, frame: CharacterFraming, t: Double, voice: Float, anchorX: Float, seed: Int) {
        val W = 1920f; val H = 1080f
        val bw = bounds[2] - bounds[0]; val bh = bounds[3] - bounds[1]
        if (bw <= 0f || bh <= 0f) return
        val (top, bottom) = when (frame) { CharacterFraming.MEDIUM -> 0f to 0.62f; CharacterFraming.CLOSE -> 0f to 0.40f; else -> 0f to 1f }
        val whole = top == 0f && bottom == 1f
        val boxBottom = if (whole) H * 0.95f else H
        val boxHeight = if (whole) H * 0.84f else H * 0.94f
        val scale = min(boxHeight / ((bottom - top) * bh), W * 0.52f / bw)
        val regionH = (bottom - top) * bh * scale
        val boxTop = boxBottom - regionH
        val st = state(pose, expr, t, voice)
        val enter = Ease.outCubic(t / 0.7).toFloat()
        val breathe = 1f + 0.008f * sin(2 * PI * t / 4.2).toFloat()

        c.save()
        c.translate(anchorX, boxBottom + (1 - enter) * 40f)
        c.scale(breathe, breathe)
        c.translate(-anchorX, -boxBottom)
        c.saveLayer(enter)
        val dw = bw * scale
        val gy = boxTop + regionH * 0.3f
        c.drawCircle(anchorX, gy, dw * 0.75f, Paint(shader = Shader.Radial(anchorX, gy, dw * 0.75f,
            intArrayOf(Colors.withAlpha(Colors.GOLD, 0.18f + 0.22f * voice), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
        if (whole) c.drawOval(anchorX - dw * 0.45f, boxBottom - 18f, anchorX + dw * 0.45f, boxBottom + 18f,
            Paint(shader = Shader.Radial(anchorX, boxBottom, dw * 0.45f, intArrayOf(Colors.withAlpha(Colors.BLACK, 0.7f), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
        c.save()
        c.clipRect(-W, -H, 2 * W, boxBottom) // only the framing crop at the bottom; raised arms may reach anywhere
        // canvas pixels → screen: the rest-pose bounds sit centred on anchorX with their top at the box top
        c.translate(anchorX - (bounds[0] + bw / 2) * scale, boxTop - (bounds[1] + top * bh) * scale)
        c.scale(scale, scale)
        for (p in rig.parts.sortedBy { it.z }) {
            if (!Rigging.visible(p, st.variants)) continue
            // parts are loaded reduced to about their size on screen, in steps so a shot reuses one copy
            val needH = ((p.height * scale * 1.03f).toInt() / 48 + 1) * 48
            val img = cache.getOrPut("${p.id}@$needH") {
                val f = File(dir, p.file).path
                runCatching { if (needH * 10 < p.height * 9) c.loadImage(f, Int.MAX_VALUE, needH) else c.loadImage(f) }.getOrNull()
            } ?: continue
            c.save()
            for (q in chains[p.id].orEmpty()) {
                val a = st.angles[q.id] ?: 0f
                if (a != 0f) { c.translate(q.pivotX, q.pivotY); c.rotate(a); c.translate(-q.pivotX, -q.pivotY) }
            }
            c.drawImage(img, p.x.toFloat(), p.y.toFloat(), (p.x + p.width).toFloat(), (p.y + p.height).toFloat())
            c.restore()
        }
        c.restore()
        c.restore()
        c.restore()
    }

}
