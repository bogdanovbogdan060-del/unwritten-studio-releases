package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import studio.unwritten.core.model.CharacterExpression
import studio.unwritten.core.model.CharacterFraming
import studio.unwritten.core.model.CharacterPose
import studio.unwritten.core.visual.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Versioned definition of the UNWRITTEN presenter. The default reconstructs the documented design:
 * black head, glowing gold eyes, angled eyebrows, black suit with gold lapel detailing, gold tie,
 * gold "U" insignia, black trousers, black shoes with gold trim, crown and cape.
 */
@Serializable
data class CharacterSpec(
    val version: Int = 1,
    val name: String = "UNWRITTEN",
    val headColor: Int = 0xFF0B0B0E.toInt(),
    val suitColor: Int = 0xFF0E0E12.toInt(),
    val shirtColor: Int = 0xFF1B1B21.toInt(),
    val goldColor: Int = Colors.GOLD,
    val eyeColor: Int = 0xFFFFD45A.toInt(),
    val capeColor: Int = 0xFF09090B.toInt(),
    val capeLining: Int = 0xFF3A2A08.toInt(),
    val crown: Boolean = true,
    val cape: Boolean = true,
    val eyeGlow: Float = 1f,
    val browAngleBias: Float = 0f,
    val approved: Boolean = false,
    val referenceImagePath: String? = null,
    val notes: String = "Vector reconstruction from the documented description (original reference asset unavailable).",
)

/** Draws a channel's presenter in a shot. [voice] is narration energy 0..1; [anchorX] is the horizontal centre. */
interface Presenter {
    fun draw(c: Canvas2D, pose: CharacterPose, expr: CharacterExpression, frame: CharacterFraming, t: Double, voice: Float, anchorX: Float, seed: Int = 0)
}

/** Procedural vector renderer for the presenter, with poses, expressions, blinking, breathing and voice-reactive eye glow. */
class CharacterRenderer(private val spec: CharacterSpec = CharacterSpec()) : Presenter {

    private data class Arm(val upper: Double, val fore: Double)
    private data class PoseDef(val right: Arm, val left: Arm, val crossed: Boolean = false, val chin: Boolean = false, val point: Boolean = false, val palm: Boolean = false)

    private fun poseDef(p: CharacterPose) = when (p) {
        CharacterPose.STANDING -> PoseDef(Arm(10.0, 5.0), Arm(10.0, 5.0))
        CharacterPose.POINTING -> PoseDef(Arm(78.0, 88.0), Arm(10.0, 5.0), point = true)
        CharacterPose.ARMS_CROSSED -> PoseDef(Arm(14.0, -95.0), Arm(14.0, -95.0), crossed = true)
        CharacterPose.PRESENTING -> PoseDef(Arm(10.0, 5.0), Arm(28.0, 105.0), palm = true)
        CharacterPose.THINKING -> PoseDef(Arm(8.0, -150.0), Arm(10.0, 5.0), chin = true)
    }

    private fun framing(f: CharacterFraming, w: Float, h: Float, anchorX: Float): Triple<Float, Float, Float> = when (f) {
        // returns scale, x of feet-center, y of feet (in canvas units)
        CharacterFraming.FULL_BODY -> { val s = h * 0.86f / 1010f; Triple(s, anchorX, h * 0.965f) }
        CharacterFraming.MEDIUM -> { val s = h * 0.95f / 640f; Triple(s, anchorX, h * 0.06f + 1010f * s) }
        CharacterFraming.CLOSE -> { val s = h * 0.92f / 400f; Triple(s, anchorX, h * 0.05f + 1010f * s) }
    }

