package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** A material's physically based channels, as authored in the file. */
@Serializable
data class MaterialSummary(
    val name: String,
    val unlit: Boolean,
    /** Linear RGBA multiplier of the base colour. */
    val baseColorFactor: List<Float>,
    val baseColorTexture: Boolean,
    val metallicFactor: Float,
    val roughnessFactor: Float,
    val metallicRoughnessTexture: Boolean,
    val normalTexture: Boolean,
    val occlusionTexture: Boolean,
    val emissiveTexture: Boolean,
    val alphaMode: String,
    val doubleSided: Boolean,
)

/** One texture image: size read from its PNG or JPEG header, and how materials use it. */
@Serializable
data class TextureSummary(
    val image: Int, val mimeType: String, val width: Int, val height: Int,
    /** baseColor and emissive are sRGB colour; normal, metallicRoughness and occlusion are linear data. */
    val usedAs: List<String>,
)

@Serializable
data class AnimationSummary(val name: String, val channels: Int, val durationSeconds: Float, val morphChannels: Int)

@Serializable
enum class RigKind {
    /** No skin: the model cannot be posed or animated by bones. */
    NONE,
    /** VRM humanoid: bones are mapped by the file itself. */
    VRM_HUMANOID,
    /** Mixamo skeleton (mixamorig:* names), humanoid. */
    MIXAMO_HUMANOID,
    /** Humanoid bones recognised by their names (Blender Rigify/metarig, Unity, Unreal style). */
    HUMANOID_BY_NAMES,
    /** A skeleton that is not recognisably humanoid. */
    GENERIC,
}

@Serializable
enum class ModelWarning {
    NOT_RIGGED,
    NOT_HUMANOID,
    NO_ANIMATIONS,
    MISSING_NORMALS,
    NO_MATERIALS,
    VERY_HIGH_POLY,
    LARGE_TEXTURE,
    MANY_MATERIALS,
    SCALE_TINY,
    SCALE_HUGE,
    UNSUPPORTED_EXTENSION,
    TEXTURE_UNREADABLE,
}

/**
 * Production review of a glTF 2.0 model: geometry, materials and their PBR channels, textures, skeleton and humanoid
 * mapping, morph targets (blend shapes), animations, real-world size and warnings. Read-only: the file is never changed.
 */
@Serializable
data class ModelAnalysis(
    val triangles: Long,
    val vertices: Long,
    val primitives: Int,
    val materials: List<MaterialSummary>,
    val textures: List<TextureSummary>,
    val skins: Int,
    val joints: Int,
    val rig: RigKind,
    /** Core humanoid bones found (of [HUMANOID_CORE]); empty unless the rig is humanoid or nearly so. */
    val humanoidBones: List<String>,
    val morphTargets: Int,
    val morphTargetNames: List<String>,
    val animations: List<AnimationSummary>,
    /** World-space bounds (metres, glTF units) of the default scene, node transforms applied. */
    val boundsMin: List<Float>,
    val boundsMax: List<Float>,
    val extensionsUsed: List<String>,
    val unsupportedRequired: List<String>,
    val warnings: List<ModelWarning>,
) {
    val height get() = boundsMax[1] - boundsMin[1]
    val width get() = boundsMax[0] - boundsMin[0]
    val depth get() = boundsMax[2] - boundsMin[2]
}

object ModelAnalyzer {
    /** Bones a humanoid needs for body animation (VRM required bones, minus the optional chest). */
    val HUMANOID_CORE = listOf(
        "hips", "spine", "neck", "head",
        "leftUpperArm", "leftLowerArm", "leftHand", "rightUpperArm", "rightLowerArm", "rightHand",
        "leftUpperLeg", "leftLowerLeg", "leftFoot", "rightUpperLeg", "rightLowerLeg", "rightFoot",
    )
    /** Extensions the in-app viewer (Filament gltfio 1.56) can load. */
    val SUPPORTED_EXTENSIONS = setOf(
        "KHR_materials_unlit", "KHR_texture_transform", "KHR_materials_emissive_strength", "KHR_materials_clearcoat",
        "KHR_materials_sheen", "KHR_materials_transmission", "KHR_materials_volume", "KHR_materials_ior",
        "KHR_materials_specular", "KHR_materials_pbrSpecularGlossiness", "KHR_mesh_quantization", "KHR_draco_mesh_compression",
        "KHR_lights_punctual", "KHR_texture_basisu", "KHR_materials_variants", "EXT_meshopt_compression",
        "VRM", "VRMC_vrm", "VRMC_springBone", "VRMC_materials_mtoon", "VRMC_node_constraint",
    )
    const val HIGH_POLY = 1_500_000L
    const val LARGE_TEXTURE = 4096

