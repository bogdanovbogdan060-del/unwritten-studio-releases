package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import kotlin.math.*

/** How closely one palette colour appears in an image. */
@Serializable
data class PaletteMatch(
    val name: String,
    val argb: Int,
    /** Smallest CIEDE2000 difference between the palette colour and any colour of the image. */
    val deltaE: Double,
    /** Share of the image's visible pixels within ΔE 5 of the palette colour (percent). */
    val coveragePercent: Double,
) {
    /** ΔE ≤ 2: indistinguishable at a glance; ≤ 5: close; above: the colour is not in the image. */
    val verdict get() = when { deltaE <= 2.0 -> PaletteVerdict.EXACT; deltaE <= 5.0 -> PaletteVerdict.CLOSE; else -> PaletteVerdict.MISSING }
}

@Serializable
enum class PaletteVerdict { EXACT, CLOSE, MISSING }

/** One checklist point and whether the reviewer confirmed it for this draft. */
@Serializable
data class ChecklistAnswer(val item: String, val confirmed: Boolean)

/**
 * The identity review recorded with an approved version: which identity it was compared with, what the reviewer
 * confirmed, and how the palette matched. Required for approval while a locked identity has a checklist.
 */
@Serializable
data class IdentityReview(
    val reviewedAt: Long,
    val identity: IdentityLink,
    val checklist: List<ChecklistAnswer>,
    val palette: List<PaletteMatch>,
    val note: String = "",
)

/** Whether a recorded lineage is still the current state of its identity. */
@Serializable
data class LineageStatus(val link: IdentityLink, val currentRevision: Int?, val currentApprovedVersion: Int?, val locked: Boolean) {
    /** The identity changed after this was made (new revision), or was unlocked. */
    val stale get() = !locked || currentRevision != link.revision
    /** The source of truth itself moved to another approved version. */
    val versionChanged get() = currentApprovedVersion != null && currentApprovedVersion != link.approvedVersion
}

object PaletteCheck {
    private fun lin(c: Int): Double { val v = c / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }

    /** CIE L*a*b* (D65) of an sRGB colour. */
    fun lab(argb: Int): DoubleArray {
        val r = lin(argb shr 16 and 255); val g = lin(argb shr 8 and 255); val b = lin(argb and 255)
        val x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883
        fun f(t: Double) = if (t > 216.0 / 24389) cbrt(t) else (24389.0 / 27 * t + 16) / 116
        val fx = f(x); val fy = f(y); val fz = f(z)
        return doubleArrayOf(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    /** CIEDE2000 colour difference. */
    fun deltaE2000(p: DoubleArray, q: DoubleArray): Double {
        val (l1, a1, b1) = Triple(p[0], p[1], p[2]); val (l2, a2, b2) = Triple(q[0], q[1], q[2])
        val c1 = hypot(a1, b1); val c2 = hypot(a2, b2); val cm = (c1 + c2) / 2
        val g = 0.5 * (1 - sqrt(cm.pow(7) / (cm.pow(7) + 25.0.pow(7))))
        val a1p = (1 + g) * a1; val a2p = (1 + g) * a2
        val c1p = hypot(a1p, b1); val c2p = hypot(a2p, b2)
        fun hue(b: Double, a: Double) = if (b == 0.0 && a == 0.0) 0.0 else Math.toDegrees(atan2(b, a)).let { if (it < 0) it + 360 else it }
        val h1 = hue(b1, a1p); val h2 = hue(b2, a2p)
        val dl = l2 - l1; val dc = c2p - c1p
        val dh = when { c1p * c2p == 0.0 -> 0.0; abs(h2 - h1) <= 180 -> h2 - h1; h2 - h1 > 180 -> h2 - h1 - 360; else -> h2 - h1 + 360 }
        val dH = 2 * sqrt(c1p * c2p) * sin(Math.toRadians(dh / 2))
        val lm = (l1 + l2) / 2; val cmp = (c1p + c2p) / 2
        val hm = when { c1p * c2p == 0.0 -> h1 + h2; abs(h1 - h2) <= 180 -> (h1 + h2) / 2; h1 + h2 < 360 -> (h1 + h2 + 360) / 2; else -> (h1 + h2 - 360) / 2 }
        val t = 1 - 0.17 * cos(Math.toRadians(hm - 30)) + 0.24 * cos(Math.toRadians(2 * hm)) + 0.32 * cos(Math.toRadians(3 * hm + 6)) - 0.20 * cos(Math.toRadians(4 * hm - 63))
        val dTheta = 30 * exp(-((hm - 275) / 25).pow(2))
        val rc = 2 * sqrt(cmp.pow(7) / (cmp.pow(7) + 25.0.pow(7)))
        val sl = 1 + 0.015 * (lm - 50).pow(2) / sqrt(20 + (lm - 50).pow(2))
        val sc = 1 + 0.045 * cmp; val sh = 1 + 0.015 * cmp * t
        val rt = -sin(Math.toRadians(2 * dTheta)) * rc
        return sqrt((dl / sl).pow(2) + (dc / sc).pow(2) + (dH / sh).pow(2) + rt * (dc / sc) * (dH / sh))
    }

    /**
     * Compares the palette with the visible pixels of [image]. Colours are counted exactly (no quantisation), so an
     * exact palette colour present in the image gives ΔE 0. Large images are sampled on a regular grid.
     */
    fun check(image: Pixels, palette: List<PaletteColor>): List<PaletteMatch> {
        if (palette.isEmpty()) return emptyList()
        val counts = HashMap<Int, Int>()
        val step = max(1, sqrt(image.argb.size / 250_000.0).toInt())
        var total = 0
        for (y in 0 until image.height step step) for (x in 0 until image.width step step) {
            val c = image.argb[y * image.width + x]
            if ((c ushr 24) < 200) continue
            val k = c and 0xFFFFFF; counts[k] = (counts[k] ?: 0) + 1; total++
        }
        val colours = counts.keys.map { it to lab(it) }
        return palette.map { pc ->
            val target = lab(pc.argb)
            var best = Double.MAX_VALUE; var near = 0
            for ((rgb, l) in colours) {
                val d = deltaE2000(target, l)
                if (d < best) best = d
                if (d <= 5.0) near += counts[rgb]!!
            }
            PaletteMatch(pc.name, pc.argb or (0xFF shl 24), if (best == Double.MAX_VALUE) 100.0 else (best * 100).roundToInt() / 100.0,
                if (total == 0) 0.0 else (near * 1000.0 / total).roundToInt() / 10.0)
        }
    }
}
