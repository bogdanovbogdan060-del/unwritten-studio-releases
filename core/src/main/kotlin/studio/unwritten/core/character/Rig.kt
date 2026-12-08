package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import studio.unwritten.core.model.CharacterExpression
import studio.unwritten.core.model.CharacterPose
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.*

/*
 * Sides follow the rigging convention: "L" and "R" are the character's own left and right (a character facing the
 * viewer has its left arm on the right of the screen). Angles are degrees, clockwise on screen.
 *
 * 2D cut-out rig: the character as separate layered parts (head, torso, arms, legs, mouth and eye variants) placed on
 * one canvas, with pivots, a parent hierarchy and rotation limits. Poses rotate parts about their pivots; expressions
 * choose one variant per group (mouth=open, eyes=closed). Parts are the user's own artwork, imported from an
 * OpenRaster (.ora, exported by Krita, GIMP, MyPaint) or a ZIP of PNG layers; nothing is redrawn or generated.
 */

/** One layer of the rig. Positions are in canvas pixels; the part image is drawn at ([x], [y]) before rotation. */
@Serializable
data class RigPart(
    val id: String,
    val name: String,
    /** Image file, relative to the rig directory. */
    val file: String,
    val width: Int, val height: Int,
    val x: Int, val y: Int,
    /** Rotation centre in canvas pixels (a joint: shoulder for an upper arm, neck for the head). */
    val pivotX: Float, val pivotY: Float,
    val parent: String? = null,
    /** Drawing order: higher is in front. */
    val z: Int,
    val minAngle: Float = -45f, val maxAngle: Float = 45f,
    /** Variant group (e.g. "mouth") and this part's variant in it (e.g. "open"); null for ordinary parts. */
    val group: String? = null, val variant: String? = null,
    val visibleByDefault: Boolean = true,
)

/** Rotations in degrees (clockwise on screen) by part id; parts not listed stay at 0. */
@Serializable
data class RigPose(val name: String, val angles: Map<String, Float>)

/** The variant chosen per group (group → variant). */
@Serializable
data class RigExpression(val name: String, val variants: Map<String, String>)

@Serializable
enum class RigWarning {
    /** The parts in their rest pose do not match the locked identity's silhouette closely. */
    SILHOUETTE_DIFFERS,
    /** A palette colour of the identity is missing from the parts. */
    PALETTE_COLOUR_MISSING,
    /** The identity image is not cut out, so the silhouette cannot be compared. */
    IDENTITY_NOT_CUT_OUT,
    /** No part could be recognised as the head. */
    NO_HEAD,
    /** Parts whose names were not recognised; they are attached to the body without limits that fit them. */
    UNRECOGNISED_PARTS,
    /** No locked identity to validate against. */
    NO_IDENTITY,
}

/** How the rig's rest pose compares with the locked identity. */
@Serializable
data class RigValidation(
    /** Intersection over union of the silhouettes (0–1), null when it could not be compared. */
    val silhouetteIoU: Double? = null,
    val palette: List<PaletteMatch> = emptyList(),
    val warnings: List<RigWarning> = emptyList(),
    val unrecognised: List<String> = emptyList(),
)

@Serializable
data class CharacterRig(
    val id: String,
    val createdAt: Long,
    val sourceName: String,
    val canvasWidth: Int, val canvasHeight: Int,
    val parts: List<RigPart>,
    val poses: List<RigPose> = emptyList(),
    val expressions: List<RigExpression> = emptyList(),
    val identity: IdentityLink? = null,
    val validation: RigValidation = RigValidation(),
    /** Used for the presenter in new videos; set only by an explicit, confirmed user action. */
    val useInVideos: Boolean = false,
    val updatedAt: Long = createdAt,
) {
    val groups: Map<String, List<RigPart>> get() = parts.filter { it.group != null }.groupBy { it.group!! }
}

/** What to draw: rotations plus the visible variant of each group. */
data class RigState(val angles: Map<String, Float> = emptyMap(), val variants: Map<String, String> = emptyMap())

/** A layer read from an import, before rigging. */
class ImportedLayer(val name: String, val pixels: Pixels, val x: Int, val y: Int, val visible: Boolean)

/** The layers of an import (bottom to top) and the rig description, when the file was exported by this app. */
class LayerFile(val width: Int, val height: Int, val layers: List<ImportedLayer>, val rigJson: String?)

