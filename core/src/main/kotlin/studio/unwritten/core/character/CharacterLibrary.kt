package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import studio.unwritten.core.channels.CharacterReference
import studio.unwritten.core.channels.ImageProcessor
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.util.StudioJson
import studio.unwritten.core.util.sha256Hex
import java.io.File
import java.io.InputStream
import java.security.SecureRandom

@Serializable
enum class CharacterKind { TWO_D, THREE_D }

/** One processed image of a draft or approved version (paths relative to the character directory). */
@Serializable
data class CharacterImage(val view: ReferenceView, val file: String, val width: Int, val height: Int, val hasAlpha: Boolean, val sha256: String)

/** A candidate prepared from the references with one recipe. Drafts are never used in videos until approved. */
@Serializable
data class CharacterDraft(val id: String, val createdAt: Long, val recipe: DraftRecipe, val images: List<CharacterImage>)

/** An approved, frozen version. Its files are copies, so later drafts or reference changes never alter it. */
@Serializable
data class CharacterVersion(val version: Int, val draftId: String, val approvedAt: Long, val recipe: DraftRecipe, val images: List<CharacterImage>)

@Serializable
enum class ModelOrigin { IMPORTED, GENERATED }

/** The character's 3D model: an imported file (stored byte-for-byte) or an approved reconstruction from images. */
@Serializable
data class CharacterModel(
    val file: String, val sourceName: String, val sha256: String, val bytes: Long, val info: ModelInfo, val importedAt: Long,
    val origin: ModelOrigin = ModelOrigin.IMPORTED,
    val report: ReconstructionReport? = null,
)

/** One picture used for 3D reconstruction (paths relative to the character directory). */
@Serializable
data class ModelInput(
    val id: String, val view: TurnaroundView, val file: String, val width: Int, val height: Int, val sourceName: String,
    /** Set when the picture was cut out of a multi-view sheet; [sheetFile] keeps the uploaded sheet. */
    val sheetFile: String? = null, val addedAt: Long,
)

/** A generated 3D model awaiting review. Never used until the user approves it. */
@Serializable
data class ModelDraft(val id: String, val createdAt: Long, val file: String, val bytes: Long, val info: ModelInfo, val report: ReconstructionReport, val sideFacesRight: Boolean, val inputIds: List<String>)

@Serializable
data class LibraryCharacter(
    val id: String,
    val name: String,
    val kind: CharacterKind,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    val references: List<CharacterReference> = emptyList(),
    val drafts: List<CharacterDraft> = emptyList(),
    val versions: List<CharacterVersion> = emptyList(),
    /** Version used for new videos; null until the user approves one. */
    val activeVersion: Int? = null,
    val model: CharacterModel? = null,
    val modelInputs: List<ModelInput> = emptyList(),
    val modelDrafts: List<ModelDraft> = emptyList(),
    /**
     * The channel workspace this character belongs to. Characters are separate per channel: lists, pickers and
     * project creation only use the active channel's own characters. Null only while a channel is being created.
     */
    val ownerChannelId: String? = null,
    /** Set when created from a channel's pre-library character, so migration never runs twice. */
    val migratedFromChannel: String? = null,
) {
    val approved: CharacterVersion? get() = versions.firstOrNull { it.version == activeVersion }
    val isImported get() = model != null
}

/** [code] selects the translated message in the app; the English message is the fallback and the log text. */
class CharacterException(message: String, val code: String = "character_error") : Exception(message)

/**
 * File-based character library: `root/<characterId>/character.json` with `references/`, `drafts/`, `versions/`
 * and `model/` beside it. Uploaded originals are kept byte-for-byte; every processing step writes new files.
 * Nothing is approved, replaced or deleted without an explicit call made from a user action.
 */
class CharacterLibrary(val root: File, private val images: ImageProcessor, private val pixels: PixelIO) {
    init { root.mkdirs() }

    companion object {
        private val ID = Regex("^chr_[a-z0-9]{12}$")
        const val MAX_IMAGE_BYTES = 40L * 1024 * 1024
        const val WORKING_MAX = 1600
        private val rnd = SecureRandom()
        private fun token() = (1..12).map { "abcdefghijklmnopqrstuvwxyz0123456789"[rnd.nextInt(36)] }.joinToString("")
        fun isValidId(id: String) = ID.matches(id)
    }

