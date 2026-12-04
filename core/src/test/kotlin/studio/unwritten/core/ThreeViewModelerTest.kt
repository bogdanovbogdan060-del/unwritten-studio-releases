package studio.unwritten.core

import kotlinx.serialization.json.*
import studio.unwritten.core.character.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.*

/** Draws a simple figure (head + torso + legs) on a flat backdrop. [widthScale] makes the side view narrower. */
fun figure(w: Int, h: Int, color: Int, widthScale: Double = 1.0, backdrop: Int = 0xFFF4F4F4.toInt(), offsetX: Int = 0, canvas: IntArray? = null, cw: Int = w): IntArray {
    val px = canvas ?: IntArray(w * h) { backdrop }
    val cx = offsetX + w / 2
    for (y in 0 until h) for (x in offsetX until offsetX + w) {
        val dx = (x - cx) / widthScale
        val head = dx * dx + (y - h * 0.15) * (y - h * 0.15) < (h * 0.1) * (h * 0.1)
        val torso = abs(dx) < w * 0.22 && y > h * 0.25 && y < h * 0.62
        val legs = y >= h * 0.62 && y < h * 0.95 && abs(dx) < w * 0.2 && abs(dx) > w * 0.03
        if (head || torso || legs) px[y * cw + x] = if (head) 0xFFE0B090.toInt() else color
    }
    return px
}

fun glbJson(bytes: ByteArray): JsonObject {
    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val len = bb.getInt(12)
    return Json.parseToJsonElement(String(bytes, 20, len, Charsets.UTF_8)).jsonObject
}

class ThreeViewModelerTest {
    private val io = TestPixels()
    private val png: (Pixels) -> ByteArray = { p -> val f = File.createTempFile("tex", ".png"); io.writePng(p, f); f.readBytes().also { f.delete() } }

    private fun views(): Map<TurnaroundView, Pixels> = mapOf(
        TurnaroundView.FRONT to Pixels(200, 400, figure(200, 400, 0xFF3060C0.toInt())),
        TurnaroundView.SIDE to Pixels(200, 400, figure(200, 400, 0xFF3060C0.toInt(), widthScale = 0.45)),
        TurnaroundView.BACK to Pixels(200, 400, figure(200, 400, 0xFF203040.toInt())),
    )

    @Test fun reconstructsATexturedMeshFromThreeViews() {
        val r = ThreeViewModeler.build(views(), resolution = 96, encodePng = png)
        assertEquals("silhouette_hull", r.report.method)
        assertTrue(r.report.triangles > 1000, "triangles ${r.report.triangles}")
        assertTrue(r.report.warnings.isEmpty(), r.report.warnings.toString())
        // the result is a valid GLB accepted by the importer
        val f = Files.createTempFile("m", ".glb").toFile(); f.writeBytes(r.glb)
        val info = ModelFiles.inspect(f, "generated.glb")
        assertEquals(ModelFormat.GLB, info.format)
        assertEquals(3, info.textures, "front, side and back textures")
        val json = glbJson(r.glb)
        val prims = json["meshes"]!!.jsonArray[0].jsonObject["primitives"]!!.jsonArray
        assertEquals(3, prims.size)
        // bounding box: height 1, width/height and depth/height follow the silhouettes
        val acc = json["accessors"]!!.jsonArray.map { it.jsonObject }.filter { it["min"] != null }
        val mn = DoubleArray(3) { c -> acc.minOf { it["min"]!!.jsonArray[c].jsonPrimitive.double } }
        val mx = DoubleArray(3) { c -> acc.maxOf { it["max"]!!.jsonArray[c].jsonPrimitive.double } }
        val height = mx[1] - mn[1]; val width = mx[0] - mn[0]; val depth = mx[2] - mn[2]
        assertTrue(abs(height - 1.0) < 0.06, "height $height")
        assertTrue(width / height in 0.2..0.4, "width ratio ${width / height}")
        assertTrue(depth < width * 0.75, "side view is narrower, so the body is shallower: depth $depth width $width")
        assertTrue(depth > width * 0.2, "depth $depth")
    }

