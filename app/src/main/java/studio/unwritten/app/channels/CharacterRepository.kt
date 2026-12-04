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
    suspend fun approve(id: String, draftId: String) = io { library.approve(id, draftId).also { reloadNow() } }
    suspend fun restoreVersion(id: String, v: Int) = io { library.restoreVersion(id, v).also { reloadNow() } }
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
    /** Adds a rendered view of the 3D model as a reference image (then usable for drafts and videos). */
    suspend fun addSnapshot(id: String, png: File, view: ReferenceView) = io { png.inputStream().use { library.addReference(id, it, "3d-snapshot.png", view) }.also { reloadNow() } }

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