    fun dir(id: String): File {
        if (!isValidId(id)) throw CharacterException("Invalid character id")
        val d = File(root, id)
        if (d.canonicalFile.parentFile != root.canonicalFile) throw CharacterException("Invalid character path")
        return d
    }

    fun file(c: LibraryCharacter, relative: String) = File(dir(c.id), relative)

    fun list(): List<LibraryCharacter> = root.listFiles { f -> f.isDirectory && isValidId(f.name) }.orEmpty()
        .mapNotNull { runCatching { get(it.name) }.getOrNull() }.sortedWith(compareBy({ it.createdAt }, { it.id }))

    fun get(id: String): LibraryCharacter? = File(dir(id), "character.json").takeIf { it.exists() }
        ?.let { StudioJson.decodeFromString(LibraryCharacter.serializer(), it.readText()) }

    fun require(id: String) = get(id) ?: throw CharacterException("Character not found", "not_found")

    private fun save(c: LibraryCharacter): LibraryCharacter {
        val d = dir(c.id); d.mkdirs()
        val u = c.copy(updatedAt = System.currentTimeMillis())
        val tmp = File(d, "character.json.tmp"); tmp.writeText(StudioJson.encodeToString(LibraryCharacter.serializer(), u))
        val target = File(d, "character.json")
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        return u
    }

    private fun update(id: String, f: (LibraryCharacter) -> LibraryCharacter) = save(f(require(id)).copy(id = id))

    fun create(name: String, kind: CharacterKind, now: Long = System.currentTimeMillis(), migratedFrom: String? = null, ownerChannelId: String? = null): LibraryCharacter {
        val clean = name.trim().ifBlank { throw CharacterException("Character name is required", "name_required") }
        var id: String
        do { id = "chr_" + token() } while (File(root, id).exists())
        val created = maxOf(now, (list().maxOfOrNull { it.createdAt } ?: Long.MIN_VALUE) + 1)
        return save(LibraryCharacter(id, clean, kind, created, migratedFromChannel = migratedFrom, ownerChannelId = ownerChannelId))
    }

    /** The characters of one channel workspace. */
    fun listForChannel(channelId: String): List<LibraryCharacter> = list().filter { it.ownerChannelId == channelId }

    fun setOwner(id: String, channelId: String?) = update(id) { it.copy(ownerChannelId = channelId) }

    /**
     * Independent copy of a character (all its files) owned by [channelId]: used when a channel is duplicated and
     * when separating a character that several channels shared before characters belonged to one channel.
     */
    fun copyForChannel(id: String, channelId: String, name: String? = null): LibraryCharacter {
        val src = require(id)
        var newId: String
        do { newId = "chr_" + token() } while (File(root, newId).exists())
        val to = File(root, newId)
        dir(id).listFiles().orEmpty().filter { it.name != "character.json" && !it.name.endsWith(".tmp") && !it.name.endsWith(".new") }
            .forEach { it.copyRecursively(File(to, it.name), overwrite = true) }
        val created = maxOf(System.currentTimeMillis(), (list().maxOfOrNull { it.createdAt } ?: Long.MIN_VALUE) + 1)
        return save(src.copy(id = newId, name = name ?: src.name, createdAt = created, ownerChannelId = channelId, migratedFromChannel = null))
    }

    fun rename(id: String, name: String) = update(id) { it.copy(name = name.trim().ifBlank { throw CharacterException("Character name is required", "name_required") }) }

    /** Deletes the character and only its own files. Projects keep their own copies of the images they used. */
    fun delete(id: String, confirmedByUser: Boolean) {
        if (!confirmedByUser) throw CharacterException("Deleting a character requires confirmation")
        dir(id).deleteRecursively()
    }

    // ------------------------------------------------------------------ references

