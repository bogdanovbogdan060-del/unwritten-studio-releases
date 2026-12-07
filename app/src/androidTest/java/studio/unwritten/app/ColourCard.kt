package studio.unwritten.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import studio.unwritten.core.character.GlbWriter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A flat test card facing the camera, textured with four colour swatches (2×2) in a 512 px PNG. */
object ColourCard {
    fun glb(swatches: List<Int>, lit: Boolean): ByteArray {
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp); val p = Paint()
        swatches.forEachIndexed { i, c -> p.color = c; val x = (i % 2) * size / 2f; val y = (i / 2) * size / 2f; cv.drawRect(x, y, x + size / 2f, y + size / 2f, p) }
        val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val quad = GlbWriter.Primitive(
            "card",
            positions = floatArrayOf(-1f, -1f, 0f, 1f, -1f, 0f, 1f, 1f, 0f, -1f, 1f, 0f),
            normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
            uvs = floatArrayOf(0f, 1f, 1f, 1f, 1f, 0f, 0f, 0f),
            indices = intArrayOf(0, 1, 2, 0, 2, 3), png = png, color = null,
        )
        val unlit = GlbWriter.write(listOf(quad), "UNWRITTEN STUDIO colour card")
        return if (lit) relit(unlit) else unlit
    }

    /** The same file with a lit PBR material (dielectric, roughness 0.5) instead of the unlit one. */
    private fun relit(glb: ByteArray): ByteArray {
        val bb = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN)
        val jl = bb.getInt(12)
        var json = String(glb, 20, jl, Charsets.UTF_8).trimEnd()
            .replace(""","extensions":{"KHR_materials_unlit":{}}""", "")
            .replace(""""extensionsUsed":["KHR_materials_unlit"],""", "")
            .replace(""""roughnessFactor":1""", """"roughnessFactor":0.5""")
        check("KHR_materials_unlit" !in json) { "unlit extension still present" }
        while (json.length % 4 != 0) json += " "
        val bin = glb.copyOfRange(20 + jl, glb.size) // BIN chunk header and data
        val total = 20 + json.length + bin.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).putInt(0x46546C67).putInt(2).putInt(total)
            .putInt(json.length).putInt(0x4E4F534A).put(json.toByteArray(Charsets.UTF_8)).put(bin).array()
    }
}
