package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest

/*
 * Shared character identity (source of truth).
 *
 * A character's identity is locked from one approved 2D version. Locking copies the approved images and the
 * original reference files byte for byte into a write-once store (`identity/files/<sha256>.<ext>`), and every
 * change to the identity (palette, checklist, close-up references, the locked version, lock state) is a new
 * numbered revision written once to `identity/rev_NNNN.json`. Nothing in the store is ever overwritten or deleted
 * by the app. Drafts, approved versions and 3D models record an [IdentityLink] to the revision they were made from.
 */

/** What an identity file is. Further kinds (sheet views, layered parts, 3D renders) can be added later. */
@Serializable
enum class IdentityFileRole { APPROVED_IMAGE, ORIGINAL_REFERENCE, CLOSE_UP }

/** One frozen file of the identity. [file] is relative to the character directory; [sha256] is of its bytes. */
@Serializable
data class IdentityFile(val role: IdentityFileRole, val label: String, val file: String, val sha256: String, val bytes: Long, val sourceName: String = "")

/** An exact palette colour: [argb] is opaque sRGB (0xFFRRGGBB). */
@Serializable
data class PaletteColor(val name: String, val argb: Int) {
    val hex get() = "#%06X".format(argb and 0xFFFFFF)
}

/** Why a revision was made. */
@Serializable
enum class IdentityChange { LOCKED, PALETTE, CHECKLIST, CLOSE_UP, CANONICAL_VERSION, UNLOCKED }

/** One immutable state of the identity. */
@Serializable
data class IdentityRevision(
    val revision: Int,
    val createdAt: Long,
    val change: IdentityChange,
    /** The approved 2D version that is the source of truth in this revision. */
    val approvedVersion: Int,
    val files: List<IdentityFile>,
    val palette: List<PaletteColor> = emptyList(),
    val checklist: List<String> = emptyList(),
    val note: String = "",
)

/** The identity's full history; the last revision is the current state. */
@Serializable
data class CharacterIdentity(val revisions: List<IdentityRevision>) {
    val current get() = revisions.last()
    /** Locked unless the last change explicitly unlocked it. */
    val locked get() = current.change != IdentityChange.UNLOCKED
}

/**
 * Lineage: which identity a draft, version or 3D model was made from. [recordSha256] fingerprints the exact
 * revision record, so a link always identifies one unchangeable state.
 */
@Serializable
data class IdentityLink(val characterId: String, val revision: Int, val approvedVersion: Int, val recordSha256: String)

/** Result of re-reading every identity file and the locked version's images. */
@Serializable
data class IdentityCheck(val checkedFiles: Int, val problems: List<String>) {
    val ok get() = problems.isEmpty()
}

internal fun sha256File(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) }
}
