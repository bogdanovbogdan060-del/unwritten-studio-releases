package studio.unwritten.app

import org.json.JSONArray
import org.json.JSONObject
import studio.unwritten.core.character.GlbWriter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A card that is red on the front (+Z) and blue on the back (unlit), with one animation that scales it down and
 * up again over two seconds. Used to check the viewer's review angles and animation playback on the real renderer.
 */
object ReviewCard {
    fun glb(): ByteArray {
        val front = GlbWriter.Primitive("front", floatArrayOf(-1f, -1f, 0.01f, 1f, -1f, 0.01f, 1f, 1f, 0.01f, -1f, 1f, 0.01f),
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f), null, intArrayOf(0, 1, 2, 0, 2, 3), null, floatArrayOf(1f, 0f, 0f, 1f))
        val back = GlbWriter.Primitive("back", floatArrayOf(-1f, -1f, -0.01f, 1f, -1f, -0.01f, 1f, 1f, -0.01f, -1f, 1f, -0.01f),
            floatArrayOf(0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f), null, intArrayOf(0, 2, 1, 0, 3, 2), null, floatArrayOf(0f, 0f, 1f, 1f))
        return withScaleAnimation(GlbWriter.write(listOf(front, back), "UNWRITTEN STUDIO review card"))
    }

    private fun withScaleAnimation(glb: ByteArray): ByteArray {
        val bb = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN)
        val jl = bb.getInt(12)
        val json = JSONObject(String(glb, 20, jl, Charsets.UTF_8).trim())
        val binLen = bb.getInt(20 + jl)
        val bin = ByteArrayOutputStream().apply { write(glb, 28 + jl, binLen) }
        while (bin.size() % 4 != 0) bin.write(0)
        fun floats(vararg v: Float): ByteArray = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putFloat(it) } }.array()
        fun addView(b: ByteArray): Int {
            val views = json.getJSONArray("bufferViews")
            views.put(JSONObject().put("buffer", 0).put("byteOffset", bin.size()).put("byteLength", b.size)); bin.write(b); return views.length() - 1
        }
        val acc = json.getJSONArray("accessors")
        acc.put(JSONObject().put("bufferView", addView(floats(0f, 1f, 2f))).put("componentType", 5126).put("count", 3).put("type", "SCALAR")
            .put("min", JSONArray().put(0)).put("max", JSONArray().put(2)))
        val tIn = acc.length() - 1
        acc.put(JSONObject().put("bufferView", addView(floats(1f, 1f, 1f, 0.3f, 0.3f, 0.3f, 1f, 1f, 1f))).put("componentType", 5126).put("count", 3).put("type", "VEC3"))
        val tOut = acc.length() - 1
        // every node scales together (GlbWriter writes one node per primitive)
        val nodes = json.getJSONArray("nodes").length()
        val channels = JSONArray().apply { for (n in 0 until nodes) put(JSONObject().put("sampler", 0).put("target", JSONObject().put("node", n).put("path", "scale"))) }
        json.put("animations", JSONArray().put(JSONObject().put("name", "Pulse")
            .put("samplers", JSONArray().put(JSONObject().put("input", tIn).put("output", tOut))).put("channels", channels)))
        json.getJSONArray("buffers").getJSONObject(0).put("byteLength", bin.size())
        var text = json.toString()
        while (text.length % 4 != 0) text += " "
        val b = bin.toByteArray()
        val total = 20 + text.length + 8 + b.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).putInt(0x46546C67).putInt(2).putInt(total)
            .putInt(text.length).putInt(0x4E4F534A).put(text.toByteArray(Charsets.UTF_8)).putInt(b.size).putInt(0x004E4942).put(b).array()
    }
}
