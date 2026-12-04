package studio.unwritten.core.channels

import kotlinx.serialization.Serializable
import studio.unwritten.core.util.StudioJson
import studio.unwritten.core.util.sha256Hex
import java.io.File
import java.io.InputStream
import java.security.SecureRandom

data class ImageInfo(val width: Int, val height: Int, val hasAlpha: Boolean)

/** Platform image work (Bitmap on Android, ImageIO on the JVM). Must reject files that are not decodable images. */
interface ImageProcessor {
    fun inspect(file: File): ImageInfo?
    /** Writes an orientation-corrected PNG no larger than [maxDim] on its long side, preserving transparency. */
    fun makeWorkingCopy(original: File, out: File, maxDim: Int): ImageInfo
}

class ChannelException(message: String) : Exception(message)

@Serializable
private data class ActiveChannel(val id: String?)

/**
 * File-based channel storage: `root/<channelId>/channel.json` plus that channel's own logo and character
 * files. Channels are identified only by their generated id, never by name. Deleting a channel removes
 * exactly its own directory; projects are stored elsewhere and are never touched.
 */
class ChannelStore(val root: File, private val images: ImageProcessor) {
    init { root.mkdirs() }

    companion object {
        private val ID = Regex("^ch_[a-z0-9]{12}$")
        const val MAX_IMAGE_BYTES = 40L * 1024 * 1024
        fun newId(): String { val r = SecureRandom(); return "ch_" + (1..12).map { "abcdefghijklmnopqrstuvwxyz0123456789"[r.nextInt(36)] }.joinToString("") }
        fun isValidId(id: String) = ID.matches(id)
    }

    fun dir(id: String): File {
        if (!isValidId(id)) throw ChannelException("Invalid channel id")
        val d = File(root, id)
        // Defence in depth: never resolve outside the channels root.
        if (d.canonicalFile.parentFile != root.canonicalFile) throw ChannelException("Invalid channel path")
        return d
    }

    fun resolve(channel: Channel, relative: String?): File? = relative?.let { File(dir(channel.id), it) }?.takeIf { it.exists() }

    fun list(): List<Channel> = root.listFiles { f -> f.isDirectory && isValidId(f.name) }.orEmpty()
        .mapNotNull { runCatching { get(it.name) }.getOrNull() }.sortedWith(compareBy({ it.createdAt }, { it.id }))

    fun get(id: String): Channel? = File(dir(id), "channel.json").takeIf { it.exists() }
        ?.let { StudioJson.decodeFromString(Channel.serializer(), it.readText()) }

    fun require(id: String) = get(id) ?: throw ChannelException("Channel not found")

    fun create(name: String, now: Long = System.currentTimeMillis(), init: (Channel) -> Channel = { it }): Channel {
        val clean = name.trim()
        if (clean.isEmpty()) throw ChannelException("Channel name is required")
        var id: String
        do { id = newId() } while (File(root, id).exists())
        // Creation order is the display order, so keep timestamps strictly increasing even within one millisecond.
        val created = maxOf(now, (list().maxOfOrNull { it.createdAt } ?: Long.MIN_VALUE) + 1)
        val ch = init(Channel(id = id, name = clean, createdAt = created))
        dir(id).mkdirs()
        save(ch.copy(id = id))
        if (activeId() == null) setActive(id)
        return require(id)
    }

    fun save(channel: Channel): Channel {
        if (channel.name.isBlank()) throw ChannelException("Channel name is required")
        val d = dir(channel.id); d.mkdirs()
        val updated = channel.copy(name = channel.name.trim(), updatedAt = System.currentTimeMillis())
        val tmp = File(d, "channel.json.tmp"); tmp.writeText(StudioJson.encodeToString(Channel.serializer(), updated))
        val target = File(d, "channel.json")
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        return updated
    }

    fun update(id: String, change: (Channel) -> Channel): Channel = save(change(require(id)).copy(id = id))

    fun activeId(): String? = File(root, "active.json").takeIf { it.exists() }
        ?.let { runCatching { StudioJson.decodeFromString(ActiveChannel.serializer(), it.readText()).id }.getOrNull() }
        ?.takeIf { isValidId(it) && get(it) != null }

    fun setActive(id: String) {
        require(id)
        File(root, "active.json").writeText(StudioJson.encodeToString(ActiveChannel.serializer(), ActiveChannel(id)))
    }

    fun active(): Channel? = activeId()?.let { get(it) } ?: list().firstOrNull()?.also { setActive(it.id) }

    /** Deletes one channel and only its own files. Requires explicit user confirmation. */
    fun delete(id: String, confirmedByUser: Boolean) {
        if (!confirmedByUser) throw ChannelException("Deleting a channel requires confirmation")
        val d = dir(id)
        if (!d.exists()) return
        d.deleteRecursively()
        if (File(root, "active.json").exists() && runCatching { StudioJson.decodeFromString(ActiveChannel.serializer(), File(root, "active.json").readText()).id }.getOrNull() == id) {
            File(root, "active.json").delete()
            list().firstOrNull()?.let { setActive(it.id) }
        }
    }

