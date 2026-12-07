package studio.unwritten.core

import kotlinx.serialization.json.*
import studio.unwritten.core.character.*
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.*

/**
 * Independent reader for a binary glTF file. It does not share code with [GlbWriter], so the checks below verify the
 * file as any glTF loader would see it: chunk layout, buffer views, accessors, embedded images and materials.
 */
class GlbReader(bytes: ByteArray) {
    val json: JsonObject
    val bin: ByteArray

    init {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bb.getInt(0) == 0x46546C67) { "magic" }
        require(bb.getInt(4) == 2) { "version" }
        require(bb.getInt(8) == bytes.size) { "length" }
        val jl = bb.getInt(12); require(bb.getInt(16) == 0x4E4F534A) { "JSON chunk" }
        require(jl % 4 == 0) { "JSON chunk is 4-byte aligned" }
        json = Json.parseToJsonElement(String(bytes, 20, jl, Charsets.UTF_8)).jsonObject
        val bo = 20 + jl
        val bl = bb.getInt(bo); require(bb.getInt(bo + 4) == 0x004E4942) { "BIN chunk" }
        require(bo + 8 + bl == bytes.size) { "BIN chunk fills the file" }
        bin = bytes.copyOfRange(bo + 8, bo + 8 + bl)
        require(arr("buffers")[0].jsonObject["byteLength"]!!.jsonPrimitive.int <= bl) { "buffer fits in BIN" }
    }

    fun arr(k: String): List<JsonObject> = json[k]?.jsonArray?.map { it.jsonObject }.orEmpty()
    private fun JsonObject.int(k: String) = this[k]?.jsonPrimitive?.int

    fun viewBytes(i: Int): ByteArray {
        val v = arr("bufferViews")[i]; val off = v.int("byteOffset") ?: 0; val len = v.int("byteLength")!!
        require(off + len <= bin.size) { "bufferView $i is inside the buffer" }
        return bin.copyOfRange(off, off + len)
    }

    private fun accessorBuffer(i: Int): Pair<ByteBuffer, JsonObject> {
        val a = arr("accessors")[i]
        val comps = when (a["type"]!!.jsonPrimitive.content) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; else -> error("type") }
        val b = ByteBuffer.wrap(viewBytes(a.int("bufferView")!!)).order(ByteOrder.LITTLE_ENDIAN)
        require(b.capacity() >= (a.int("byteOffset") ?: 0) + a.int("count")!! * comps * 4) { "accessor $i fits its view" }
        return b to a
    }

    fun floats(i: Int): FloatArray { val (b, a) = accessorBuffer(i); require(a.int("componentType") == 5126); val n = b.capacity() / 4; return FloatArray(n) { b.getFloat(it * 4) } }
    fun ints(i: Int): IntArray { val (b, a) = accessorBuffer(i); require(a.int("componentType") == 5125); return IntArray(a.int("count")!!) { b.getInt(it * 4) } }

    fun image(i: Int): BufferedImage {
        val img = arr("images")[i]
        assertEquals("image/png", img["mimeType"]?.jsonPrimitive?.content)
        return ImageIO.read(ByteArrayInputStream(viewBytes(img.int("bufferView")!!))) ?: error("image $i does not decode")
    }

    /** The texture image a primitive's material samples as base colour, or null for a plain colour. */
    fun baseColorImage(prim: JsonObject): BufferedImage? {
        val m = arr("materials")[prim.int("material")!!]
        val t = m["pbrMetallicRoughness"]?.jsonObject?.get("baseColorTexture")?.jsonObject?.int("index") ?: return null
        return image(arr("textures")[t].int("source")!!)
    }
}

class GlbColourTest {
    private val io = TestPixels()
    private val png: (Pixels) -> ByteArray = { p -> val f = File.createTempFile("tex", ".png"); io.writePng(p, f); f.readBytes().also { f.delete() } }