    @Test fun surfaceNormalsPointOutward() {
        // a sphere field: every face normal must point away from the centre
        val n = 24; val g = FloatArray(n * n * n)
        for (k in 0 until n) for (j in 0 until n) for (i in 0 until n) { val d = Math.sqrt(((i - 11.5) * (i - 11.5) + (j - 11.5) * (j - 11.5) + (k - 11.5) * (k - 11.5))); g[(k * n + j) * n + i] = if (d < 8) 1f else 0f }
        val m = ThreeViewModeler.surfaceNets(g, n, n, n, 0.5f)
        assertTrue(m.tris.isNotEmpty())
        var outward = 0; var inward = 0
        for (t in 0 until m.tris.size / 3) {
            val a = m.tris[t * 3]; val b = m.tris[t * 3 + 1]; val c = m.tris[t * 3 + 2]
            fun p(v: Int, d: Int) = m.pos[v * 3 + d]
            val ux = p(b, 0) - p(a, 0); val uy = p(b, 1) - p(a, 1); val uz = p(b, 2) - p(a, 2)
            val vx = p(c, 0) - p(a, 0); val vy = p(c, 1) - p(a, 1); val vz = p(c, 2) - p(a, 2)
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            val cx = (p(a, 0) + p(b, 0) + p(c, 0)) / 3 - 11.5; val cy = (p(a, 1) + p(b, 1) + p(c, 1)) / 3 - 11.5; val cz = (p(a, 2) + p(b, 2) + p(c, 2)) / 3 - 11.5
            if (nx * cx + ny * cy + nz * cz > 0) outward++ else inward++
        }
        assertEquals(0, inward, "outward $outward")
    }

    @Test fun frontOnlyIsLabelledAsEstimatedDepth() {
        val r = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to views()[TurnaroundView.FRONT]!!), resolution = 80, encodePng = png)
        assertEquals("front_inflation", r.report.method)
        assertTrue("no_side_view" in r.report.warnings && "no_back_view" in r.report.warnings)
        val f = Files.createTempFile("m", ".glb").toFile(); f.writeBytes(r.glb)
        assertEquals(1, ModelFiles.inspect(f, "x.glb").textures, "only the front picture is used as a texture; the back is a flat colour")
    }

    @Test fun frontViewIsRequiredAndEmptyViewsAreRejected() {
        val e = assertFailsWith<ModelException> { ThreeViewModeler.build(mapOf(TurnaroundView.SIDE to views()[TurnaroundView.SIDE]!!), encodePng = png) }
        assertEquals("no_front_view", e.code)
        val blank = Pixels(100, 100, IntArray(100 * 100) { 0xFFFFFFFF.toInt() })
        assertEquals("view_empty", assertFailsWith<ModelException> { ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to blank), encodePng = png) }.code)
    }

    @Test fun splitsATurnaroundSheetAndIgnoresLabels() {
        val w = 660; val h = 420
        val sheet = IntArray(w * h) { 0xFFF4F4F4.toInt() }
        figure(200, 400, 0xFF3060C0.toInt(), offsetX = 10, canvas = sheet, cw = w)
        figure(200, 400, 0xFF3060C0.toInt(), widthScale = 0.45, offsetX = 230, canvas = sheet, cw = w)
        figure(200, 400, 0xFF203040.toInt(), offsetX = 450, canvas = sheet, cw = w)
        // small caption blobs under the figures and between them
        for (y in 405 until 415) for (x in 300 until 330) sheet[y * w + x] = 0xFF000000.toInt()
        for (y in 5 until 12) for (x in 212 until 226) sheet[y * w + x] = 0xFF000000.toInt()
        val crops = SheetSplitter.split(Pixels(w, h, sheet))
        assertEquals(3, crops.size)
        crops.forEach { assertTrue(it.height in 330..420, "crop height ${it.height}") }
        assertTrue(crops[1].width < crops[0].width, "side crop is narrower")
        assertEquals(listOf(TurnaroundView.FRONT, TurnaroundView.SIDE, TurnaroundView.BACK), SheetSplitter.defaultViews(3))
        // the split crops reconstruct
        val r = ThreeViewModeler.build(mapOf(TurnaroundView.FRONT to crops[0], TurnaroundView.SIDE to crops[1], TurnaroundView.BACK to crops[2]), resolution = 80, encodePng = png)
        assertEquals("silhouette_hull", r.report.method)
    }
}

class ThreeViewExport {
    @Test fun exportSampleForInspection() {
        val out = System.getenv("THREEVIEW_EXPORT") ?: return
        val io = TestPixels()
        val png: (Pixels) -> ByteArray = { p -> val f = File.createTempFile("tex", ".png"); io.writePng(p, f); f.readBytes().also { f.delete() } }
        val r = ThreeViewModeler.build(mapOf(
            TurnaroundView.FRONT to Pixels(200, 400, figure(200, 400, 0xFF3060C0.toInt())),
            TurnaroundView.SIDE to Pixels(200, 400, figure(200, 400, 0xFF3060C0.toInt(), widthScale = 0.45)),
            TurnaroundView.BACK to Pixels(200, 400, figure(200, 400, 0xFF203040.toInt()))), encodePng = png)
        File(out).writeBytes(r.glb)
    }
}
