package studio.unwritten.core

import studio.unwritten.core.character.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.test.*

/** Small glTF builder for analysis tests: JSON pieces plus one binary buffer. */
class TestGltf {
    private val bin = ByteArrayOutputStream()
    val accessors = ArrayList<String>(); val views = ArrayList<String>(); val nodes = ArrayList<String>()
    val meshes = ArrayList<String>(); val materials = ArrayList<String>(); val images = ArrayList<String>(); val textures = ArrayList<String>()
    val skins = ArrayList<String>(); val animations = ArrayList<String>()
    var extensions = ""; var extensionsUsed = listOf<String>(); var extensionsRequired = listOf<String>(); var sceneNodes = listOf(0)

    private fun view(bytes: ByteArray): Int {
        while (bin.size() % 4 != 0) bin.write(0)
        views += """{"buffer":0,"byteOffset":${bin.size()},"byteLength":${bytes.size}}"""; bin.write(bytes); return views.size - 1
    }
    fun floats(type: String, comps: Int, vararg v: Float, minMax: Boolean = false): Int {
        val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN); v.forEach { bb.putFloat(it) }
        val n = v.size / comps
        val mm = if (!minMax) "" else {
            val mn = (0 until comps).map { c -> (0 until n).minOf { v[it * comps + c] } }; val mx = (0 until comps).map { c -> (0 until n).maxOf { v[it * comps + c] } }
            ""","min":$mn,"max":$mx"""
        }
        accessors += """{"bufferView":${view(bb.array())},"componentType":5126,"count":$n,"type":"$type"$mm}"""; return accessors.size - 1
    }
    fun triangle(scale: Float = 1f, normals: Boolean = true, targets: Int = 0, targetNames: List<String> = emptyList(), material: Int? = null, height: Float = 1f): Int {
        val pos = floats("VEC3", 3, 0f, 0f, 0f, 1f * scale, 0f, 0f, 0f, height * scale, 0f, minMax = true)
        val nrm = if (normals) ""","NORMAL":${floats("VEC3", 3, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f)}""" else ""
        val tg = if (targets == 0) "" else ""","targets":[${(0 until targets).joinToString(",") { """{"POSITION":${floats("VEC3", 3, 0f, 0.1f, 0f, 0f, 0.1f, 0f, 0f, 0.1f, 0f, minMax = true)}}""" }}]"""
        val mat = material?.let { ""","material":$it""" } ?: ""
        val ex = if (targetNames.isEmpty()) "" else ""","extras":{"targetNames":[${targetNames.joinToString(",") { "\"$it\"" }}]}"""
        meshes += """{"primitives":[{"attributes":{"POSITION":$pos$nrm}$tg$mat}]$ex}"""; return meshes.size - 1
    }
    fun png(w: Int, h: Int): Int {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        images += """{"bufferView":${view(ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray())},"mimeType":"image/png"}"""
        textures += """{"source":${images.size - 1}}"""; return textures.size - 1
    }
    fun node(json: String): Int { nodes += json; return nodes.size - 1 }

    fun glb(): ByteArray {
        fun list(k: String, l: List<String>) = if (l.isEmpty()) "" else ""","$k":[${l.joinToString(",")}]"""
        fun strs(k: String, l: List<String>) = if (l.isEmpty()) "" else ""","$k":[${l.joinToString(",") { "\"$it\"" }}]"""
        while (bin.size() % 4 != 0) bin.write(0)
        val b = bin.toByteArray()
        var json = """{"asset":{"version":"2.0"},"buffers":[{"byteLength":${b.size}}]""" + list("bufferViews", views) + list("accessors", accessors) +
            list("meshes", meshes) + list("nodes", nodes) + list("materials", materials) + list("images", images) + list("textures", textures) +
            list("skins", skins) + list("animations", animations) + strs("extensionsUsed", extensionsUsed) + strs("extensionsRequired", extensionsRequired) +
            (if (extensions.isEmpty()) "" else ""","extensions":$extensions""") + ""","scenes":[{"nodes":$sceneNodes}],"scene":0}"""
        while (json.length % 4 != 0) json += " "
        val total = 12 + 8 + json.length + 8 + b.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67); putInt(2); putInt(total); putInt(json.length); putInt(0x4E4F534A); put(json.toByteArray())
            putInt(b.size); putInt(0x004E4942); put(b)
        }.array()
    }
}

class ModelAnalysisTest {
    private val mixamo = listOf("Hips", "Spine", "Neck", "Head", "LeftArm", "LeftForeArm", "LeftHand", "RightArm", "RightForeArm", "RightHand",
        "LeftUpLeg", "LeftLeg", "LeftFoot", "RightUpLeg", "RightLeg", "RightFoot").map { "mixamorig:$it" }