    private val gold = 0xFFD4AF37.toInt()   // (212, 175, 55)
    private val suit = 0xFF1A1A1A.toInt()   // (26, 26, 26)

    /** The test figure: a gold torso and black legs on a light backdrop (the guidance for 3D references). */
    private fun view(widthScale: Double): Pixels {
        val w = 240; val h = 480
        val px = figure(w, h, gold, widthScale)
        for (y in (h * 0.62).toInt() until h) for (x in 0 until w) if (px[y * w + x] == gold) px[y * w + x] = suit
        return Pixels(w, h, px)
    }

    private fun near(argb: Int, want: Int, tol: Int = 12): Boolean =
        (0..2).all { s -> abs(((argb shr (s * 8)) and 255) - ((want shr (s * 8)) and 255)) <= tol }

    @Test fun generatedModelIsAValidGlbWithUnlitSrgbTextures() {
        val r = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to view(1.0), TurnaroundView.SIDE to view(0.45), TurnaroundView.BACK to view(1.0)), resolution = 96, encodePng = png)
        val g = GlbReader(r.glb)
        assertTrue("KHR_materials_unlit" in g.json["extensionsUsed"]!!.jsonArray.map { it.jsonPrimitive.content })
        val prims = g.arr("meshes")[0]["primitives"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("front", "side", "back"), prims.map { g.arr("materials")[it["material"]!!.jsonPrimitive.int]["name"]!!.jsonPrimitive.content })
        // a mipmapped, clamped sampler: Filament's loader builds the mip chain for it
        val sampler = g.arr("samplers").single()
        assertEquals(9987, sampler["minFilter"]!!.jsonPrimitive.int); assertEquals(9729, sampler["magFilter"]!!.jsonPrimitive.int)
        for (p in prims) {
            val m = g.arr("materials")[p["material"]!!.jsonPrimitive.int]
            assertNotNull(m["extensions"]?.jsonObject?.get("KHR_materials_unlit"), "unlit material")
            val pbr = m["pbrMetallicRoughness"]!!.jsonObject
            assertNull(pbr["baseColorFactor"], "a texture is not darkened by a colour factor")
            val img = assertNotNull(g.baseColorImage(p), "every view is textured")
            assertTrue(img.width >= 64 && img.height >= 64, "texture ${img.width}x${img.height}")
            val attrs = p["attributes"]!!.jsonObject
            val pos = g.floats(attrs["POSITION"]!!.jsonPrimitive.int); val uv = g.floats(attrs["TEXCOORD_0"]!!.jsonPrimitive.int)
            val nor = g.floats(attrs["NORMAL"]!!.jsonPrimitive.int)
            val n = pos.size / 3
            assertEquals(n * 2, uv.size); assertEquals(n * 3, nor.size)
            assertTrue(g.ints(p["indices"]!!.jsonPrimitive.int).all { it in 0 until n }, "indices address existing vertices")
            assertTrue(uv.all { it in -0.001f..1.001f }, "UVs stay inside the image")
            for (v in 0 until n) { val l = Math.sqrt((nor[v * 3] * nor[v * 3] + nor[v * 3 + 1] * nor[v * 3 + 1] + nor[v * 3 + 2] * nor[v * 3 + 2]).toDouble()); assertTrue(abs(l - 1) < 0.01, "unit normal $l") }
        }
    }

    @Test fun textureColoursAtTheVertexUvsMatchTheSourcePicture() {
        val r = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to view(1.0), TurnaroundView.SIDE to view(0.45), TurnaroundView.BACK to view(1.0)), resolution = 96, encodePng = png)
        val g = GlbReader(r.glb)
        val prims = g.arr("meshes")[0]["primitives"]!!.jsonArray.map { it.jsonObject }
        val all = prims.flatMap { p -> g.floats(p["attributes"]!!.jsonObject["POSITION"]!!.jsonPrimitive.int).toList().chunked(3) }
        val y0 = all.minOf { it[1] }; val y1 = all.maxOf { it[1] }
        for (p in prims) {
            val name = g.arr("materials")[p["material"]!!.jsonPrimitive.int]["name"]!!.jsonPrimitive.content
            val img = g.baseColorImage(p)!!
            val attrs = p["attributes"]!!.jsonObject
            val pos = g.floats(attrs["POSITION"]!!.jsonPrimitive.int); val uv = g.floats(attrs["TEXCOORD_0"]!!.jsonPrimitive.int)
            var torso = 0; var torsoGold = 0; var legs = 0; var legsSuit = 0
            for (v in 0 until pos.size / 3) {
                // height in the figure: rows 0.05h (top of head) .. 0.95h (feet)
                val row = 0.95 - (pos[v * 3 + 1] - y0) / (y1 - y0) * 0.9
                val texel = img.getRGB((uv[v * 2] * img.width).toInt().coerceIn(0, img.width - 1), (uv[v * 2 + 1] * img.height).toInt().coerceIn(0, img.height - 1))
                if (row in 0.32..0.56) { torso++; if (near(texel, gold)) torsoGold++ }
                if (row in 0.68..0.90) { legs++; if (near(texel, suit)) legsSuit++ }
            }
            assertTrue(torso > 20 && legs > 20, "$name: $torso torso and $legs leg vertices")
            assertTrue(torsoGold >= torso * 0.95, "$name: torso texels are the source gold: $torsoGold of $torso")
            assertTrue(legsSuit >= legs * 0.95, "$name: leg texels are the source black: $legsSuit of $legs")
        }
    }

    @Test fun embeddedTexturesKeepTheSourceColoursExactly() {
        val front = view(1.0)
        val r = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to front, TurnaroundView.SIDE to view(0.45)), resolution = 64, encodePng = png)
        val g = GlbReader(r.glb)
        val img = g.image(0)
        val counts = HashMap<Int, Int>()
        for (y in 0 until img.height) for (x in 0 until img.width) counts.merge(img.getRGB(x, y) or (0xFF shl 24), 1, Int::plus)
        // no colour shift, gamma change or premultiplication: the exact source values are present in quantity
        assertTrue((counts[gold] ?: 0) > img.width * img.height / 50, "gold pixels ${counts[gold]}")
        assertTrue((counts[suit] ?: 0) > img.width * img.height / 50, "black pixels ${counts[suit]}")
    }
    @Test fun viewerChoosesExactColoursOnlyForAllUnlitModels() {
        fun glb(json: String): File {
            var j = json; while (j.length % 4 != 0) j += " "
            val b = ByteBuffer.allocate(20 + j.length).order(ByteOrder.LITTLE_ENDIAN).putInt(0x46546C67).putInt(2).putInt(20 + j.length).putInt(j.length).putInt(0x4E4F534A).put(j.toByteArray()).array()
            return File.createTempFile("card", ".glb").apply { writeBytes(b); deleteOnExit() }
        }
        val generated = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to view(1.0), TurnaroundView.SIDE to view(0.45)), resolution = 48, encodePng = png)
        assertTrue(ModelFiles.unlitOnly(File.createTempFile("gen", ".glb").apply { writeBytes(generated.glb); deleteOnExit() }), "reconstructions are unlit")
        assertFalse(ModelFiles.unlitOnly(glb("""{"asset":{"version":"2.0"},"materials":[{"name":"gold","pbrMetallicRoughness":{"metallicFactor":1}}]}""")), "PBR")
        assertFalse(ModelFiles.unlitOnly(glb("""{"asset":{"version":"2.0"},"materials":[{"extensions":{"KHR_materials_unlit":{}}},{"name":"lit"}]}""")), "mixed")
        assertFalse(ModelFiles.unlitOnly(glb("""{"asset":{"version":"2.0"}}""")), "no materials: Filament's default material is lit")
        assertFalse(ModelFiles.unlitOnly(File.createTempFile("bad", ".glb").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }), "unreadable")
    }
}
