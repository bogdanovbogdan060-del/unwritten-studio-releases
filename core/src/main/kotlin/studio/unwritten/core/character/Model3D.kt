package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Serializable
enum class ModelFormat { GLB, GLTF, VRM }

/** Facts read from an imported 3D model file (validated before it is stored). */
@Serializable
data class ModelInfo(
    val format: ModelFormat,
    val meshes: Int,
    val nodes: Int,
    val materials: Int,
    val textures: Int,
    val hasSkin: Boolean,
    val animations: Int,
)

/** [code] identifies the problem so the app can show a translated, actionable message. */
class ModelException(message: String, val code: String = "model_invalid") : Exception(message)

/** What a file actually is, judged from its first bytes (never from its name). */
enum class FileKind { GLB, JSON_TEXT, PNG, JPEG, WEBP, GIF, BMP, HEIF, FBX, OBJ, ZIP, BLEND, PDF, UNKNOWN;
    val isImage get() = this in setOf(PNG, JPEG, WEBP, GIF, BMP, HEIF)
}

/**
 * Validates glTF 2.0 files: binary GLB (including VRM, which is GLB with the VRM extension) and .gltf JSON with
 * all buffers and images embedded as data URIs (external files cannot be resolved after import).
 */
object ModelFiles {
    private const val MAGIC = 0x46546C67 // "glTF"
    private const val JSON_CHUNK = 0x4E4F534A
    const val MAX_BYTES = 200L * 1024 * 1024

    /** Identifies a file from its signature bytes. */
    fun sniff(head: ByteArray): FileKind {
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 255 else -1
        fun ascii(i: Int, s: String) = s.indices.all { at(i + it) == s[it].code }
        val firstText = head.dropWhile { it.toInt().toChar().isWhitespace() || (it.toInt() and 255) == 0xEF || (it.toInt() and 255) == 0xBB || (it.toInt() and 255) == 0xBF }.firstOrNull()?.toInt()?.toChar()
        return when {
            ascii(0, "glTF") -> FileKind.GLB
            at(0) == 0x89 && ascii(1, "PNG") -> FileKind.PNG
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> FileKind.JPEG
            ascii(0, "RIFF") && ascii(8, "WEBP") -> FileKind.WEBP
            ascii(0, "GIF8") -> FileKind.GIF
            ascii(0, "BM") && head.size >= 14 -> FileKind.BMP
            ascii(4, "ftyp") && (ascii(8, "heic") || ascii(8, "heix") || ascii(8, "mif1") || ascii(8, "msf1") || ascii(8, "avif") || ascii(8, "hevc")) -> FileKind.HEIF
            ascii(0, "Kaydara FBX Binary") || ascii(0, "; FBX") -> FileKind.FBX
            ascii(0, "PK") && at(2) == 3 && at(3) == 4 -> FileKind.ZIP
            ascii(0, "BLENDER") -> FileKind.BLEND
            ascii(0, "%PDF") -> FileKind.PDF
            firstText == '{' -> FileKind.JSON_TEXT
            looksLikeObj(head) -> FileKind.OBJ
            else -> FileKind.UNKNOWN
        }
    }

    private fun looksLikeObj(head: ByteArray): Boolean {
        val text = runCatching { String(head, Charsets.US_ASCII) }.getOrNull() ?: return false
        return text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(4)
            .any { it.startsWith("v ") || it.startsWith("vn ") || it.startsWith("vt ") || it.startsWith("mtllib ") || it.startsWith("o ") || it.startsWith("g ") }
    }

    /** Validates [file] as a glTF 2.0 model. Every failure is a [ModelException] with a stable code. */
    fun inspect(file: File, sourceName: String): ModelInfo = try { inspectUnchecked(file, sourceName) }
        catch (e: ModelException) { throw e }
        catch (e: Exception) { throw ModelException("The model file is damaged or not valid glTF 2.0 (${e.javaClass.simpleName})", "model_invalid") }

