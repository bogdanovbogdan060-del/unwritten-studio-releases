package studio.unwritten.app.channels

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.character.*
import java.io.File

/** Observable Character Library; all file work on the IO dispatcher, one writer at a time. Local storage only. */
class CharacterRepository(private val context: Context, val library: CharacterLibrary) {
    private val lock = Mutex()
    private val _items = MutableStateFlow<List<LibraryCharacter>>(emptyList())
    val items: StateFlow<List<LibraryCharacter>> = _items

    fun reloadNow() { _items.value = library.list() }

    suspend fun refresh() = io { reloadNow() }
    /** [channelId]: the channel workspace that owns the character (null only while a new channel is being set up). */
    suspend fun create(name: String, kind: CharacterKind, channelId: String?) = io { library.create(name, kind, ownerChannelId = channelId).also { reloadNow() } }
    suspend fun setOwner(id: String, channelId: String) = io { library.setOwner(id, channelId).also { reloadNow() } }
    suspend fun rename(id: String, name: String) = io { library.rename(id, name).also { reloadNow() } }
    suspend fun delete(id: String) = io { library.delete(id, confirmedByUser = true); reloadNow() }
    suspend fun addReference(id: String, uri: Uri, view: ReferenceView) = io { open(uri) { i, n -> library.addReference(id, i, n, view) }.also { reloadNow() } }
    suspend fun replaceReference(id: String, refId: String, uri: Uri) = io { open(uri) { i, n -> library.replaceReference(id, refId, i, n) }.also { reloadNow() } }
    suspend fun setReferenceView(id: String, refId: String, view: ReferenceView) = io { library.setReferenceView(id, refId, view).also { reloadNow() } }
    suspend fun removeReference(id: String, refId: String) = io { library.removeReference(id, refId).also { reloadNow() } }
    suspend fun generateDraft(id: String, recipe: DraftRecipe) = io { library.generateDraft(id, recipe).also { reloadNow() } }
    suspend fun deleteDraft(id: String, draftId: String) = io { library.deleteDraft(id, draftId).also { reloadNow() } }
    suspend fun approve(id: String, draftId: String, review: IdentityReview? = null) = io { library.approve(id, draftId, review).also { reloadNow() } }
    suspend fun reviewData(id: String, draftId: String) = io { library.reviewData(id, draftId) }
    /** [confirmed]: the user confirmed using a version other than the locked identity. */
    suspend fun restoreVersion(id: String, v: Int, confirmed: Boolean = false) = io { library.restoreVersion(id, v, confirmed).also { reloadNow() } }
    suspend fun deleteVersion(id: String, v: Int) = io { library.deleteVersion(id, v).also { reloadNow() } }
    suspend fun importModel(id: String, uri: Uri) = io { open(uri) { i, n -> library.importModel(id, i, n) }.also { reloadNow() } }
    suspend fun removeModel(id: String) = io { library.removeModel(id).also { reloadNow() } }
    suspend fun addModelSheet(id: String, uri: Uri) = io { open(uri) { i, n -> library.addModelSheet(id, i, n) }.also { reloadNow() } }
    suspend fun addModelInput(id: String, uri: Uri, view: TurnaroundView) = io { open(uri) { i, n -> library.addModelInput(id, i, n, view) }.also { reloadNow() } }
    suspend fun setModelInputView(id: String, inputId: String, view: TurnaroundView) = io { library.setModelInputView(id, inputId, view).also { reloadNow() } }
    suspend fun removeModelInput(id: String, inputId: String) = io { library.removeModelInput(id, inputId).also { reloadNow() } }
    /** CPU-heavy (voxel carving + meshing); runs on the IO dispatcher under the library lock. */
    suspend fun generateModelDraft(id: String, sideFacesRight: Boolean) = io { library.generateModelDraft(id, sideFacesRight).also { reloadNow() } }
    suspend fun deleteModelDraft(id: String, draftId: String) = io { library.deleteModelDraft(id, draftId).also { reloadNow() } }
    suspend fun useModelDraft(id: String, draftId: String) = io { library.useModelDraft(id, draftId).also { reloadNow() } }
    // Identity (source of truth): every call here is made from an explicit user action with a confirmation.
    suspend fun lockIdentity(id: String) = io { library.lockIdentity(id, confirmedByUser = true).also { reloadNow() } }
    suspend fun setPalette(id: String, palette: List<PaletteColor>) = io { library.setPalette(id, palette).also { reloadNow() } }
    suspend fun setChecklist(id: String, items: List<String>) = io { library.setChecklist(id, items).also { reloadNow() } }
    suspend fun addIdentityCloseUp(id: String, uri: Uri, label: String) = io { open(uri) { i, n -> library.addIdentityCloseUp(id, i, n, label) }.also { reloadNow() } }
    suspend fun changeLockedVersion(id: String, v: Int) = io { library.changeLockedVersion(id, v, confirmedByUser = true).also { reloadNow() } }
    suspend fun unlockIdentity(id: String) = io { library.unlockIdentity(id, confirmedByUser = true).also { reloadNow() } }
    suspend fun setIdentitySource(id: String, sourceId: String?) = io { library.setIdentitySource(id, sourceId).also { reloadNow() } }
    /** Re-reads and hashes every identity file (can take a few seconds for large originals). */
    suspend fun verifyIdentity(id: String) = io { library.verifyIdentity(id) }
    /** Model analysis (read-only). */
    suspend fun analyzeModel(file: File) = io { studio.unwritten.core.character.ModelAnalyzer.analyze(file) }
    /** Copies the model file byte for byte to a document the user chose and checks the copy's SHA-256. */
    suspend fun exportModel(id: String, target: Uri): String = io {
        val c = library.require(id)
        val m = c.model ?: throw CharacterException("Character not found", "not_found")
        val src = library.file(c, m.file)
        val out = context.contentResolver.openOutputStream(target, "wt") ?: throw CharacterException("The selected file cannot be opened", "not_found")
        out.use { o -> src.inputStream().use { it.copyTo(o) } }
        val md = java.security.MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(target)?.use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (sha != studio.unwritten.core.util.sha256Hex(src.readBytes())) throw CharacterException("The package could not be checked after writing", "package_check_failed")
        sha
    }
    /** Writes the character package (zip) to a document the user chose, then re-reads it to check every file. */
    suspend fun exportPackage(id: String, target: Uri) = io {
        val c = library.require(id)
        val out = context.contentResolver.openOutputStream(target, "wt") ?: throw CharacterException("The selected file cannot be opened", "not_found")
        val m = out.use { studio.unwritten.core.character.CharacterPackage.write(library, c, it) }
        val check = context.contentResolver.openInputStream(target)?.use { studio.unwritten.core.character.CharacterPackage.verify(it) }
        if (check == null || !check.ok) throw CharacterException("The package could not be checked after writing", "package_check_failed")
        m
    }

