package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import studio.unwritten.core.util.StudioJson
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A character package: one zip file with everything that defines an approved character, for backup or for use in
 * other tools (Krita, Blender, an editor). Files are copied byte for byte, so the original uploads and the locked
 * identity files are exactly the ones stored in the app; `manifest.json` lists every file with its SHA-256.
 *
 * Contents: `character.json`, `references/` (original uploads and working copies), `versions/` (approved images),
 * `identity/` (the write-once identity store), `model/` (the 3D model, if any), `rig/` (the cut-out rig, if any), `manifest.json`, `README.txt`.
 * Unapproved drafts and 3D work-in-progress are left out.
 */
object CharacterPackage {
    const val FORMAT = "unwritten-character-package"
    const val VERSION = 1
    private val INCLUDED = listOf("references/", "versions/", "identity/", "model/", "rig/")

    @Serializable
    data class Entry(val path: String, val sha256: String, val bytes: Long)

    @Serializable
    data class Manifest(
        val format: String = FORMAT,
        val version: Int = VERSION,
        val characterId: String,
        val name: String,
        val kind: CharacterKind,
        val exportedAt: Long,
        val activeVersion: Int?,
        val lockedVersion: Int?,
        val identityRevision: Int?,
        val entries: List<Entry>,
    )

    @Serializable
    data class Check(val manifest: Manifest?, val checkedFiles: Int, val problems: List<String>) { val ok get() = manifest != null && problems.isEmpty() }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Writes the package of [c] to [out]. Returns the manifest written. */
    fun write(lib: CharacterLibrary, c: LibraryCharacter, out: OutputStream, now: Long = System.currentTimeMillis()): Manifest {
        val dir = lib.dir(c.id)
        val files = dir.walkTopDown().filter { it.isFile }
            .map { it to it.relativeTo(dir).invariantSeparatorsPath }
            .filter { (_, rel) -> rel == "character.json" || INCLUDED.any { rel.startsWith(it) } }
            .filterNot { (_, rel) -> rel.endsWith(".part") }
            .sortedBy { it.second }.toList()
        val entries = ArrayList<Entry>()
        val zip = ZipOutputStream(out)
        val buf = ByteArray(1 shl 16)
        for ((f, rel) in files) {
            zip.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
            val md = MessageDigest.getInstance("SHA-256"); var n = 0L
            f.inputStream().use { s -> while (true) { val k = s.read(buf); if (k < 0) break; md.update(buf, 0, k); zip.write(buf, 0, k); n += k } }
            zip.closeEntry()
            entries += Entry(rel, hex(md.digest()), n)
        }
        val manifest = Manifest(characterId = c.id, name = c.name, kind = c.kind, exportedAt = now, activeVersion = c.activeVersion,
            lockedVersion = c.lockedVersion, identityRevision = c.identity?.current?.revision, entries = entries)
        zip.putNextEntry(ZipEntry("manifest.json")); zip.write(StudioJson.encodeToString(Manifest.serializer(), manifest).toByteArray()); zip.closeEntry()
        zip.putNextEntry(ZipEntry("README.txt")); zip.write(readme(c).toByteArray()); zip.closeEntry()
        zip.finish()
        out.flush()
        return manifest
    }

    private fun readme(c: LibraryCharacter) = buildString {
        appendLine("${c.name} — character package ($FORMAT v$VERSION)")
        appendLine()
        appendLine("versions/v<N>/   approved images (PNG, sRGB, transparent background where cut out)")
        appendLine("references/      original uploads exactly as provided (original.*) and reduced working copies")
        appendLine("identity/        locked identity: write-once copies named by SHA-256 and numbered revisions")
        appendLine("model/           3D model (GLB), if the character has one")
        appendLine("rig/             2D cut-out rig: the uploaded layer file (source.*) and one PNG per part")
        appendLine("manifest.json    every file with its SHA-256 and size")
        c.lockedVersion?.let { appendLine(); appendLine("The locked source of truth is approved version $it.") }
    }

    /** Re-reads a package and checks every file against its manifest. */
    fun verify(input: InputStream): Check {
        val sums = HashMap<String, Pair<String, Long>>()
        var manifest: Manifest? = null
        val problems = ArrayList<String>()
        ZipInputStream(input).use { z ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                if (e.name == "manifest.json") {
                    manifest = runCatching { StudioJson.decodeFromString(Manifest.serializer(), z.readBytes().decodeToString()) }.getOrNull()
                    continue
                }
                val md = MessageDigest.getInstance("SHA-256"); var n = 0L
                while (true) { val k = z.read(buf); if (k < 0) break; md.update(buf, 0, k); n += k }
                sums[e.name] = hex(md.digest()) to n
            }
        }
        val m = manifest ?: return Check(null, 0, listOf("manifest.json is missing or unreadable"))
        if (m.format != FORMAT) problems += "not a character package"
        for (e in m.entries) {
            val s = sums[e.path]
            when {
                s == null -> problems += "missing: ${e.path}"
                s.first != e.sha256 || s.second != e.bytes -> problems += "changed: ${e.path}"
            }
        }
        return Check(m, m.entries.size, problems)
    }

    /** Suggested file name for the package. */
    fun fileName(c: LibraryCharacter): String =
        c.name.replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_').ifBlank { "character" }.take(40) + "_package.zip"
}