    private fun inspectUnchecked(file: File, sourceName: String): ModelInfo {
        if (file.length() > MAX_BYTES) throw ModelException("The model is larger than 200 MB", "model_too_large")
        val head = file.inputStream().use { s -> val b = ByteArray(512); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; b.copyOf(n) }
        when (val kind = sniff(head)) {
            FileKind.GLB, FileKind.JSON_TEXT -> Unit
            else -> throw when {
                kind.isImage -> ModelException("This is an image, not a 3D model file. To build a 3D character from pictures, use “3D from reference images”.", "model_is_image")
                kind == FileKind.FBX -> ModelException("FBX files are not supported. Export the model as GLB (binary glTF 2.0) and import that.", "model_fbx")
                kind == FileKind.OBJ -> ModelException("OBJ files are not supported. Export the model as GLB (binary glTF 2.0) and import that.", "model_obj")
                kind == FileKind.BLEND -> ModelException("Blender .blend files are not supported. In Blender use File → Export → glTF 2.0 (.glb).", "model_blend")
                kind == FileKind.ZIP -> ModelException("This is a ZIP archive. Unpack it and import the .glb or .vrm file inside.", "model_zip")
                else -> ModelException("This file is not a glTF 2.0 model (.glb, .gltf or .vrm).", "model_not_gltf")
            }
        }
        if (sniff(head) == FileKind.GLB && file.length() < 20) throw ModelException("The model file is truncated", "model_truncated")
        val bb = ByteBuffer.wrap(head.copyOf(maxOf(20, head.size))).order(ByteOrder.LITTLE_ENDIAN)
        return if (bb.getInt(0) == MAGIC) {
            val version = bb.getInt(4); val length = bb.getInt(8)
            if (version != 2) throw ModelException("Only glTF 2.0 models are supported (this file is version $version)", "model_version")
            if (length.toLong() != file.length()) throw ModelException("The GLB file is truncated or damaged", "model_truncated")
            val chunkLen = bb.getInt(12); val chunkType = bb.getInt(16)
            if (chunkType != JSON_CHUNK || chunkLen <= 0 || 20L + chunkLen > file.length()) throw ModelException("The GLB file has no valid JSON chunk", "model_invalid")
            val json = file.inputStream().use { s -> readExactly(s, 20); String(readExactly(s, chunkLen), Charsets.UTF_8) }
            describe(json, glb = true, vrmByName = sourceName.lowercase().endsWith(".vrm"))
        } else {
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: throw ModelException("The file is not a glTF model", "model_not_gltf")
            val info = describe(text, glb = false, vrmByName = false)
            val root = Json.parseToJsonElement(text).jsonObject
            val uris = (root["buffers"]?.jsonArray.orEmpty() + root["images"]?.jsonArray.orEmpty()).mapNotNull { it.jsonObject["uri"]?.jsonPrimitive?.contentOrNull }
            if (uris.any { !it.startsWith("data:") }) throw ModelException("This .gltf file uses external files. Export it as a single .glb file and import that instead.", "model_external")
            info
        }
    }

    /**
     * True when every material of the model is unlit (`KHR_materials_unlit`), as in the generated reconstructions.
     * Such colours are final display colours, so the viewer must show them without tone-mapping offsets.
     * False for models with lit (PBR) materials or without materials, and when the file cannot be read.
     */
    fun unlitOnly(file: File): Boolean = runCatching {
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val json = if (bytes.size >= 20 && bb.getInt(0) == MAGIC) String(bytes, 20, bb.getInt(12), Charsets.UTF_8) else String(bytes, Charsets.UTF_8)
        val materials = Json.parseToJsonElement(json).jsonObject["materials"]?.jsonArray.orEmpty()
        materials.isNotEmpty() && materials.all { it.jsonObject["extensions"]?.jsonObject?.containsKey("KHR_materials_unlit") == true }
    }.getOrDefault(false)

    /** Portable replacement for InputStream.readNBytes (Android API < 33). */
    private fun readExactly(s: java.io.InputStream, n: Int): ByteArray {
        val b = ByteArray(n); var off = 0
        while (off < n) { val r = s.read(b, off, n - off); if (r < 0) throw ModelException("The model file is truncated", "model_truncated"); off += r }
        return b
    }

    private fun describe(json: String, glb: Boolean, vrmByName: Boolean): ModelInfo {
        val root = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: throw ModelException("The file is not a valid glTF model (its JSON could not be read)", "model_invalid")
        val version = root["asset"]?.jsonObject?.get("version")?.jsonPrimitive?.contentOrNull
        if (version == null || !version.startsWith("2")) throw ModelException("Only glTF 2.0 models are supported", "model_version")
        fun count(k: String) = root[k]?.jsonArray?.size ?: 0
        if (count("meshes") == 0) throw ModelException("The model contains no mesh", "model_no_mesh")
        val ext = root["extensionsUsed"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val vrm = ext.any { it == "VRM" || it.startsWith("VRMC_") } || vrmByName
        return ModelInfo(
            format = if (!glb) ModelFormat.GLTF else if (vrm) ModelFormat.VRM else ModelFormat.GLB,
            meshes = count("meshes"), nodes = count("nodes"), materials = count("materials"), textures = count("textures"),
            hasSkin = count("skins") > 0, animations = count("animations"),
        )
    }
}