object Rigging {
    const val MAX_PARTS = 64
    const val MAX_CANVAS = 4096

    // ------------------------------------------------------------------ import

    /**
     * Reads an OpenRaster file or a ZIP of PNG layers. [decode] turns PNG bytes into pixels (platform decoder).
     * Returns the canvas size and the layers bottom-to-top, each cropped to its visible pixels.
     */
    fun readLayers(input: InputStream, decode: (ByteArray) -> Pixels?): LayerFile {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(input).use { z ->
            var total = 0L
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val b = z.readBytes(); total += b.size
                if (total > 200L * 1024 * 1024) throw CharacterException("The layer file is larger than 200 MB", "rig_too_large")
                entries[e.name] = b
            }
        }
        if (entries.isEmpty()) throw CharacterException("The file is not a ZIP or OpenRaster file", "rig_not_layers")
        val stack = entries["stack.xml"]?.decodeToString()
        val layers = ArrayList<ImportedLayer>()
        var cw = 0; var ch = 0
        if (stack != null) {
            Regex("<image[^>]*\\bw=\"(\\d+)\"[^>]*\\bh=\"(\\d+)\"").find(stack)?.let { cw = it.groupValues[1].toInt(); ch = it.groupValues[2].toInt() }
            fun attr(tag: String, k: String) = Regex("\\b$k=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)
            // stack.xml lists the top layer first
            for (m in Regex("<layer\\b[^>]*>").findAll(stack).toList().asReversed()) {
                val tag = m.value
                val src = attr(tag, "src") ?: continue
                val bytes = entries[src] ?: continue
                val px = decode(bytes) ?: continue
                layers += crop(xmlText(attr(tag, "name") ?: src.substringAfterLast('/').substringBeforeLast('.')), px,
                    attr(tag, "x")?.toIntOrNull() ?: 0, attr(tag, "y")?.toIntOrNull() ?: 0, attr(tag, "visibility") != "hidden") ?: continue
            }
        } else {
            // A ZIP of PNGs: every layer covers the same canvas; file order (or a leading number) is the stacking order.
            val pngs = entries.filterKeys { it.lowercase().endsWith(".png") && !it.startsWith("__MACOSX") }.toList()
                .sortedWith(compareBy({ Regex("^(\\d+)").find(it.first.substringAfterLast('/'))?.value?.toIntOrNull() ?: Int.MAX_VALUE }, { it.first }))
            for ((name, bytes) in pngs) {
                val px = decode(bytes) ?: continue
                cw = max(cw, px.width); ch = max(ch, px.height)
                val base = name.substringAfterLast('/').substringBeforeLast('.').replace(Regex("^\\d+[_\\- ]*"), "")
                layers += crop(base, px, 0, 0, true) ?: continue
            }
        }
        if (layers.isEmpty()) throw CharacterException("No image layers were found in the file", "rig_no_layers")
        if (layers.size > MAX_PARTS) throw CharacterException("At most $MAX_PARTS layers are supported", "rig_too_many_layers")
        if (cw <= 0 || ch <= 0) { cw = layers.maxOf { it.x + it.pixels.width }; ch = layers.maxOf { it.y + it.pixels.height } }
        if (cw > MAX_CANVAS || ch > MAX_CANVAS) throw CharacterException("The canvas is larger than $MAX_CANVAS px", "rig_too_large")
        return LayerFile(cw, ch, layers, entries["unwritten-rig.json"]?.decodeToString())
    }

    private fun xmlText(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** Crops a layer to its visible pixels (null if it has none). */
    private fun crop(name: String, p: Pixels, x0: Int, y0: Int, visible: Boolean): ImportedLayer? {
        var l = p.width; var t = p.height; var r = -1; var b = -1
        for (y in 0 until p.height) for (x in 0 until p.width) if ((p.argb[y * p.width + x] ushr 24) > 0) { l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y) }
        if (r < 0) return null
        val w = r - l + 1; val h = b - t + 1
        val out = IntArray(w * h)
        for (y in 0 until h) System.arraycopy(p.argb, (t + y) * p.width + l, out, y * w, w)
        return ImportedLayer(name.trim().ifBlank { "layer" }, Pixels(w, h, out), x0 + l, y0 + t, visible)
    }

    // ------------------------------------------------------------------ automatic rigging by layer names