    /** Adds a rendered view of the 3D model as a reference image (then usable for drafts and videos). */
    suspend fun addSnapshot(id: String, png: File, view: ReferenceView) = io { png.inputStream().use { library.addReference(id, it, "3d-snapshot.png", view, fromModel = true) }.also { reloadNow() } }

    // 2D cut-out rig (Phase E). Using it in videos and replacing or removing it are confirmed in the UI first.
    suspend fun importRig(id: String, uri: Uri, replaceConfirmed: Boolean) = io { open(uri) { i, n -> library.importRig(id, i, n, replaceConfirmed) }.also { reloadNow() } }
    suspend fun removeRig(id: String) = io { library.removeRig(id, confirmedByUser = true).also { reloadNow() } }
    suspend fun revalidateRig(id: String) = io { library.revalidateRig(id).also { reloadNow() } }
    suspend fun setRigInVideos(id: String, use: Boolean) = io { library.setRigInVideos(id, use, confirmedByUser = true).also { reloadNow() } }
    suspend fun editRigPart(id: String, partId: String, pivotX: Float, pivotY: Float, parent: String?, minAngle: Float, maxAngle: Float) =
        io { library.editRigPart(id, partId, pivotX, pivotY, parent, minAngle, maxAngle).also { reloadNow() } }
    suspend fun saveRigPose(id: String, pose: studio.unwritten.core.character.RigPose) = io { library.saveRigPose(id, pose).also { reloadNow() } }
    suspend fun deleteRigPose(id: String, name: String) = io { library.deleteRigPose(id, name).also { reloadNow() } }
    suspend fun saveRigExpression(id: String, e: studio.unwritten.core.character.RigExpression) = io { library.saveRigExpression(id, e).also { reloadNow() } }
    /** Software-composited preview of the rig in [state]. */
    suspend fun renderRig(id: String, state: studio.unwritten.core.character.RigState, maxDim: Int = 900): android.graphics.Bitmap = withContext(Dispatchers.Default) {
        val p = library.renderRig(id, state, maxDim)
        android.graphics.Bitmap.createBitmap(p.argb, p.width, p.height, android.graphics.Bitmap.Config.ARGB_8888)
    }
    suspend fun exportRigOra(id: String, target: Uri) = io {
        (context.contentResolver.openOutputStream(target, "wt") ?: throw CharacterException("The selected file cannot be opened", "not_found")).use { library.exportRigOra(id, it) }
    }
    suspend fun exportRigSequence(id: String, pose: studio.unwritten.core.model.CharacterPose, expression: studio.unwritten.core.model.CharacterExpression, target: Uri): Int = io {
        (context.contentResolver.openOutputStream(target, "wt") ?: throw CharacterException("The selected file cannot be opened", "not_found")).use { library.exportRigSequence(id, pose, expression, it) }
    }

    fun file(c: LibraryCharacter, rel: String): File = library.file(c, rel)

    private fun <T> open(uri: Uri, block: (java.io.InputStream, String) -> T): T {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "file"
        val input = context.contentResolver.openInputStream(uri) ?: throw CharacterException("The selected file cannot be opened", "not_found")
        return input.use { block(it, name) }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }
}
