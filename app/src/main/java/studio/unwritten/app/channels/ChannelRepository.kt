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
import studio.unwritten.app.data.Settings
import studio.unwritten.core.channels.*
import studio.unwritten.core.model.Language
import java.io.File

/**
 * App-side access to the channels: an observable list plus the active channel, with every disk operation
 * on the IO dispatcher and serialised (one writer at a time). All files stay in the app's private storage.
 */
class ChannelRepository(private val context: Context, val store: ChannelStore, private val settings: Settings, private val characters: CharacterRepository,
                        private val projects: studio.unwritten.core.pipeline.ProjectStore? = null) {
    private val lock = Mutex()
    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels
    private val _active = MutableStateFlow<Channel?>(null)
    val active: StateFlow<Channel?> = _active
    private val _ready = MutableStateFlow(false)
    /** True once the first load (and the one-time migration) has finished. */
    val ready: StateFlow<Boolean> = _ready

    private fun reload() {
        _channels.value = store.list()
        _active.value = store.active()
    }

    /** Loads channels; on first run of this version, turns the previous single-channel settings into a channel. */
    suspend fun init() = io {
        migrateLegacy()
        migrateCharactersToLibrary()
        // Every character and project belongs to exactly one channel workspace (non-destructive; only unowned data changes).
        projects?.let { p -> runCatching { Workspaces.separate(store, characters.library, p) }.onFailure { android.util.Log.w("Unwritten", "workspace separation", it) } }
        reload()
        characters.reloadNow()
        _ready.value = true
    }

    /**
     * Channels that had their own uploaded character before the Character Library existed get a library
     * character with the same images (approved as version 1) and are assigned to it. Channel files are kept.
     * Repeatable: a channel is only migrated once (tracked on the character).
     */
    private fun migrateCharactersToLibrary() {
        val lib = characters.library
        for (ch in store.list()) {
            val c = ch.character
            if (c.libraryId != null || c.references.isEmpty()) continue
            val refs = c.references.mapNotNull { r ->
                val o = store.originalFile(ch, r); val w = store.workingFile(ch, r)
                if (o.isFile && w.isFile) r to (o to w) else null
            }
            if (refs.isEmpty()) continue
            val lc = runCatching { lib.migrateFromChannel(ch.id, c.name.ifBlank { ch.name }, refs) }.getOrNull() ?: continue
            store.update(ch.id) { it.copy(character = it.character.copy(libraryId = lc.id)) }
        }
    }

    /**
     * Version 0.1 had one global voice setup and one built-in presenter. They become the first channel so
     * nothing the user configured is lost. Runs once; deleting every channel later does not bring it back.
     */
    private fun migrateLegacy() {
        if (settings.channelsMigrated) return
        // Only an installation that already had a configuration gets a migrated channel; a fresh install starts empty.
        val hadLegacySetup = settings.legacyVoiceSettings() != null || File(context.filesDir, "projects").listFiles().orEmpty().isNotEmpty()
        if (store.list().isEmpty() && hadLegacySetup) {
            val legacyVoice = settings.legacyVoiceSettings()
            val spec = settings.approvedCharacter()
            store.create("UNWRITTEN") {
                it.copy(
                    description = "",
                    language = legacyVoice?.language ?: Language.EN,
                    voice = legacyVoice?.toChannelVoice() ?: it.voice,
                    character = it.character.copy(mode = if (settings.defaults.characterEnabled) CharacterMode.BUILTIN else CharacterMode.NONE, builtin = spec.copy(approved = true)),
                    targetMinutes = settings.defaults.targetMinutes,
                )
            }
        }
        settings.channelsMigrated = true
    }

    suspend fun create(name: String, description: String): Channel = io { store.create(name) { it.copy(description = description.trim()) }.also { reload() } }
    suspend fun update(id: String, change: (Channel) -> Channel): Channel = io { store.update(id) { change(it).copy(updatedAt = System.currentTimeMillis()) }.also { reload() } }
    suspend fun setActive(id: String) = io { store.setActive(id); reload() }
    /** The copy is a separate workspace: it gets its own copy of the character, never a shared one. */
    suspend fun duplicate(id: String, newName: String): Channel = io {
        var copy = store.duplicate(id, newName)
        copy.character.libraryId?.let { cid -> characters.library.get(cid)?.let { c ->
            val own = characters.library.copyForChannel(c.id, copy.id)
            copy = store.update(copy.id) { it.copy(character = it.character.copy(libraryId = own.id)) }
        } }
        characters.reloadNow(); reload(); copy
    }
    suspend fun setBanner(id: String, uri: Uri): Channel = io { open(uri) { input, name -> store.setBanner(id, input, name) }.also { reload() } }
    suspend fun removeBanner(id: String): Channel = io { store.removeBanner(id).also { reload() } }
    /** Makes one of the channel's own library characters its default character (an explicit user choice). */
    suspend fun assignCharacter(id: String, characterId: String?): Channel = io {
        // Only this channel's own characters can be its default; an unowned one (made in the wizard) becomes this channel's.
        characterId?.let { cid -> characters.library.get(cid)?.let { c ->
            if (c.ownerChannelId != null && c.ownerChannelId != id) throw ChannelException("This character belongs to another channel")
            if (c.ownerChannelId == null) { characters.library.setOwner(cid, id); characters.reloadNow() }
        } }
        store.update(id) { it.copy(character = it.character.copy(libraryId = characterId, mode = if (characterId != null) CharacterMode.REFERENCE_IMAGE else if (it.character.mode == CharacterMode.REFERENCE_IMAGE) CharacterMode.BUILTIN else it.character.mode)) }.also { reload() }
    }
    /** Creates a channel from a complete configuration (the wizard), returning it. */
    suspend fun createFull(draft: Channel): Channel = io { store.create(draft.name) { draft.copy(id = it.id, createdAt = it.createdAt, updatedAt = it.createdAt) }.also { reload() } }
    fun bannerFile(ch: Channel): File? = store.resolve(ch, ch.bannerFile)
    /**
     * Deletes the channel's settings, logo and banner (confirmed by the user). Nothing else is lost: its projects,
     * videos and characters move to the channel that becomes active, as the confirmation dialog says.
     */
    suspend fun delete(id: String) = io {
        store.delete(id, confirmedByUser = true)
        projects?.let { p -> runCatching { Workspaces.separate(store, characters.library, p) }.onFailure { android.util.Log.w("Unwritten", "workspace separation", it) } }
        characters.reloadNow(); reload()
    }
    suspend fun setLogo(id: String, uri: Uri): Channel = io { open(uri) { input, name -> store.setLogo(id, input, name) }.also { reload() } }
    suspend fun removeLogo(id: String): Channel = io { store.removeLogo(id).also { reload() } }
    suspend fun addReference(id: String, uri: Uri, view: ReferenceView): Channel = io { open(uri) { input, name -> store.addCharacterReference(id, input, name, view) }.also { reload() } }
    suspend fun replaceReference(id: String, refId: String, uri: Uri): Channel = io { open(uri) { input, name -> store.replaceCharacterReference(id, refId, input, name) }.also { reload() } }
    suspend fun removeReference(id: String, refId: String): Channel = io { store.removeCharacterReference(id, refId).also { reload() } }

    fun logoFile(ch: Channel): File? = store.resolve(ch, ch.logoFile)
    fun workingFile(ch: Channel, ref: CharacterReference): File = store.workingFile(ch, ref)

    private fun <T> open(uri: Uri, block: (java.io.InputStream, String) -> T): T {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "image"
        val input = context.contentResolver.openInputStream(uri) ?: throw ChannelException("The selected file cannot be opened")
        return input.use { block(it, name) }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }
}