    private enum class Role(val parent: Role?, val pivot: Char, val limit: Float) {
        // pivot: c = centre, t = top centre, b = bottom centre
        TORSO(null, 'c', 8f), HIPS(TORSO, 't', 8f), NECK(TORSO, 'b', 15f), HEAD(NECK, 'b', 25f),
        UPPER_ARM_L(TORSO, 't', 130f), LOWER_ARM_L(UPPER_ARM_L, 't', 140f), HAND_L(LOWER_ARM_L, 't', 45f),
        UPPER_ARM_R(TORSO, 't', 130f), LOWER_ARM_R(UPPER_ARM_R, 't', 140f), HAND_R(LOWER_ARM_R, 't', 45f),
        UPPER_LEG_L(HIPS, 't', 60f), LOWER_LEG_L(UPPER_LEG_L, 't', 90f), FOOT_L(LOWER_LEG_L, 't', 30f),
        UPPER_LEG_R(HIPS, 't', 60f), LOWER_LEG_R(UPPER_LEG_R, 't', 90f), FOOT_R(LOWER_LEG_R, 't', 30f),
        FACE(HEAD, 'c', 10f),
    }

    private val roleNames = mapOf(
        Role.TORSO to setOf("torso", "body", "chest", "trunk", "spine"), Role.HIPS to setOf("hips", "hip", "pelvis", "waist"),
        Role.NECK to setOf("neck"), Role.HEAD to setOf("head", "skull"),
        Role.UPPER_ARM_L to setOf("upperarml", "arml", "leftarm", "leftupperarm", "lupperarm", "larm"),
        Role.LOWER_ARM_L to setOf("forearml", "lowerarml", "leftforearm", "leftlowerarm", "lforearm", "llowerarm"),
        Role.HAND_L to setOf("handl", "lefthand", "lhand"),
        Role.UPPER_ARM_R to setOf("upperarmr", "armr", "rightarm", "rightupperarm", "rupperarm", "rarm"),
        Role.LOWER_ARM_R to setOf("forearmr", "lowerarmr", "rightforearm", "rightlowerarm", "rforearm", "rlowerarm"),
        Role.HAND_R to setOf("handr", "righthand", "rhand"),
        Role.UPPER_LEG_L to setOf("thighl", "upperlegl", "legl", "leftleg", "leftthigh", "leftupperleg", "lthigh", "lleg"),
        Role.LOWER_LEG_L to setOf("shinl", "lowerlegl", "calfl", "leftshin", "leftlowerleg", "leftcalf", "lshin"),
        Role.FOOT_L to setOf("footl", "leftfoot", "lfoot", "shoel", "leftshoe"),
        Role.UPPER_LEG_R to setOf("thighr", "upperlegr", "legr", "rightleg", "rightthigh", "rightupperleg", "rthigh", "rleg"),
        Role.LOWER_LEG_R to setOf("shinr", "lowerlegr", "calfr", "rightshin", "rightlowerleg", "rightcalf", "rshin"),
        Role.FOOT_R to setOf("footr", "rightfoot", "rfoot", "shoer", "rightshoe"),
    )
    private val faceWords = setOf("mouth", "eye", "eyes", "brow", "brows", "eyebrow", "eyebrows", "nose", "mask", "face", "lips", "pupil", "pupils", "hair", "ear", "ears", "beard", "glasses")

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")