    @Test fun riggedAnimatedPbrCharacterIsFullyDescribed() {
        val g = TestGltf()
        val base = g.png(1024, 512); val normal = g.png(256, 256)
        g.materials += """{"name":"Suit","pbrMetallicRoughness":{"baseColorFactor":[0.1,0.1,0.1,1],"baseColorTexture":{"index":$base},"metallicFactor":0.0,"roughnessFactor":0.6},"normalTexture":{"index":$normal}}"""
        // the mesh is modelled in centimetres (180 high) under a 0.01 scale root: 1.8 m tall
        val mesh = g.triangle(scale = 100f, height = 1.8f, targets = 2, targetNames = listOf("blink", "smile"), material = 0)
        val jointIdx = mixamo.indices.map { it + 2 }
        g.node("""{"name":"Armature","scale":[0.01,0.01,0.01],"children":[1,${jointIdx.joinToString(",")}]}""")
        g.node("""{"name":"Body","mesh":$mesh,"skin":0}""")
        mixamo.forEach { g.node("""{"name":"$it"}""") }
        g.skins += """{"joints":$jointIdx}"""
        val times = g.floats("SCALAR", 1, 0f, 1f, 2f, minMax = true)
        val rot = g.floats("VEC4", 4, 0f, 0f, 0f, 1f, 0f, 0.38f, 0f, 0.92f, 0f, 0f, 0f, 1f)
        val w = g.floats("SCALAR", 1, 0f, 0f, 1f, 0f, 0f, 0f)
        g.animations += """{"name":"Wave","samplers":[{"input":$times,"output":$rot},{"input":$times,"output":$w}],"channels":[{"sampler":0,"target":{"node":6,"path":"rotation"}},{"sampler":0,"target":{"node":9,"path":"rotation"}},{"sampler":1,"target":{"node":1,"path":"weights"}}]}"""
        val a = ModelAnalyzer.analyze(g.glb())
        assertEquals(1, a.triangles); assertEquals(3, a.vertices)
        assertEquals(RigKind.MIXAMO_HUMANOID, a.rig)
        assertEquals(ModelAnalyzer.HUMANOID_CORE, a.humanoidBones, "every core humanoid bone recognised")
        assertEquals(16, a.joints); assertEquals(1, a.skins)
        assertEquals(2, a.morphTargets); assertEquals(listOf("blink", "smile"), a.morphTargetNames)
        assertEquals(listOf(AnimationSummary("Wave", 3, 2f, 1)), a.animations)
        assertEquals(1.8f, a.height, 0.001f, "node scale applied: ${a.boundsMin}..${a.boundsMax}")
        val m = a.materials.single()
        assertTrue(m.baseColorTexture && m.normalTexture && !m.metallicRoughnessTexture && !m.unlit)
        assertEquals(0.6f, m.roughnessFactor); assertEquals(listOf(0.1f, 0.1f, 0.1f, 1f), m.baseColorFactor)
        assertEquals(listOf(1024 to 512, 256 to 256), a.textures.map { it.width to it.height })
        assertEquals(listOf(listOf("baseColor"), listOf("normal")), a.textures.map { it.usedAs })
        assertEquals(emptyList(), a.warnings)
    }

    @Test fun staticMeshesGetProductionWarnings() {
        val g = TestGltf()
        g.node("""{"mesh":${g.triangle(scale = 0.01f, normals = false)}}""")
        g.extensionsUsed = listOf("ACME_magic"); g.extensionsRequired = listOf("ACME_magic")
        val a = ModelAnalyzer.analyze(g.glb())
        assertEquals(RigKind.NONE, a.rig)
        assertEquals(listOf(ModelWarning.NOT_RIGGED, ModelWarning.NO_ANIMATIONS, ModelWarning.MISSING_NORMALS, ModelWarning.NO_MATERIALS,
            ModelWarning.SCALE_TINY, ModelWarning.UNSUPPORTED_EXTENSION), a.warnings)
        assertEquals(listOf("ACME_magic"), a.unsupportedRequired)
        val huge = TestGltf().apply { node("""{"mesh":${triangle(scale = 400f)}}""") }
        assertTrue(ModelWarning.SCALE_HUGE in ModelAnalyzer.analyze(huge.glb()).warnings)
    }