    private fun copyChecked(input: InputStream, out: File, limit: Long): Long {
        out.parentFile.mkdirs()
        var total = 0L
        out.outputStream().use { o ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf); if (n < 0) break
                total += n
                if (total > limit) { o.close(); out.delete(); throw CharacterException("The file is too large", "file_too_large") }
                o.write(buf, 0, n)
            }
        }
        return total
    }

    private fun ext(name: String, fallback: String) = name.substringAfterLast('.', fallback).lowercase().filter { it.isLetterOrDigit() }.take(5).ifBlank { fallback }

    fun addReference(id: String, input: InputStream, sourceName: String, view: ReferenceView): LibraryCharacter {
        require(id)
        val refId = "ref_" + token()
        val refDir = File(dir(id), "references/$refId").apply { mkdirs() }
        val original = File(refDir, "original.${ext(sourceName, "img")}")
        copyChecked(input, original, MAX_IMAGE_BYTES)
        val info = images.inspect(original) ?: run { refDir.deleteRecursively(); throw CharacterException("The selected file is not a supported image", "not_image") }
        if (info.width < 64 || info.height < 64) { refDir.deleteRecursively(); throw CharacterException("The image is too small (minimum 64×64)", "image_too_small") }
        val w = images.makeWorkingCopy(original, File(refDir, "working.png"), WORKING_MAX)
        val ref = CharacterReference(refId, view, "references/$refId/${original.name}", "references/$refId/working.png",
            sha256Hex(original.readBytes()), w.width, w.height, w.hasAlpha, System.currentTimeMillis(), sourceName.take(120))
        return update(id) { it.copy(references = it.references + ref) }
    }

    fun replaceReference(id: String, refId: String, input: InputStream, sourceName: String): LibraryCharacter {
        val old = require(id).references.firstOrNull { it.id == refId } ?: throw CharacterException("Reference not found")
        val added = addReference(id, input, sourceName, old.view).references.last()
        File(dir(id), "references/$refId").deleteRecursively()
        return update(id) { c -> c.copy(references = c.references.filter { it.id != added.id }.map { if (it.id == refId) added else it }) }
    }

    fun setReferenceView(id: String, refId: String, view: ReferenceView) =
        update(id) { c -> c.copy(references = c.references.map { if (it.id == refId) it.copy(view = view) else it }) }

    fun removeReference(id: String, refId: String): LibraryCharacter {
        File(dir(id), "references/$refId").deleteRecursively()
        return update(id) { c -> c.copy(references = c.references.filter { it.id != refId }) }
    }

    // ------------------------------------------------------------------ drafts and approval

    /** Prepares a new draft from all current references with [recipe]. Drafts are never approved automatically. */
    fun generateDraft(id: String, recipe: DraftRecipe): LibraryCharacter {
        val c = require(id)
        if (c.references.isEmpty()) throw CharacterException("Add at least one reference image first", "no_references")
        val draftId = "drf_" + token()
        val ddir = File(dir(id), "drafts/$draftId").apply { mkdirs() }
        val out = c.references.mapIndexed { i, ref ->
            val src = pixels.read(File(dir(id), ref.workingFile), WORKING_MAX) ?: throw CharacterException("A reference image can no longer be read; replace it", "reference_unreadable")
            val p = Cutout.process(src, recipe)
            val f = File(ddir, "${i}_${ref.view.name.lowercase()}.png")
            pixels.writePng(p, f)
            CharacterImage(ref.view, "drafts/$draftId/${f.name}", p.width, p.height, p.argb.any { (it ushr 24) < 250 }, sha256Hex(f.readBytes()))
        }
        return update(id) { it.copy(drafts = it.drafts + CharacterDraft(draftId, System.currentTimeMillis(), recipe, out)) }
    }

    fun deleteDraft(id: String, draftId: String): LibraryCharacter {
        File(dir(id), "drafts/$draftId").deleteRecursively()
        return update(id) { c -> c.copy(drafts = c.drafts.filter { it.id != draftId }) }
    }

    /** Approves one draft as a new version and makes it the active one. Earlier versions stay recoverable. */
    fun approve(id: String, draftId: String): LibraryCharacter {
        val c = require(id)
        val d = c.drafts.firstOrNull { it.id == draftId } ?: throw CharacterException("Draft not found")
        val v = (c.versions.maxOfOrNull { it.version } ?: 0) + 1
        val vdir = File(dir(id), "versions/v$v").apply { mkdirs() }
        val imgs = d.images.map { img ->
            val dst = File(vdir, File(img.file).name)
            File(dir(id), img.file).copyTo(dst, overwrite = true)
            img.copy(file = "versions/v$v/${dst.name}")
        }
        return update(id) { it.copy(versions = it.versions + CharacterVersion(v, draftId, System.currentTimeMillis(), d.recipe, imgs), activeVersion = v) }
    }

    /** Makes an earlier approved version the active one again. */
    fun restoreVersion(id: String, version: Int): LibraryCharacter {
        val c = require(id)
        if (c.versions.none { it.version == version }) throw CharacterException("Version not found")
        return update(id) { it.copy(activeVersion = version) }
    }

    /** Deletes an approved version that is not the active one. */
    fun deleteVersion(id: String, version: Int): LibraryCharacter {
        val c = require(id)
        if (c.activeVersion == version) throw CharacterException("The version in use cannot be deleted; make another version active first", "version_in_use")
        File(dir(id), "versions/v$version").deleteRecursively()
        return update(id) { it.copy(versions = it.versions.filter { v -> v.version != version }) }
    }

    // ------------------------------------------------------------------ 3D models

    /** Imports a glTF 2.0 / GLB / VRM model byte-for-byte after validating it. Replaces a previous model of this character. */
    fun importModel(id: String, input: InputStream, sourceName: String): LibraryCharacter {
        require(id)
        val staging = File(dir(id), "model.new").apply { deleteRecursively(); mkdirs() }
        val e = ext(sourceName, "glb").let { if (it in setOf("glb", "gltf", "vrm")) it else "glb" }
        val f = File(staging, "model.$e")
        try { copyChecked(input, f, ModelFiles.MAX_BYTES) } catch (ex: CharacterException) { staging.deleteRecursively(); throw CharacterException("The model is larger than 200 MB", "model_too_large") }
        val info = try { ModelFiles.inspect(f, sourceName) } catch (ex: ModelException) { staging.deleteRecursively(); throw CharacterException(ex.message ?: "Invalid model", ex.code) }
        val final = File(dir(id), "model"); final.deleteRecursively()
        if (!staging.renameTo(final)) { staging.copyRecursively(final, overwrite = true); staging.deleteRecursively() }
        val stored = File(final, f.name)
        return update(id) { it.copy(kind = CharacterKind.THREE_D, model = CharacterModel("model/${stored.name}", sourceName.take(120), sha256Hex(stored.readBytes()), stored.length(), info, System.currentTimeMillis())) }
    }

    // ------------------------------------------------------------------ 3D from reference images

    /** Adds one picture of a single view (front, side or back) for 3D reconstruction. */
    fun addModelInput(id: String, input: InputStream, sourceName: String, view: TurnaroundView): LibraryCharacter {
        val (orig, px) = readUpload(id, input, sourceName)
        try {
            val inp = storeModelInput(id, px, view, sourceName, null)
            return update(id) { c -> c.copy(modelInputs = c.modelInputs.map { if (view != TurnaroundView.UNUSED && it.view == view) it.copy(view = TurnaroundView.UNUSED) else it } + inp) }
        } finally { orig.delete() }
    }

    /**
     * Adds a turnaround sheet (several views side by side): it is split into one picture per figure, which are
     * given default roles (front, side, back from left to right) that the user can change.
     */
    fun addModelSheet(id: String, input: InputStream, sourceName: String): LibraryCharacter {
        val (orig, px) = readUpload(id, input, sourceName, 2400)
        val sheetDir = File(dir(id), "model_inputs/sheets").apply { mkdirs() }
        val sheet = File(sheetDir, "sheet_${token()}.${ext(sourceName, "img")}")
        orig.copyTo(sheet); orig.delete()
        val crops = SheetSplitter.split(px)
        if (crops.isEmpty()) { sheet.delete(); throw CharacterException("No figure could be found on the sheet", "sheet_no_figures") }
        val roles = SheetSplitter.defaultViews(crops.size)
        val rel = "model_inputs/sheets/${sheet.name}"
        val added = crops.mapIndexed { i, c -> storeModelInput(id, c, roles[i], "$sourceName #${i + 1}", rel) }
        // a newly added view replaces an earlier one of the same role, so roles stay unique
        val usedRoles = added.map { it.view }.filter { it != TurnaroundView.UNUSED }.toSet()
        return update(id) { c -> c.copy(modelInputs = c.modelInputs.map { if (it.view in usedRoles) it.copy(view = TurnaroundView.UNUSED) else it } + added) }
    }

    private fun readUpload(id: String, input: InputStream, sourceName: String, maxDim: Int = WORKING_MAX): Pair<File, Pixels> {
        require(id)
        val tmp = File(dir(id), "model_inputs/upload_${token()}.${ext(sourceName, "img")}")
        copyChecked(input, tmp, MAX_IMAGE_BYTES)
        val info = images.inspect(tmp)
        if (info == null) {
            val head = tmp.inputStream().use { s -> ByteArray(64).let { b -> b.copyOf(maxOf(0, s.read(b))) } }
            tmp.delete()
            val kind = ModelFiles.sniff(head)
            if (kind == FileKind.GLB || kind == FileKind.JSON_TEXT || kind == FileKind.FBX || kind == FileKind.OBJ)
                throw CharacterException("This is a 3D model file, not a picture. Use “Import 3D model” for model files.", "input_is_model")
            throw CharacterException("The selected file is not a supported image", "not_image")
        }
        if (info.width < 64 || info.height < 64) { tmp.delete(); throw CharacterException("The image is too small (minimum 64×64)", "image_too_small") }
        val work = File(tmp.parentFile, tmp.nameWithoutExtension + "_w.png")
        try {
            images.makeWorkingCopy(tmp, work, maxDim)
            val px = pixels.read(work, maxDim) ?: throw CharacterException("The selected file is not a supported image", "not_image")
            return tmp to px
        } catch (e: Exception) { tmp.delete(); throw e } finally { work.delete() }
    }

    private fun storeModelInput(id: String, px: Pixels, view: TurnaroundView, sourceName: String, sheet: String?): ModelInput {
        val inId = "min_" + token()
        val f = File(dir(id), "model_inputs/$inId.png")
        pixels.writePng(px, f)
        return ModelInput(inId, view, "model_inputs/${f.name}", px.width, px.height, sourceName.take(120), sheet, System.currentTimeMillis())
    }

    /** Assigns a role to a picture; another picture holding that role becomes unused (one picture per role). */
    fun setModelInputView(id: String, inputId: String, view: TurnaroundView) = update(id) { c ->
        if (c.modelInputs.none { it.id == inputId }) throw CharacterException("Picture not found")
        c.copy(modelInputs = c.modelInputs.map { when { it.id == inputId -> it.copy(view = view); view != TurnaroundView.UNUSED && it.view == view -> it.copy(view = TurnaroundView.UNUSED); else -> it } })
    }

    fun removeModelInput(id: String, inputId: String): LibraryCharacter {
        val c = require(id)
        val inp = c.modelInputs.firstOrNull { it.id == inputId } ?: return c
        File(dir(id), inp.file).delete()
        val remaining = c.modelInputs.filter { it.id != inputId }
        inp.sheetFile?.takeIf { s -> remaining.none { it.sheetFile == s } }?.let { File(dir(id), it).delete() }
        return update(id) { it.copy(modelInputs = it.modelInputs.filter { m -> m.id != inputId }) }
    }

    /**
     * Reconstructs a textured 3D model from the assigned front/side/back pictures (see [ThreeViewModeler]) and
     * stores it as a draft. The character's current model is not touched.
     */
    fun generateModelDraft(id: String, sideFacesRight: Boolean, resolution: Int = 160): LibraryCharacter {
        val c = require(id)
        val byView = c.modelInputs.filter { it.view != TurnaroundView.UNUSED }.associateBy { it.view }
        if (TurnaroundView.FRONT !in byView) throw CharacterException("Choose which picture shows the front", "no_front_view")
        val views = byView.mapValues { (_, inp) -> pixels.read(File(dir(id), inp.file), 4096) ?: throw CharacterException("A picture can no longer be read; replace it", "reference_unreadable") }
        val result = try {
            ThreeViewModeler.build(views, sideFacesRight, resolution) { p -> val t = File(dir(id), "model_inputs/tex_${token()}.png"); try { pixels.writePng(p, t); t.readBytes() } finally { t.delete() } }
        } catch (e: ModelException) { throw CharacterException(e.message ?: "3D reconstruction failed", e.code) }
        val draftId = "mdr_" + token()
        val ddir = File(dir(id), "model_drafts/$draftId").apply { mkdirs() }
        val f = File(ddir, "model.glb"); f.writeBytes(result.glb)
        val info = try { ModelFiles.inspect(f, f.name) } catch (e: ModelException) { ddir.deleteRecursively(); throw CharacterException("The generated model failed validation: ${e.message}", "generated_invalid") }
        val draft = ModelDraft(draftId, System.currentTimeMillis(), "model_drafts/$draftId/model.glb", f.length(), info, result.report, sideFacesRight, byView.values.map { it.id })
        return update(id) { it.copy(modelDrafts = it.modelDrafts + draft) }
    }

    fun deleteModelDraft(id: String, draftId: String): LibraryCharacter {
        File(dir(id), "model_drafts/$draftId").deleteRecursively()
        return update(id) { c -> c.copy(modelDrafts = c.modelDrafts.filter { it.id != draftId }) }
    }

    /** The user's explicit approval: the draft becomes the character's 3D model (replacing any previous one). */
    fun useModelDraft(id: String, draftId: String): LibraryCharacter {
        val c = require(id)
        val d = c.modelDrafts.firstOrNull { it.id == draftId } ?: throw CharacterException("Draft not found")
        val staging = File(dir(id), "model.new").apply { deleteRecursively(); mkdirs() }
        val f = File(staging, "model.glb")
        File(dir(id), d.file).copyTo(f, overwrite = true)
        val final = File(dir(id), "model"); final.deleteRecursively()
        if (!staging.renameTo(final)) { staging.copyRecursively(final, overwrite = true); staging.deleteRecursively() }
        val stored = File(final, "model.glb")
        return update(id) { it.copy(kind = CharacterKind.THREE_D, model = CharacterModel("model/model.glb", "3D from reference images", sha256Hex(stored.readBytes()), stored.length(), d.info, System.currentTimeMillis(), ModelOrigin.GENERATED, d.report)) }
    }

    fun removeModel(id: String): LibraryCharacter {
        File(dir(id), "model").deleteRecursively()
        return update(id) { it.copy(model = null) }
    }

    /**
     * Turns a channel's pre-library character (its uploaded references) into a library character. The
     * images become references and an approved version 1 identical to what the channel used, so existing
     * videos and new ones look the same. Safe to call repeatedly.
     */
    fun migrateFromChannel(channelId: String, name: String, refs: List<Pair<CharacterReference, Pair<File, File>>>): LibraryCharacter {
        list().firstOrNull { it.migratedFromChannel == channelId }?.let { return it }
        var c = create(name.ifBlank { "Character" }, CharacterKind.TWO_D, migratedFrom = channelId, ownerChannelId = channelId)
        val newRefs = refs.map { (ref, files) ->
            val (orig, work) = files
            val rd = File(dir(c.id), "references/${ref.id}").apply { mkdirs() }
            val o = File(rd, orig.name); orig.copyTo(o, overwrite = true)
            val w = File(rd, "working.png"); work.copyTo(w, overwrite = true)
            ref.copy(originalFile = "references/${ref.id}/${o.name}", workingFile = "references/${ref.id}/working.png")
        }
        c = update(c.id) { it.copy(references = newRefs) }
        val draftId = "drf_" + token()
        val vdir = File(dir(c.id), "versions/v1").apply { mkdirs() }
        val imgs = newRefs.mapIndexed { i, r ->
            val dst = File(vdir, "${i}_${r.view.name.lowercase()}.png"); File(dir(c.id), r.workingFile).copyTo(dst, overwrite = true)
            CharacterImage(r.view, "versions/v1/${dst.name}", r.width, r.height, r.hasAlpha, sha256Hex(dst.readBytes()))
        }
        return update(c.id) { it.copy(versions = listOf(CharacterVersion(1, draftId, System.currentTimeMillis(), DraftRecipe(DraftStyle.ORIGINAL, note = "Migrated from the channel's uploaded image"), imgs)), activeVersion = 1) }
    }
}