    /** Stable part id from a layer name: "Upper arm.L" → upper_arm_l. */
    fun partId(name: String, taken: Set<String>): String {
        val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "part" }.take(40)
        var id = base; var k = 2
        while (id in taken) id = "${base}_${k++}"
        return id
    }

    /**
     * Builds a rig from layers: ids from names, variant groups from "group=variant" names (e.g. "mouth=open"),
     * parents, pivots and limits from recognised body-part names. Unrecognised parts hang from the torso.
     */
    fun autoRig(id: String, now: Long, sourceName: String, canvasW: Int, canvasH: Int, layers: List<ImportedLayer>): CharacterRig {
        val taken = HashSet<String>()
        data class Pre(val layer: ImportedLayer, val id: String, val role: Role?, val group: String?, val variant: String?)
        val pre = layers.mapIndexed { i, l ->
            val (base, variant) = l.name.split('=', limit = 2).let { if (it.size == 2) it[0].trim() to it[1].trim().ifBlank { null } else l.name to null }
            val n = norm(base)
            val role = roleNames.entries.firstOrNull { n in it.value }?.key
                ?: if (faceWords.any { n == it || n.startsWith(it) }) Role.FACE else null
            Pre(l, partId(if (variant != null) "${base}_$variant" else base, taken).also { taken += it }, role, if (variant != null) norm(base).ifBlank { null } else null, variant)
        }
        val byRole = HashMap<Role, String>()
        for (p in pre) if (p.role != null && p.role != Role.FACE && p.group == null && p.role !in byRole) byRole[p.role] = p.id
        fun parentFor(r: Role?): String? {
            var cur = r?.parent
            while (cur != null) { byRole[cur]?.let { return it }; cur = cur.parent }
            return null
        }
        val root = byRole[Role.TORSO] ?: byRole[Role.HIPS]
        val parts = pre.mapIndexed { i, p ->
            val l = p.layer
            val (px, py) = when (p.role?.pivot ?: 'c') {
                't' -> l.x + l.pixels.width / 2f to l.y.toFloat()
                'b' -> l.x + l.pixels.width / 2f to (l.y + l.pixels.height).toFloat()
                else -> l.x + l.pixels.width / 2f to l.y + l.pixels.height / 2f
            }
            val parent = when {
                p.role == Role.FACE -> byRole[Role.HEAD] ?: root
                p.role != null -> parentFor(p.role) ?: if (p.id == root) null else root
                else -> if (p.id == root) null else root
            }?.takeIf { it != p.id }
            val limit = p.role?.limit ?: 20f
            RigPart(p.id, l.name, "parts/${p.id}.png", l.pixels.width, l.pixels.height, l.x, l.y, px, py, parent, i, -limit, limit, p.group, p.variant, l.visible)
        }
        // Within a group exactly one variant is shown by default: the visible one, else "neutral"/"default", else the first.
        val fixed = parts.groupBy { it.group }.flatMap { (g, ps) ->
            if (g == null) ps else {
                val pick = ps.firstOrNull { it.visibleByDefault && ps.count { q -> q.visibleByDefault } == 1 }
                    ?: ps.firstOrNull { it.variant in setOf("neutral", "default", "closed_neutral", "rest") } ?: ps.first()
                ps.map { it.copy(visibleByDefault = it.id == pick.id) }
            }
        }.sortedBy { it.z }
        return CharacterRig(id, now, sourceName, canvasW, canvasH, fixed)
    }

    /**
     * Restores joints, limits, poses and expressions from a rig description saved with an earlier export, for parts
     * that still exist under the same id. Images, positions and the drawing order always come from the layers.
     */
    fun restoreFrom(rig: CharacterRig, saved: CharacterRig): CharacterRig {
        val old = saved.parts.associateBy { it.id }
        val ids = rig.parts.map { it.id }.toSet()
        val parts = rig.parts.map { p -> old[p.id]?.let { o -> p.copy(pivotX = o.pivotX, pivotY = o.pivotY, parent = o.parent?.takeIf { it in ids && it != p.id }, minAngle = o.minAngle, maxAngle = o.maxAngle) } ?: p }
        val restored = rig.copy(parts = parts)
        // a restored parent chain must not loop
        val byId = parts.associateBy { it.id }
        for (p in parts) { var cur = p.parent; var n = 0; while (cur != null) { if (cur == p.id || n++ > parts.size) return rig; cur = byId[cur]?.parent } }
        val groups = restored.groups
        return restored.copy(
            poses = saved.poses.map { RigPose(it.name, clamp(restored, it.angles)) },
            expressions = saved.expressions.map { e -> RigExpression(e.name, e.variants.filter { (g, v) -> groups[g]?.any { it.variant == v } == true }) },
        )
    }

    fun unrecognised(rig: CharacterRig): List<String> = rig.parts.filter { p ->
        val n = norm(p.name.substringBefore('='))
        roleNames.values.none { n in it } && faceWords.none { n == it || n.startsWith(it) }
    }.map { it.name }

    // ------------------------------------------------------------------ poses and expressions

    /** Default state: no rotation, each group's default variant. */
    fun rest(rig: CharacterRig) = RigState(emptyMap(), rig.groups.mapValues { (_, ps) -> (ps.firstOrNull { it.visibleByDefault } ?: ps.first()).variant ?: "" })

    /** Built-in pose angles by role id, applied to parts that exist; a saved pose with the same name wins. */
    private val builtinPoses: Map<CharacterPose, Map<Role, Float>> = mapOf(
        CharacterPose.STANDING to emptyMap(),
        CharacterPose.POINTING to mapOf(Role.UPPER_ARM_R to 75f, Role.LOWER_ARM_R to 10f, Role.HEAD to -4f),
        CharacterPose.ARMS_CROSSED to mapOf(Role.UPPER_ARM_L to 18f, Role.LOWER_ARM_L to 100f, Role.UPPER_ARM_R to -18f, Role.LOWER_ARM_R to -100f),
        CharacterPose.PRESENTING to mapOf(Role.UPPER_ARM_L to -40f, Role.LOWER_ARM_L to -25f, Role.HEAD to 3f),
        CharacterPose.THINKING to mapOf(Role.UPPER_ARM_R to -15f, Role.LOWER_ARM_R to -135f, Role.HEAD to 6f),
    )
    private val expressionVariants: Map<CharacterExpression, Map<String, List<String>>> = mapOf(
        CharacterExpression.NEUTRAL to mapOf("mouth" to listOf("neutral", "closed", "default")),
        CharacterExpression.SKEPTICAL to mapOf("mouth" to listOf("skeptical", "flat", "neutral"), "brows" to listOf("skeptical", "raised"), "eyebrows" to listOf("skeptical", "raised")),
        CharacterExpression.SERIOUS to mapOf("mouth" to listOf("serious", "flat", "neutral"), "brows" to listOf("serious", "frown"), "eyebrows" to listOf("serious", "frown")),
        CharacterExpression.SURPRISED to mapOf("mouth" to listOf("surprised", "o", "open"), "brows" to listOf("raised", "surprised"), "eyebrows" to listOf("raised", "surprised"), "eyes" to listOf("wide", "open")),
        CharacterExpression.KNOWING to mapOf("mouth" to listOf("smirk", "smile", "knowing"), "brows" to listOf("knowing", "raised"), "eyebrows" to listOf("knowing", "raised")),
    )

    private fun roleOf(p: RigPart): Role? = roleNames.entries.firstOrNull { norm(p.name) in it.value }?.key

    fun poseAngles(rig: CharacterRig, pose: CharacterPose): Map<String, Float> {
        rig.poses.firstOrNull { it.name.equals(pose.name, ignoreCase = true) }?.let { return clamp(rig, it.angles) }
        val want = builtinPoses[pose].orEmpty()
        return clamp(rig, rig.parts.mapNotNull { p -> roleOf(p)?.let { r -> want[r]?.let { p.id to it } } }.toMap())
    }

    fun expressionVariants(rig: CharacterRig, e: CharacterExpression): Map<String, String> {
        rig.expressions.firstOrNull { it.name.equals(e.name, ignoreCase = true) }?.let { return rest(rig).variants + it.variants }
        val base = rest(rig).variants.toMutableMap()
        for ((group, prefs) in expressionVariants[e].orEmpty()) {
            val available = rig.groups[group]?.mapNotNull { it.variant }.orEmpty()
            prefs.firstOrNull { it in available }?.let { base[group] = it }
        }
        return base
    }

    fun clamp(rig: CharacterRig, angles: Map<String, Float>): Map<String, Float> =
        angles.mapNotNull { (id, a) -> rig.parts.firstOrNull { it.id == id }?.let { p -> id to a.coerceIn(p.minAngle, p.maxAngle) } }.toMap()

    /**
     * Talking and blinking on top of an expression: the mouth opens with the voice level (if an open variant exists),
     * and the eyes close briefly every few seconds (if a closed variant exists).
     */
    fun live(rig: CharacterRig, base: Map<String, String>, t: Double, voice: Float): Map<String, String> {
        val v = base.toMutableMap()
        rig.groups["mouth"]?.mapNotNull { it.variant }?.let { vs -> val open = listOf("open", "talk", "a", "o").firstOrNull { it in vs }; if (open != null && voice > 0.35f) v["mouth"] = open }
        for (g in listOf("eyes", "eye")) rig.groups[g]?.mapNotNull { it.variant }?.let { vs -> if ("closed" in vs && (t % 4.3) in 2.0..2.13) v[g] = "closed" }
        return v
    }

    // ------------------------------------------------------------------ transforms and rendering

    /** 2×3 affine matrix [a, b, c, d, e, f]: x' = a·x + c·y + e, y' = b·x + d·y + f. */
    private fun mul(m: FloatArray, n: FloatArray) = floatArrayOf(
        m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1],
        m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3],
        m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5])

    private fun rotAbout(px: Float, py: Float, deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
        return floatArrayOf(c, s, -s, c, px - c * px + s * py, py - s * px - c * py)
    }

    /** World transform of every part (canvas coordinates), parents first. */
    fun worldTransforms(rig: CharacterRig, angles: Map<String, Float>): Map<String, FloatArray> {
        val byId = rig.parts.associateBy { it.id }
        val out = HashMap<String, FloatArray>()
        fun world(p: RigPart, depth: Int): FloatArray = out[p.id] ?: run {
            val own = rotAbout(p.pivotX, p.pivotY, angles[p.id] ?: 0f)
            val parent = p.parent?.let { byId[it] }?.takeIf { depth < 32 }
            (if (parent != null) mul(world(parent, depth + 1), own) else own).also { out[p.id] = it }
        }
        rig.parts.forEach { world(it, 0) }
        return out
    }

    /** Ordinary parts are always drawn; a variant part only when its group shows that variant. */
    fun visible(p: RigPart, variants: Map<String, String>) = p.group == null || variants[p.group] == p.variant

    /** Chain of transforms from the root to [p], for canvases with a transform stack. */
    fun chain(rig: CharacterRig, p: RigPart): List<RigPart> {
        val byId = rig.parts.associateBy { it.id }
        val out = ArrayList<RigPart>(); var cur: RigPart? = p; var n = 0
        while (cur != null && n++ < 32) { out += cur; cur = cur.parent?.let { byId[it] } }
        return out.asReversed()
    }

    /**
     * Software rendering of the rig at [scale] (bilinear sampling, premultiplied "over"), independent of the
     * platform. Used for validation, previews and image-sequence export.
     */
    fun render(rig: CharacterRig, parts: Map<String, Pixels>, state: RigState, scale: Float = 1f): Pixels {
        val ow = max(1, (rig.canvasWidth * scale).roundToInt()); val oh = max(1, (rig.canvasHeight * scale).roundToInt())
        val acc = FloatArray(ow * oh * 4)
        val world = worldTransforms(rig, state.angles)
        for (p in rig.parts.sortedBy { it.z }) {
            if (!visible(p, state.variants)) continue
            val src = parts[p.id] ?: continue
            val m = world[p.id]!!.let { w -> floatArrayOf(w[0] * scale, w[1] * scale, w[2] * scale, w[3] * scale, w[4] * scale, w[5] * scale) }
            // part pixel (u, v) sits at canvas (x + u, y + v)
            val full = mul(m, floatArrayOf(1f, 0f, 0f, 1f, p.x.toFloat(), p.y.toFloat()))
            val det = full[0] * full[3] - full[1] * full[2]
            if (abs(det) < 1e-9f) continue
            val ia = full[3] / det; val ib = -full[1] / det; val ic = -full[2] / det; val id = full[0] / det
            val ie = -(ia * full[4] + ic * full[5]); val iff = -(ib * full[4] + id * full[5])
            val xs = floatArrayOf(0f, src.width.toFloat(), 0f, src.width.toFloat()); val ys = floatArrayOf(0f, 0f, src.height.toFloat(), src.height.toFloat())
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (k in 0..3) { val X = full[0] * xs[k] + full[2] * ys[k] + full[4]; val Y = full[1] * xs[k] + full[3] * ys[k] + full[5]; minX = min(minX, X); maxX = max(maxX, X); minY = min(minY, Y); maxY = max(maxY, Y) }
            for (oy in max(0, floor(minY).toInt()) until min(oh, ceil(maxY).toInt() + 1)) for (ox in max(0, floor(minX).toInt()) until min(ow, ceil(maxX).toInt() + 1)) {
                val cx = ox + 0.5f; val cy = oy + 0.5f
                val u = ia * cx + ic * cy + ie - 0.5f; val v = ib * cx + id * cy + iff - 0.5f
                if (u < -0.5f || v < -0.5f || u > src.width - 0.5f || v > src.height - 0.5f) continue
                val x0 = floor(u).toInt(); val y0 = floor(v).toInt(); val fx = u - x0; val fy = v - y0
                var r = 0f; var g = 0f; var b = 0f; var a = 0f
                for (dy in 0..1) for (dx in 0..1) {
                    val sx = x0 + dx; val sy = y0 + dy
                    if (sx < 0 || sy < 0 || sx >= src.width || sy >= src.height) continue
                    val w = (if (dx == 0) 1 - fx else fx) * (if (dy == 0) 1 - fy else fy)
                    val c = src.argb[sy * src.width + sx]; val al = (c ushr 24) / 255f * w
                    r += (c shr 16 and 255) * al; g += (c shr 8 and 255) * al; b += (c and 255) * al; a += al
                }
                if (a <= 0f) continue
                val i = (oy * ow + ox) * 4
                val k = 1 - a
                acc[i] = r + acc[i] * k; acc[i + 1] = g + acc[i + 1] * k; acc[i + 2] = b + acc[i + 2] * k; acc[i + 3] = a + acc[i + 3] * k
            }
        }
        val out = IntArray(ow * oh) { i ->
            val a = acc[i * 4 + 3]
            if (a <= 0.002f) 0 else {
                fun ch(k: Int) = (acc[i * 4 + k] / a).roundToInt().coerceIn(0, 255)
                ((a * 255).roundToInt().coerceIn(0, 255) shl 24) or (ch(0) shl 16) or (ch(1) shl 8) or ch(2)
            }
        }
        return Pixels(ow, oh, out)
    }

    // ------------------------------------------------------------------ validation against the identity

    /**
     * Compares the rest pose with the locked identity image: the silhouettes (intersection over union after both are
     * cropped to the character and scaled to the same height) and the exact palette.
     */
    fun validate(rig: CharacterRig, parts: Map<String, Pixels>, identityImage: Pixels?, palette: List<PaletteColor>): RigValidation {
        val unknown = unrecognised(rig)
        val warnings = ArrayList<RigWarning>()
        if (rig.parts.none { norm(it.name) in roleNames[Role.HEAD]!! }) warnings += RigWarning.NO_HEAD
        if (unknown.isNotEmpty()) warnings += RigWarning.UNRECOGNISED_PARTS
        val restPx = render(rig, parts, rest(rig), scale = min(1f, 1024f / max(rig.canvasWidth, rig.canvasHeight)))
        val pal = PaletteCheck.check(restPx, palette)
        if (pal.any { it.verdict == PaletteVerdict.MISSING }) warnings += RigWarning.PALETTE_COLOUR_MISSING
        var iou: Double? = null
        if (identityImage == null) warnings += RigWarning.NO_IDENTITY
        else if (identityImage.argb.none { (it ushr 24) < 250 }) warnings += RigWarning.IDENTITY_NOT_CUT_OUT
        else {
            iou = silhouetteIoU(restPx, identityImage)
            if (iou < 0.80) warnings += RigWarning.SILHOUETTE_DIFFERS
        }
        return RigValidation(iou?.let { (it * 1000).roundToInt() / 1000.0 }, pal, warnings, unknown)
    }

    internal fun silhouetteIoU(a: Pixels, b: Pixels): Double {
        fun bbox(p: Pixels): IntArray {
            var l = p.width; var t = p.height; var r = -1; var bt = -1
            for (y in 0 until p.height) for (x in 0 until p.width) if ((p.argb[y * p.width + x] ushr 24) > 128) { l = min(l, x); r = max(r, x); t = min(t, y); bt = max(bt, y) }
            return intArrayOf(l, t, r, bt)
        }
        val ba = bbox(a); val bb = bbox(b)
        if (ba[2] < 0 || bb[2] < 0) return 0.0
        val h = 256
        fun mask(p: Pixels, box: IntArray): Triple<Int, Int, BooleanArray> {
            val bw = box[2] - box[0] + 1; val bh = box[3] - box[1] + 1
            val w = max(1, (bw * h.toDouble() / bh).roundToInt())
            val m = BooleanArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val sx = box[0] + ((x + 0.5) * bw / w).toInt().coerceIn(0, bw - 1); val sy = box[1] + ((y + 0.5) * bh / h).toInt().coerceIn(0, bh - 1)
                m[y * w + x] = (p.argb[sy * p.width + sx] ushr 24) > 128
            }
            return Triple(w, h, m)
        }
        val (wa, _, ma) = mask(a, ba); val (wb, _, mb) = mask(b, bb)
        val w = max(wa, wb); val oa = (w - wa) / 2; val ob = (w - wb) / 2
        var inter = 0; var union = 0
        for (y in 0 until h) for (x in 0 until w) {
            val pa = x - oa in 0 until wa && ma[y * wa + x - oa]; val pb = x - ob in 0 until wb && mb[y * wb + x - ob]
            if (pa && pb) inter++; if (pa || pb) union++
        }
        return if (union == 0) 0.0 else inter.toDouble() / union
    }

    // ------------------------------------------------------------------ exports

    /**
     * OpenRaster export (opens in Krita, GIMP, MyPaint): every part as a layer at its canvas position, the merged
     * rest pose, a thumbnail, and the rig itself (`unwritten-rig.json`) so pivots, hierarchy and poses travel along.
     */
    fun writeOra(rig: CharacterRig, partPng: (RigPart) -> ByteArray, encode: (Pixels) -> ByteArray, parts: Map<String, Pixels>, rigJson: String, out: OutputStream) {
        val zip = ZipOutputStream(out)
        val mime = "image/openraster".toByteArray()
        zip.putNextEntry(ZipEntry("mimetype").apply { method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong(); crc = CRC32().apply { update(mime) }.value })
        zip.write(mime); zip.closeEntry()
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val rest = rest(rig)
        val stack = buildString {
            append("<?xml version='1.0' encoding='UTF-8'?>\n<image version=\"0.0.3\" w=\"${rig.canvasWidth}\" h=\"${rig.canvasHeight}\">\n<stack>\n")
            for (p in rig.parts.sortedByDescending { it.z }) {
                val shown = p.group == null || rest.variants[p.group] == p.variant
                val name = if (p.group != null) "${p.group}=${p.variant}" else p.name
                append("<layer name=\"${esc(name)}\" src=\"data/${p.id}.png\" x=\"${p.x}\" y=\"${p.y}\" visibility=\"${if (shown) "visible" else "hidden"}\" opacity=\"1.0\"/>\n")
            }
            append("</stack>\n</image>\n")
        }
        zip.putNextEntry(ZipEntry("stack.xml")); zip.write(stack.toByteArray()); zip.closeEntry()
        for (p in rig.parts) { zip.putNextEntry(ZipEntry("data/${p.id}.png")); zip.write(partPng(p)); zip.closeEntry() }
        val merged = render(rig, parts, rest)
        zip.putNextEntry(ZipEntry("mergedimage.png")); zip.write(encode(merged)); zip.closeEntry()
        val thumb = Resample.downscale(merged, 256)
        zip.putNextEntry(ZipEntry("Thumbnails/thumbnail.png")); zip.write(encode(thumb)); zip.closeEntry()
        zip.putNextEntry(ZipEntry("unwritten-rig.json")); zip.write(rigJson.toByteArray()); zip.closeEntry()
        zip.finish(); out.flush()
    }

    /**
     * A PNG image sequence (ZIP of frame_0001.png …) of [pose] with [expression]: an ease into the pose and back over
     * [seconds], with talking and blinking, at [fps]. Frames are the canvas reduced to at most [maxHeight].
     */
    fun writeSequence(rig: CharacterRig, parts: Map<String, Pixels>, pose: CharacterPose, expression: CharacterExpression, encode: (Pixels) -> ByteArray,
                      out: OutputStream, seconds: Double = 2.0, fps: Int = 24, maxHeight: Int = 1080): Int {
        val target = poseAngles(rig, pose)
        val variants = expressionVariants(rig, expression)
        val scale = min(1f, maxHeight.toFloat() / rig.canvasHeight)
        val n = max(1, (seconds * fps).roundToInt())
        val zip = ZipOutputStream(out)
        for (f in 0 until n) {
            val t = f.toDouble() / fps
            val k = sin(PI * f / max(1, n - 1)).toFloat().let { it * it * (3 - 2 * it) }
            val voice = (0.5 + 0.5 * sin(2 * PI * t * 3.1)).toFloat()
            val state = RigState(target.mapValues { it.value * k }, live(rig, variants, t, voice))
            zip.putNextEntry(ZipEntry("frame_%04d.png".format(f + 1))); zip.write(encode(render(rig, parts, state, scale))); zip.closeEntry()
        }
        zip.finish(); out.flush()
        return n
    }
}