    /**
     * Draws the presenter. [t] scene-local seconds; [voice] 0..1 narration energy (drives eye glow);
     * [enterProgress] 0..1 for the entrance animation.
     */
    override fun draw(c: Canvas2D, pose: CharacterPose, expr: CharacterExpression, frame: CharacterFraming, t: Double, voice: Float, anchorX: Float, seed: Int) {
        val (s, fx, fy) = framing(frame, 1920f, 1080f, anchorX)
        val pd = poseDef(pose)
        val g = Ease.outCubic(t / 0.7) // gesture blend from standing
        val base = poseDef(CharacterPose.STANDING)
        fun blend(a: Arm, b: Arm) = Arm(a.upper + (b.upper - a.upper) * g, a.fore + (b.fore - a.fore) * g)
        val right = blend(base.right, pd.right); val left = blend(base.left, pd.left)
        val breath = (sin(2 * PI * t / 4.2) * 0.006).toFloat()
        val sway = (sin(2 * PI * t / 7.0) * 1.2).toFloat()

        c.save()
        c.translate(fx, fy)
        c.scale(s, s)
        c.rotate(sway * 0.15f)
        // ground shadow & rim spotlight
        c.drawOval(-260f, -30f, 260f, 30f, Paint(shader = Shader.Radial(0f, 0f, 260f, intArrayOf(Colors.withAlpha(Colors.BLACK, 0.8f), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
        if (spec.cape) drawCape(c, t)
        drawLegs(c)
        c.save(); c.translate(0f, -420f); c.scale(1f, 1f + breath); c.translate(0f, 420f)
        if (!pd.crossed) { drawArm(c, -1, right, pd.point, false, pd.chin); }
        drawTorso(c)
        if (!pd.crossed) drawArm(c, 1, left, false, pd.palm, false) else drawCrossedArms(c, g)
        drawHead(c, expr, t, voice, seed)
        c.restore()
        c.restore()
    }

    private fun gold(a: Float = 1f) = Paint(color = spec.goldColor, alpha = a)

    private fun drawCape(c: Canvas2D, t: Double) {
        val w1 = (sin(2 * PI * t / 3.1) * 18).toFloat(); val w2 = (sin(2 * PI * t / 2.3 + 1) * 14).toFloat()
        val p = Path().moveTo(-150f, -735f)
            .cubicTo(-230f, -600f, -300f + w1, -300f, -330f + w1, -70f)
            .quadTo(-160f, -40f + w2, 0f, -60f)
            .quadTo(160f, -40f - w2, 330f - w1, -70f)
            .cubicTo(300f - w1, -300f, 230f, -600f, 150f, -735f).close()
        c.drawPath(p, Paint(shader = Shader.Linear(-300f, -700f, 300f, -60f, intArrayOf(spec.capeColor, Colors.lerp(spec.capeColor, spec.capeLining, 0.6f), spec.capeColor), floatArrayOf(0f, 0.55f, 1f))))
        c.drawPath(p, Paint(color = spec.goldColor, style = PaintStyle.STROKE, strokeWidth = 7f, alpha = 0.85f))
        // inner lining visible at hem
        val hem = Path().moveTo(-330f + w1, -70f).quadTo(-160f, -40f + w2, 0f, -60f).quadTo(160f, -40f - w2, 330f - w1, -70f)
            .quadTo(160f, -20f - w2, 0f, -30f).quadTo(-160f, -20f + w2, -330f + w1, -70f).close()
        c.drawPath(hem, Paint(color = spec.capeLining, alpha = 0.9f))
    }

    private fun drawLegs(c: Canvas2D) {
        for (side in listOf(-1f, 1f)) {
            val leg = Path().moveTo(side * 12f, -430f).lineTo(side * 118f, -430f).lineTo(side * 98f, -45f).lineTo(side * 30f, -45f).close()
            c.drawPath(leg, Paint(shader = Shader.Linear(side * 20f, 0f, side * 115f, 0f, intArrayOf(spec.suitColor, Colors.lerp(spec.suitColor, Colors.GRAPHITE, 0.6f)), floatArrayOf(0f, 1f))))
            c.drawLine(side * 64f, -400f, side * 64f, -60f, Paint(color = Colors.GRAPHITE, strokeWidth = 2f, style = PaintStyle.STROKE, alpha = 0.6f))
            // shoes with gold trim
            val shoe = Path().moveTo(side * 24f, -50f).lineTo(side * 104f, -50f).quadTo(side * 150f, -40f, side * 150f, -14f).lineTo(side * 150f, -2f).lineTo(side * 22f, -2f).close()
            c.drawPath(shoe, Paint(color = 0xFF050506.toInt()))
            c.drawLine(side * 24f, -6f, side * 150f, -6f, gold().copy(style = PaintStyle.STROKE, strokeWidth = 6f))
            c.drawLine(side * 90f, -48f, side * 128f, -34f, gold(0.7f).copy(style = PaintStyle.STROKE, strokeWidth = 3f))
        }
    }

    private fun drawTorso(c: Canvas2D) {
        val jacket = Path().moveTo(-165f, -735f).quadTo(-178f, -600f, -128f, -480f).lineTo(-132f, -405f).quadTo(0f, -380f, 132f, -405f)
            .lineTo(128f, -480f).quadTo(178f, -600f, 165f, -735f).quadTo(0f, -770f, -165f, -735f).close()
        c.drawPath(jacket, Paint(shader = Shader.Linear(-170f, 0f, 170f, 0f, intArrayOf(spec.suitColor, Colors.lerp(spec.suitColor, Colors.GRAPHITE, 0.45f), spec.suitColor), floatArrayOf(0f, 0.7f, 1f))))
        // shirt V
        val shirt = Path().moveTo(-48f, -748f).lineTo(48f, -748f).lineTo(0f, -575f).close()
        c.drawPath(shirt, Paint(color = spec.shirtColor))
        // tie
        val knot = Path().moveTo(-17f, -748f).lineTo(17f, -748f).lineTo(11f, -722f).lineTo(-11f, -722f).close()
        val tie = Path().moveTo(-11f, -722f).lineTo(11f, -722f).lineTo(26f, -600f).lineTo(0f, -566f).lineTo(-26f, -600f).close()
        val tiePaint = Paint(shader = Shader.Linear(-26f, -740f, 26f, -570f, intArrayOf(Colors.GOLD_LIGHT, spec.goldColor, Colors.GOLD_DEEP), floatArrayOf(0f, 0.5f, 1f)))
        c.drawPath(tie, tiePaint); c.drawPath(knot, tiePaint)
        c.drawLine(-14f, -690f, 14f, -676f, Paint(color = Colors.GOLD_DEEP, strokeWidth = 3f, style = PaintStyle.STROKE, alpha = 0.6f))
        // lapels with gold detailing
        for (side in listOf(-1f, 1f)) {
            val lapel = Path().moveTo(side * 52f, -752f).lineTo(side * 118f, -728f).lineTo(side * 92f, -680f).lineTo(side * 112f, -664f).lineTo(side * 6f, -560f).close()
            c.drawPath(lapel, Paint(color = Colors.lerp(spec.suitColor, Colors.BLACK, 0.3f)))
            c.drawPath(lapel, Paint(color = spec.goldColor, style = PaintStyle.STROKE, strokeWidth = 5f))
        }
        // buttons
        c.drawCircle(0f, -520f, 7f, gold()); c.drawCircle(0f, -470f, 7f, gold())
        // U insignia on the chest
        c.save(); c.translate(98f, -630f)
        c.drawCircle(0f, 0f, 26f, Paint(color = Colors.BLACK, alpha = 0.6f))
        c.drawCircle(0f, 0f, 26f, gold().copy(style = PaintStyle.STROKE, strokeWidth = 3.5f))
        val u = Path().moveTo(-11f, -12f).lineTo(-11f, 2f).quadTo(-11f, 13f, 0f, 13f).quadTo(11f, 13f, 11f, 2f).lineTo(11f, -12f)
        c.drawPath(u, gold().copy(style = PaintStyle.STROKE, strokeWidth = 6f))
        c.restore()
        // rim light on right edge
        val rim = Path().moveTo(165f, -735f).quadTo(178f, -600f, 128f, -480f).lineTo(132f, -405f)
        c.drawPath(rim, gold(0.35f).copy(style = PaintStyle.STROKE, strokeWidth = 4f))
        // neck
        c.drawRect(-30f, -790f, 30f, -745f, Paint(color = spec.headColor))
    }

    private fun drawArm(c: Canvas2D, side: Int, a: Arm, point: Boolean, palm: Boolean, chin: Boolean) {
        val sx = side * 150f; val sy = -715f
        val u = Math.toRadians(a.upper); val f = Math.toRadians(a.fore)
        val ex = sx + side * (sin(u) * 190).toFloat(); val ey = sy + (cos(u) * 190).toFloat()
        val hx = ex + side * (sin(f) * 175).toFloat(); val hy = ey + (cos(f) * 175).toFloat()
        val sleeve = Paint(color = Colors.lerp(spec.suitColor, Colors.GRAPHITE, 0.25f), style = PaintStyle.STROKE, strokeWidth = 66f)
        c.drawLine(sx, sy, ex, ey, sleeve)
        c.drawLine(ex, ey, hx, hy, sleeve.copy(strokeWidth = 58f))
        // gold cuff
        val cx = ex + (hx - ex) * 0.86f; val cy = ey + (hy - ey) * 0.86f
        c.drawCircle(cx, cy, 30f, Paint(color = spec.goldColor, style = PaintStyle.STROKE, strokeWidth = 5f, alpha = 0.9f))
        c.drawCircle(hx, hy, 30f, Paint(color = spec.headColor))
        c.drawCircle(hx, hy, 30f, gold(0.3f).copy(style = PaintStyle.STROKE, strokeWidth = 3f))
        if (point) {
            val dx = hx - ex; val dy = hy - ey; val len = kotlin.math.sqrt(dx * dx + dy * dy)
            c.drawLine(hx, hy, hx + dx / len * 62f, hy + dy / len * 62f, Paint(color = spec.headColor, style = PaintStyle.STROKE, strokeWidth = 16f))
        }
        if (palm) c.drawOval(hx - 34f, hy - 14f, hx + 34f, hy + 10f, gold(0.25f))
    }

    private fun drawCrossedArms(c: Canvas2D, g: Double) {
        val sleeve = Paint(color = Colors.lerp(spec.suitColor, Colors.GRAPHITE, 0.3f), style = PaintStyle.STROKE, strokeWidth = 64f)
        for (side in listOf(-1f, 1f)) {
            c.drawLine(side * 150f, -715f, side * 165f, -560f, sleeve)
            c.drawLine(side * 165f, -560f, -side * 95f, -585f + side * 18f, sleeve.copy(strokeWidth = 58f))
            c.drawCircle(-side * 110f, -585f + side * 18f, 29f, Paint(color = spec.headColor))
        }
        c.drawLine(-165f, -562f, 165f, -578f, Paint(color = spec.goldColor, style = PaintStyle.STROKE, strokeWidth = 3f, alpha = 0.5f))
    }

    private fun drawHead(c: Canvas2D, expr: CharacterExpression, t: Double, voice: Float, seed: Int) {
        // head
        c.drawOval(-82f, -958f, 82f, -772f, Paint(shader = Shader.Radial(28f, -900f, 150f, intArrayOf(0xFF24242B.toInt(), spec.headColor, 0xFF030304.toInt()), floatArrayOf(0f, 0.55f, 1f))))
        c.drawOval(-82f, -958f, 82f, -772f, gold(0.28f).copy(style = PaintStyle.STROKE, strokeWidth = 3f))
        // jaw shading
        c.drawOval(-60f, -830f, 60f, -772f, Paint(color = Colors.BLACK, alpha = 0.35f))

        // expression parameters
        var eyeH = 17f; var browL = 14f; var browR = 14f; var browLiftL = 0f; var browLiftR = 0f
        when (expr) {
            CharacterExpression.NEUTRAL -> {}
            CharacterExpression.SERIOUS -> { eyeH = 13f; browL = 22f; browR = 22f; browLiftL = 4f; browLiftR = 4f }
            CharacterExpression.SKEPTICAL -> { eyeH = 14f; browL = 2f; browLiftL = -16f; browR = 22f; browLiftR = 4f }
            CharacterExpression.SURPRISED -> { eyeH = 24f; browL = -4f; browR = -4f; browLiftL = -18f; browLiftR = -18f }
            CharacterExpression.KNOWING -> { eyeH = 9f; browL = 16f; browR = 16f }
        }
        browL += spec.browAngleBias; browR += spec.browAngleBias
        // blink: deterministic schedule every ~3.5–5 s
        val period = 3.6 + Noise.hash(seed, 1) * 1.6
        val ph = (t + Noise.hash(seed, 2) * 2) % period
        val blink = if (ph < 0.13) (1 - sin(PI * ph / 0.13)).toFloat().coerceAtLeast(0.08f) else 1f
        val glow = (0.55f + 0.45f * voice) * spec.eyeGlow
        for (side in listOf(-1f, 1f)) {
            val ex = side * 37f; val ey = -868f
            c.drawCircle(ex, ey, 64f, Paint(shader = Shader.Radial(ex, ey, 64f, intArrayOf(Colors.withAlpha(spec.eyeColor, 0.42f * glow), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
            val h = eyeH * blink
            val eye = Path().moveTo(ex - 25f * side, ey + 2f).quadTo(ex, ey - h, ex + 25f * side, ey - 3f * side.coerceAtLeast(0f) - 2f).quadTo(ex, ey + h * 0.7f, ex - 25f * side, ey + 2f).close()
            c.drawPath(eye, Paint(shader = Shader.Radial(ex, ey, 26f, intArrayOf(0xFFFFFBE6.toInt(), spec.eyeColor, Colors.GOLD_DEEP), floatArrayOf(0f, 0.45f, 1f))))
            // eyebrow: inner end lower (angled), lifted per expression
            val ang = Math.toRadians((if (side < 0) browL else browR).toDouble())
            val lift = if (side < 0) browLiftL else browLiftR
            val inner = ex - side * 24f; val outer = ex + side * 30f
            val by = ey - 30f + lift
            val dy = (kotlin.math.tan(ang) * 54).toFloat()
            c.drawLine(inner, by + dy / 2, outer, by - dy / 2, Paint(color = 0xFF3A3423.toInt(), style = PaintStyle.STROKE, strokeWidth = 9f))
            c.drawLine(inner, by + dy / 2, outer, by - dy / 2, gold(0.35f).copy(style = PaintStyle.STROKE, strokeWidth = 2.5f))
        }
        if (spec.crown) drawCrown(c, t)
    }

    private fun drawCrown(c: Canvas2D, t: Double) {
        val baseY = -940f
        val p = Path().moveTo(-66f, baseY).lineTo(-74f, baseY - 64f).lineTo(-40f, baseY - 30f).lineTo(-20f, baseY - 78f).lineTo(0f, baseY - 36f)
            .lineTo(20f, baseY - 78f).lineTo(40f, baseY - 30f).lineTo(74f, baseY - 64f).lineTo(66f, baseY).close()
        c.drawPath(p, Paint(shader = Shader.Linear(-70f, baseY - 80f, 70f, baseY, intArrayOf(Colors.GOLD_LIGHT, spec.goldColor, Colors.GOLD_DEEP), floatArrayOf(0f, 0.5f, 1f))))
        c.drawRect(-68f, baseY - 6f, 68f, baseY + 8f, Paint(color = Colors.GOLD_DEEP))
        val sparkle = (0.5 + 0.5 * sin(t * 2.2)).toFloat()
        for ((x, y) in listOf(-74f to baseY - 64f, -20f to baseY - 78f, 20f to baseY - 78f, 74f to baseY - 64f)) c.drawCircle(x, y, 7f, Paint(color = Colors.IVORY, alpha = 0.6f + 0.4f * sparkle))
        c.drawCircle(0f, baseY, 6f, Paint(color = Colors.RED))
    }
}