    private class Gltf(val root: JsonObject, val bin: ByteBuffer?)

    private fun load(bytes: ByteArray): Gltf {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size >= 20 && bb.getInt(0) == 0x46546C67) {
            val jsonLen = bb.getInt(12)
            val json = String(bytes, 20, jsonLen, Charsets.UTF_8)
            var off = 20 + jsonLen
            var bin: ByteBuffer? = null
            if (off + 8 <= bytes.size) {
                val len = bb.getInt(off); val type = bb.getInt(off + 4)
                if (type == 0x004E4942 && off + 8 + len <= bytes.size) bin = ByteBuffer.wrap(bytes, off + 8, len).slice().order(ByteOrder.LITTLE_ENDIAN)
            }
            return Gltf(Json.parseToJsonElement(json).jsonObject, bin)
        }
        return Gltf(Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject, null)
    }

    fun analyze(file: File): ModelAnalysis = analyze(file.readBytes())

    fun analyze(bytes: ByteArray): ModelAnalysis {
        val g = load(bytes)
        val r = g.root
        fun arr(k: String) = r[k]?.jsonArray.orEmpty()
        val accessors = arr("accessors"); val meshes = arr("meshes"); val nodes = arr("nodes")
        fun JsonElement?.int() = (this as? JsonPrimitive)?.intOrNull
        fun JsonElement?.float() = (this as? JsonPrimitive)?.floatOrNull
        fun JsonObject.obj(k: String) = this[k] as? JsonObject
        fun count(acc: Int?) = acc?.let { accessors.getOrNull(it)?.jsonObject?.get("count").int() } ?: 0

        // geometry
        var tris = 0L; var verts = 0L; var prims = 0; var missingNormals = false; var morphs = 0
        val morphNames = LinkedHashSet<String>()
        for (m in meshes) {
            val mo = m.jsonObject
            mo.obj("extras")?.get("targetNames")?.jsonArray?.forEach { (it as? JsonPrimitive)?.contentOrNull?.let { n -> morphNames += n } }
            for (p in mo["primitives"]?.jsonArray.orEmpty()) {
                val po = p.jsonObject; prims++
                val attrs = po.obj("attributes") ?: continue
                val n = count(attrs["POSITION"].int())
                verts += n
                if (attrs["NORMAL"] == null) missingNormals = true
                val idx = po["indices"].int()
                val elems = if (idx != null) count(idx) else n
                tris += when (po["mode"].int() ?: 4) { 4 -> elems / 3; 5, 6 -> max(0, elems - 2); else -> 0 }.toLong()
                morphs = max(morphs, po["targets"]?.jsonArray?.size ?: 0)
            }
        }

        // materials and how each texture is used
        val usage = HashMap<Int, MutableSet<String>>()
        val textureImage = arr("textures").map { t -> t.jsonObject["source"].int() ?: t.jsonObject.obj("extensions")?.values?.firstNotNullOfOrNull { (it as? JsonObject)?.get("source").int() } }
        fun useTex(info: JsonObject?, as_: String): Boolean {
            val ti = info?.get("index").int() ?: return false
            textureImage.getOrNull(ti)?.let { usage.getOrPut(it) { LinkedHashSet() } += as_ }
            return true
        }
        val materials = arr("materials").mapIndexed { i, m ->
            val mo = m.jsonObject; val pbr = mo.obj("pbrMetallicRoughness")
            MaterialSummary(
                name = (mo["name"] as? JsonPrimitive)?.contentOrNull ?: "material $i",
                unlit = mo.obj("extensions")?.containsKey("KHR_materials_unlit") == true,
                baseColorFactor = pbr?.get("baseColorFactor")?.jsonArray?.mapNotNull { it.float() } ?: listOf(1f, 1f, 1f, 1f),
                baseColorTexture = useTex(pbr?.obj("baseColorTexture"), "baseColor"),
                metallicFactor = pbr?.get("metallicFactor").float() ?: 1f,
                roughnessFactor = pbr?.get("roughnessFactor").float() ?: 1f,
                metallicRoughnessTexture = useTex(pbr?.obj("metallicRoughnessTexture"), "metallicRoughness"),
                normalTexture = useTex(mo.obj("normalTexture"), "normal"),
                occlusionTexture = useTex(mo.obj("occlusionTexture"), "occlusion"),
                emissiveTexture = useTex(mo.obj("emissiveTexture"), "emissive"),
                alphaMode = (mo["alphaMode"] as? JsonPrimitive)?.contentOrNull ?: "OPAQUE",
                doubleSided = (mo["doubleSided"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
        var unreadable = false
        val views = arr("bufferViews")
        val textures = arr("images").mapIndexed { i, im ->
            val io = im.jsonObject
            val data: ByteArray? = runCatching {
                val bv = io["bufferView"].int()
                val uri = (io["uri"] as? JsonPrimitive)?.contentOrNull
                when {
                    bv != null && g.bin != null -> {
                        val v = views[bv].jsonObject
                        val off = v["byteOffset"].int() ?: 0; val len = min(v["byteLength"].int() ?: 0, 64 * 1024)
                        ByteArray(len).also { b -> g.bin.duplicate().apply { position(off) }.get(b) }
                    }
                    uri != null && uri.startsWith("data:") -> java.util.Base64.getDecoder().decode(uri.substringAfter(","))
                    else -> null
                }
            }.getOrNull()
            val size = data?.let { imageSize(it) }
            if (size == null) unreadable = true
            val mime = (io["mimeType"] as? JsonPrimitive)?.contentOrNull ?: data?.let { if (it.size > 3 && it[0] == 0x89.toByte()) "image/png" else if (it.size > 2 && it[0] == 0xFF.toByte()) "image/jpeg" else null } ?: "unknown"
            TextureSummary(i, mime, size?.first ?: 0, size?.second ?: 0, usage[i]?.toList().orEmpty())
        }

        // skeleton and humanoid mapping
        val skins = arr("skins")
        val jointNodes = skins.flatMap { s -> s.jsonObject["joints"]?.jsonArray.orEmpty().mapNotNull { it.int() } }.toSet()
        val ext = r.obj("extensions")
        val vrmBones: Set<String> = buildSet {
            ext?.obj("VRM")?.obj("humanoid")?.get("humanBones")?.jsonArray?.forEach { b -> (b.jsonObject["bone"] as? JsonPrimitive)?.contentOrNull?.let { add(it) } }
            ext?.obj("VRMC_vrm")?.obj("humanoid")?.obj("humanBones")?.keys?.let { addAll(it) }
        }
        val names = jointNodes.mapNotNull { nodes.getOrNull(it)?.jsonObject?.get("name")?.let { n -> (n as? JsonPrimitive)?.contentOrNull } }
        val byName = humanoidFromNames(names)
        val rig = when {
            skins.isEmpty() -> RigKind.NONE
            vrmBones.isNotEmpty() -> RigKind.VRM_HUMANOID
            names.any { it.startsWith("mixamorig") } && byName.size >= 12 -> RigKind.MIXAMO_HUMANOID
            byName.size >= 12 -> RigKind.HUMANOID_BY_NAMES
            else -> RigKind.GENERIC
        }
        val humanoid = when (rig) {
            RigKind.VRM_HUMANOID -> HUMANOID_CORE.filter { it in vrmBones }
            RigKind.NONE -> emptyList()
            else -> HUMANOID_CORE.filter { it in byName }
        }

        // animations
        val animations = arr("animations").mapIndexed { i, a ->
            val ao = a.jsonObject
            val samplers = ao["samplers"]?.jsonArray.orEmpty()
            val duration = samplers.maxOfOrNull { s -> s.jsonObject["input"].int()?.let { accessors.getOrNull(it)?.jsonObject?.get("max")?.jsonArray?.firstOrNull().float() } ?: 0f } ?: 0f
            val channels = ao["channels"]?.jsonArray.orEmpty()
            AnimationSummary((ao["name"] as? JsonPrimitive)?.contentOrNull ?: "animation ${i + 1}", channels.size, duration,
                channels.count { (it.jsonObject.obj("target")?.get("path") as? JsonPrimitive)?.contentOrNull == "weights" })
        }

        // world bounds of the default scene
        val lo = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE); val hi = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        fun visit(ni: Int, parent: FloatArray, depth: Int) {
            if (depth > 64) return
            val n = nodes.getOrNull(ni)?.jsonObject ?: return
            val m = mul(parent, local(n))
            n["mesh"].int()?.let { mi ->
                for (p in meshes.getOrNull(mi)?.jsonObject?.get("primitives")?.jsonArray.orEmpty()) {
                    val pa = p.jsonObject.obj("attributes")?.get("POSITION").int() ?: continue
                    val acc = accessors.getOrNull(pa)?.jsonObject ?: continue
                    val mn = acc["min"]?.jsonArray?.mapNotNull { it.float() } ?: continue
                    val mx = acc["max"]?.jsonArray?.mapNotNull { it.float() } ?: continue
                    if (mn.size < 3 || mx.size < 3) continue
                    for (c in 0 until 8) {
                        val x = if (c and 1 == 0) mn[0] else mx[0]; val y = if (c and 2 == 0) mn[1] else mx[1]; val z = if (c and 4 == 0) mn[2] else mx[2]
                        val w = floatArrayOf(m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[2] * x + m[6] * y + m[10] * z + m[14])
                        for (k in 0..2) { lo[k] = min(lo[k], w[k]); hi[k] = max(hi[k], w[k]) }
                    }
                }
            }
            n["children"]?.jsonArray?.forEach { c -> c.int()?.let { visit(it, m, depth + 1) } }
        }
        val scenes = arr("scenes")
        val sceneRoots = scenes.getOrNull(r["scene"].int() ?: 0)?.jsonObject?.get("nodes")?.jsonArray?.mapNotNull { it.int() }
            ?: nodes.indices.filter { i -> nodes.none { n -> n.jsonObject["children"]?.jsonArray?.any { it.int() == i } == true } }
        sceneRoots.forEach { visit(it, IDENTITY, 0) }
        if (lo[0] == Float.MAX_VALUE) { lo.fill(0f); hi.fill(0f) }

        val used = r["extensionsUsed"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val unsupported = r["extensionsRequired"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty().filter { it !in SUPPORTED_EXTENSIONS }
        val height = hi[1] - lo[1]; val extent = max(height, max(hi[0] - lo[0], hi[2] - lo[2]))
        val warnings = buildList {
            if (rig == RigKind.NONE) add(ModelWarning.NOT_RIGGED)
            if (rig == RigKind.GENERIC) add(ModelWarning.NOT_HUMANOID)
            if (animations.isEmpty()) add(ModelWarning.NO_ANIMATIONS)
            if (missingNormals) add(ModelWarning.MISSING_NORMALS)
            if (materials.isEmpty()) add(ModelWarning.NO_MATERIALS)
            if (tris > HIGH_POLY) add(ModelWarning.VERY_HIGH_POLY)
            if (textures.any { max(it.width, it.height) > LARGE_TEXTURE }) add(ModelWarning.LARGE_TEXTURE)
            if (materials.size > 32) add(ModelWarning.MANY_MATERIALS)
            if (extent in 1e-9f..0.05f) add(ModelWarning.SCALE_TINY)
            if (extent > 50f) add(ModelWarning.SCALE_HUGE)
            if (unsupported.isNotEmpty()) add(ModelWarning.UNSUPPORTED_EXTENSION)
            if (unreadable) add(ModelWarning.TEXTURE_UNREADABLE)
        }
        return ModelAnalysis(tris, verts, prims, materials, textures, skins.size, jointNodes.size, rig, humanoid, morphs, morphNames.toList(),
            animations, lo.map { round3(it) }, hi.map { round3(it) }, used, unsupported, warnings)
    }

    private fun round3(f: Float) = ((f * 1000.0).roundToLong() / 1000.0).toFloat()

    /** Width and height from a PNG or JPEG header; null if neither. */
    internal fun imageSize(b: ByteArray): Pair<Int, Int>? {
        fun u8(i: Int) = b[i].toInt() and 255
        if (b.size >= 24 && u8(0) == 0x89 && b[1] == 'P'.code.toByte()) {
            fun be(i: Int) = (u8(i) shl 24) or (u8(i + 1) shl 16) or (u8(i + 2) shl 8) or u8(i + 3)
            return be(16) to be(20)
        }
        if (b.size >= 4 && u8(0) == 0xFF && u8(1) == 0xD8) {
            var i = 2
            while (i + 9 < b.size) {
                if (u8(i) != 0xFF) { i++; continue }
                val marker = u8(i + 1)
                if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) { i += 2; continue }
                val len = (u8(i + 2) shl 8) or u8(i + 3)
                if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC)
                    return ((u8(i + 7) shl 8) or u8(i + 8)) to ((u8(i + 5) shl 8) or u8(i + 6))
                i += 2 + len
            }
        }
        return null
    }

    /** Humanoid core bones recognised from joint names (Mixamo, Rigify/metarig, Unity, Unreal and common variants). */
    internal fun humanoidFromNames(names: List<String>): Set<String> {
        val centre = mapOf(
            "hips" to setOf("hips", "hip", "pelvis", "root_hips"),
            "spine" to setOf("spine", "spine0", "spine1", "spine01", "spine001", "abdomen"),
            "neck" to setOf("neck", "neck0", "neck1", "neck01"),
            "head" to setOf("head"),
        )
        val sided = mapOf(
            "UpperArm" to setOf("arm", "upperarm", "uparm"),
            "LowerArm" to setOf("forearm", "lowerarm", "loarm"),
            "Hand" to setOf("hand", "wrist"),
            "UpperLeg" to setOf("upleg", "upperleg", "thigh"),
            "LowerLeg" to setOf("leg", "lowerleg", "shin", "calf"),
            "Foot" to setOf("foot", "ankle"),
        )
        val prefixes = Regex("^(mixamorig|bip001|bip01|def|org|valvebiped)+")
        val found = HashSet<String>()
        for (raw in names) {
            val n = raw.substringAfterLast(':').lowercase().replace(Regex("[^a-z0-9]"), "").replace(prefixes, "")
            centre.forEach { (bone, set) -> if (n in set) found += bone }
            for (side in listOf("left", "right", "l", "r")) {
                val p = if (side.startsWith("l")) "left" else "right"
                for (part in listOf(n.removePrefix(side).takeIf { n.startsWith(side) }, n.removeSuffix(side).takeIf { n.endsWith(side) }))
                    if (part != null) sided.forEach { (bone, set) -> if (part in set) found += p + bone }
            }
        }
        return found
    }

    private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /** Column-major local matrix of a node (matrix, or translation · rotation · scale). */
    private fun local(n: JsonObject): FloatArray {
        n["matrix"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull }?.takeIf { it.size == 16 }?.let { return it.toFloatArray() }
        val t = n["translation"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull } ?: listOf(0f, 0f, 0f)
        val q = n["rotation"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull } ?: listOf(0f, 0f, 0f, 1f)
        val s = n["scale"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull } ?: listOf(1f, 1f, 1f)
        val (x, y, z, w) = q
        val r = floatArrayOf(
            1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w), 0f,
            2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w), 0f,
            2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y), 0f,
            0f, 0f, 0f, 1f,
        )
        for (c in 0..2) for (k in 0..2) r[c * 4 + k] *= s[c]
        r[12] = t[0]; r[13] = t[1]; r[14] = t[2]
        return r
    }

    private fun mul(a: FloatArray, b: FloatArray) = FloatArray(16) { i -> val c = i / 4; val rr = i % 4; (0..3).sumOf { k -> (a[k * 4 + rr] * b[c * 4 + k]).toDouble() }.toFloat() }
}