    private fun copyChecked(input: InputStream, out: File): Long {
        out.parentFile.mkdirs()
        var total = 0L
        out.outputStream().use { o ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf); if (n < 0) break
                total += n
                if (total > MAX_IMAGE_BYTES) { o.close(); out.delete(); throw ChannelException("Image is larger than 40 MB") }
                o.write(buf, 0, n)
            }
        }
        return total
    }

    private fun ext(sourceName: String) = sourceName.substringAfterLast('.', "img").lowercase().filter { it.isLetterOrDigit() }.take(5).ifBlank { "img" }

    /** Stores the original bytes unmodified, then makes a working copy. Rejects files that are not images. */
    private fun importImage(dir: File, input: InputStream, sourceName: String, maxDim: Int): Pair<File, ImageInfo> {
        val original = File(dir, "original.${ext(sourceName)}")
        copyChecked(input, original)
        val info = images.inspect(original) ?: run { dir.deleteRecursively(); throw ChannelException("The selected file is not a supported image") }
        if (info.width < 64 || info.height < 64) { dir.deleteRecursively(); throw ChannelException("The image is too small (minimum 64×64)") }
        val working = images.makeWorkingCopy(original, File(dir, "working.png"), maxDim)
        return original to working
    }

    fun setLogo(id: String, input: InputStream, sourceName: String): Channel {
        val d = dir(id)
        val staging = File(d, "logo.new").apply { deleteRecursively(); mkdirs() }
        importImage(staging, input, sourceName, 512)
        val logoDir = File(d, "logo")
        logoDir.deleteRecursively(); staging.renameTo(logoDir)
        return update(id) { it.copy(logoFile = "logo/working.png") }
    }

    fun setBanner(id: String, input: InputStream, sourceName: String): Channel {
        val d = dir(id)
        val staging = File(d, "banner.new").apply { deleteRecursively(); mkdirs() }
        importImage(staging, input, sourceName, 1920)
        val bannerDir = File(d, "banner")
        bannerDir.deleteRecursively(); staging.renameTo(bannerDir)
        return update(id) { it.copy(bannerFile = "banner/working.png") }
    }

    fun removeBanner(id: String): Channel { File(dir(id), "banner").deleteRecursively(); return update(id) { it.copy(bannerFile = null) } }

    /**
     * Copies a channel's configuration and its own files (logo, banner, uploaded images) under a new id.
     * Projects are not copied; the copy starts with an empty history. A library character stays assigned to
     * both channels because duplicating is an explicit choice to reuse it.
     */
    fun duplicate(id: String, newName: String, now: Long = System.currentTimeMillis()): Channel {
        val src = require(id)
        val copy = create(newName.ifBlank { src.name }, now) { it }
        val from = dir(id); val to = dir(copy.id)
        from.listFiles().orEmpty().filter { it.name != "channel.json" && !it.name.endsWith(".tmp") && !it.name.endsWith(".new") }
            .forEach { it.copyRecursively(File(to, it.name), overwrite = true) }
        return save(src.copy(id = copy.id, name = copy.name, createdAt = copy.createdAt, updatedAt = copy.createdAt))
    }

    fun removeLogo(id: String): Channel { File(dir(id), "logo").deleteRecursively(); return update(id) { it.copy(logoFile = null) } }

    fun addCharacterReference(id: String, input: InputStream, sourceName: String, view: ReferenceView): Channel {
        val refId = "ref_" + newId().removePrefix("ch_")
        val refDir = File(dir(id), "character/$refId")
        refDir.mkdirs()
        val (original, info) = importImage(refDir, input, sourceName, 1600)
        val ref = CharacterReference(refId, view, "character/$refId/${original.name}", "character/$refId/working.png",
            sha256Hex(original.readBytes()), info.width, info.height, info.hasAlpha, System.currentTimeMillis(), sourceName.take(120))
        return update(id) { ch ->
            ch.copy(character = ch.character.copy(references = ch.character.references + ref, mode = CharacterMode.REFERENCE_IMAGE))
        }
    }

    /** Replaces one reference (user action): the new image is stored first, then the old reference's files are removed. */
    fun replaceCharacterReference(id: String, refId: String, input: InputStream, sourceName: String): Channel {
        val old = require(id).character.references.firstOrNull { it.id == refId } ?: throw ChannelException("Reference not found")
        val withNew = addCharacterReference(id, input, sourceName, old.view)
        val added = withNew.character.references.last()
        File(dir(id), "character/$refId").deleteRecursively()
        return update(id) { ch ->
            val refs = ch.character.references.filter { it.id != added.id }.map { if (it.id == refId) added else it }
            ch.copy(character = ch.character.copy(references = refs))
        }
    }

    fun removeCharacterReference(id: String, refId: String): Channel {
        File(dir(id), "character/$refId").takeIf { it.canonicalPath.startsWith(dir(id).canonicalPath) }?.deleteRecursively()
        return update(id) { ch ->
            val refs = ch.character.references.filter { it.id != refId }
            ch.copy(character = ch.character.copy(references = refs, mode = if (refs.isEmpty() && ch.character.mode == CharacterMode.REFERENCE_IMAGE) CharacterMode.BUILTIN else ch.character.mode))
        }
    }

    fun workingFile(channel: Channel, ref: CharacterReference) = File(dir(channel.id), ref.workingFile)
    fun originalFile(channel: Channel, ref: CharacterReference) = File(dir(channel.id), ref.originalFile)
}