    @Test fun vrmAndGenericSkeletons() {
        val g = TestGltf()
        g.node("""{"mesh":${g.triangle(height = 1.6f)},"skin":0}"""); g.node("""{"name":"J_Bip_C_Hips"}"""); g.node("""{"name":"J_Bip_C_Head"}""")
        g.skins += """{"joints":[1,2]}"""
        g.sceneNodes = listOf(0, 1, 2)
        g.extensionsUsed = listOf("VRMC_vrm")
        g.extensions = """{"VRMC_vrm":{"specVersion":"1.0","humanoid":{"humanBones":{"hips":{"node":1},"head":{"node":2},"spine":{"node":1}}}}}"""
        val a = ModelAnalyzer.analyze(g.glb())
        assertEquals(RigKind.VRM_HUMANOID, a.rig); assertEquals(listOf("hips", "spine", "head"), a.humanoidBones)
        val generic = TestGltf().apply { node("""{"mesh":${triangle()},"skin":0}"""); node("""{"name":"tail_01"}"""); skins += """{"joints":[1]}"""; sceneNodes = listOf(0, 1) }
        val b = ModelAnalyzer.analyze(generic.glb())
        assertEquals(RigKind.GENERIC, b.rig); assertTrue(ModelWarning.NOT_HUMANOID in b.warnings)
    }

    @Test fun humanoidBoneNamesFromCommonTools() {
        val rigify = listOf("DEF-hips", "DEF-spine", "DEF-neck", "DEF-head", "DEF-upper_arm.L", "DEF-forearm.L", "DEF-hand.L", "DEF-upper_arm.R", "DEF-forearm.R", "DEF-hand.R",
            "DEF-thigh.L", "DEF-shin.L", "DEF-foot.L", "DEF-thigh.R", "DEF-shin.R", "DEF-foot.R")
        val unreal = listOf("pelvis", "spine_01", "neck_01", "head", "upperarm_l", "lowerarm_l", "hand_l", "upperarm_r", "lowerarm_r", "hand_r",
            "thigh_l", "calf_l", "foot_l", "thigh_r", "calf_r", "foot_r")
        val unity = listOf("Hips", "Spine", "Neck", "Head", "LeftUpperArm", "LeftLowerArm", "LeftHand", "RightUpperArm", "RightLowerArm", "RightHand",
            "LeftUpperLeg", "LeftLowerLeg", "LeftFoot", "RightUpperLeg", "RightLowerLeg", "RightFoot")
        for (names in listOf(rigify, unreal, unity, mixamo)) assertEquals(ModelAnalyzer.HUMANOID_CORE.toSet(), ModelAnalyzer.humanoidFromNames(names), "$names")
        assertEquals(emptySet(), ModelAnalyzer.humanoidFromNames(listOf("tail_01", "wing_l_tip", "Bone.001")))
    }

    @Test fun generatedReconstructionsAnalyse() {
        // the app's own image-to-3D output: unlit, textured, not rigged
        val front = Pixels(120, 240, IntArray(120 * 240) { i -> val x = i % 120; val y = i / 120; if (x in 30..90 && y in 20..220) 0xFFD4A537.toInt() else 0xFF2A6FDB.toInt() })
        val r = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to front), resolution = 60) { p ->
            val img = BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB); img.setRGB(0, 0, p.width, p.height, p.argb, 0, p.width)
            ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        }
        val a = ModelAnalyzer.analyze(r.glb)
        assertTrue(a.triangles > 100); assertTrue(a.materials.all { it.unlit })
        assertEquals(RigKind.NONE, a.rig)
        assertTrue(a.textures.isNotEmpty() && a.textures.all { it.width > 0 })
    }

    @Test fun pictureWarningsForImageTo3D() {
        val l = CharacterLibrary(java.nio.file.Files.createTempDirectory("m3d").toFile(), TestImages(), TestPixels())
        var c = l.create("3D", CharacterKind.THREE_D)
        // a figure cut off by the bottom edge of the picture
        val img = BufferedImage(200, 300, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 300) for (x in 0 until 200) img.setRGB(x, y, if (x in 60..140 && y > 40) 0xD81B8C else 0x2A6FDB)
        val bytes = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        c = l.addModelInput(c.id, bytes.inputStream(), "cropped.png", TurnaroundView.FRONT)
        assertTrue(CutoutWarning.TOUCHES_EDGE in c.modelInputs.single().warnings, "${c.modelInputs.single().warnings}")
        c = l.addModelInput(c.id, characterPng().inputStream(), "clean.png", TurnaroundView.SIDE)
        assertFalse(CutoutWarning.TOUCHES_EDGE in c.modelInputs.last().warnings)
    }
}
