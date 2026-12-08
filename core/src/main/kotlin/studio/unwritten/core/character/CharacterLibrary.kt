package studio.unwritten.core.character

import studio.unwritten.core.model.CharacterExpression
import studio.unwritten.core.model.CharacterPose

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
data class CharacterImage(
    val view: ReferenceView, val file: String, val width: Int, val height: Int, val hasAlpha: Boolean, val sha256: String,
    /** How the image was made (absent on images made before this was recorded). */
    val source: ImageSource? = null,
)

/** Where a draft image's pixels came from and what processing reported. */
@Serializable
data class ImageSource(
    /** True when made from the uploaded original (full quality); false when from the reduced working copy. */
    val fromOriginal: Boolean,
    /** Size of the source image (orientation applied): the uploaded original, or the working copy when that was used. */
    val sourceWidth: Int, val sourceHeight: Int,
    val cutout: CutoutReport? = null,
)

/** A candidate prepared from the references with one recipe. Drafts are never used in videos until approved. */
@Serializable
data class CharacterDraft(val id: String, val createdAt: Long, val recipe: DraftRecipe, val images: List<CharacterImage>, val identity: IdentityLink? = null)

/** An approved, frozen version. Its files are copies, so later drafts or reference changes never alter it. */
@Serializable
data class CharacterVersion(
    val version: Int, val draftId: String, val approvedAt: Long, val recipe: DraftRecipe, val images: List<CharacterImage>, val identity: IdentityLink? = null,
    /** The identity review made before approval (checklist answers and palette match), when there was one. */
    val review: IdentityReview? = null,
)

/** What the reviewer sees before approving a draft: the identity it is compared with and the palette match. */
data class DraftReviewData(
    /** The character whose locked identity applies (this one, or the one it follows). */
    val identityOwner: LibraryCharacter,
    val link: IdentityLink,
    val revision: IdentityRevision,
    /** Files of the locked version's images (absolute), to show side by side with the draft. */
    val identityImages: List<File>,
    val palette: List<PaletteMatch>,
)

@Serializable
enum class ModelOrigin { IMPORTED, GENERATED }

/** The character's 3D model: an imported file (stored byte-for-byte) or an approved reconstruction from images. */
@Serializable
data class CharacterModel(
    val file: String, val sourceName: String, val sha256: String, val bytes: Long, val info: ModelInfo, val importedAt: Long,
    val origin: ModelOrigin = ModelOrigin.IMPORTED,
    val report: ReconstructionReport? = null,
    /** The identity this model was made from or checked against (lineage). */
    val identity: IdentityLink? = null,
)

/** One picture used for 3D reconstruction (paths relative to the character directory). */
@Serializable
data class ModelInput(
    val id: String, val view: TurnaroundView, val file: String, val width: Int, val height: Int, val sourceName: String,
    /** Set when the picture was cut out of a multi-view sheet; [sheetFile] keeps the uploaded sheet. */
    val sheetFile: String? = null, val addedAt: Long,
    /** Background problems that affect the silhouette, found when the picture was added. */
    val warnings: List<CutoutWarning> = emptyList(),
)

/** A generated 3D model awaiting review. Never used until the user approves it. */
@Serializable
data class ModelDraft(val id: String, val createdAt: Long, val file: String, val bytes: Long, val info: ModelInfo, val report: ReconstructionReport, val sideFacesRight: Boolean, val inputIds: List<String>, val identity: IdentityLink? = null)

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
    /**
     * This character's own locked identity (source of truth), with its full revision history. Changed only by the
     * identity functions of [CharacterLibrary]; the copy in character.json is restored from the write-once
     * revision files when they differ.
     */
    val identity: CharacterIdentity? = null,
    /** Another character whose locked identity this one follows (e.g. a 3D character made from THE UNWRITTEN 2D). */
    val identitySource: String? = null,
    /** The 2D cut-out rig made from the user's layered artwork, if any (files under `rig/`). */
    val rig: CharacterRig? = null,
) {
    val approved: CharacterVersion? get() = versions.firstOrNull { it.version == activeVersion }
    /** The approved version locked as the source of truth, while the identity is locked. */
    val lockedVersion: Int? get() = identity?.takeIf { it.locked }?.current?.approvedVersion
    val isImported get() = model != null
}

/** [code] selects the translated message in the app; the English message is the fallback and the log text. */
class CharacterException(message: String, val code: String = "character_error") : Exception(message)

/**
 * File-based character library: `root/<characterId>/character.json` with `references/`, `drafts/`, `versions/`
 * and `model/` beside it. Uploaded originals are kept byte-for-byte; every processing step writes new files.
 * Nothing is approved, replaced or deleted without an explicit call made from a user action.
 */
class CharacterLibrary(
    val root: File, private val images: ImageProcessor, private val pixels: PixelIO,
    /** Largest long side of new draft images. Drafts are made from the originals and never enlarged. */
    val draftMax: Int = DRAFT_MAX,
) {
    init { root.mkdirs() }

    companion object {
        private val ID = Regex("^chr_[a-z0-9]{12}$")
        private val REV_FILE = Regex("^rev_\\d{4,}\\.json$")
        const val MAX_IMAGE_BYTES = 40L * 1024 * 1024
        const val WORKING_MAX = 1600
        /** Default long-side limit of new drafts; the app lowers it on devices with little memory. */
        const val DRAFT_MAX = 3072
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
        ?.let { c -> readRevisions(id).takeIf { it.isNotEmpty() }?.let { revs -> c.copy(identity = CharacterIdentity(revs)) } ?: c }

    fun require(id: String) = get(id) ?: throw CharacterException("Character not found", "not_found")

    private fun save(c: LibraryCharacter): LibraryCharacter {
        val d = dir(c.id); d.mkdirs()
        val u = c.copy(updatedAt = System.currentTimeMillis())
        val tmp = File(d, "character.json.tmp"); tmp.writeText(StudioJson.encodeToString(LibraryCharacter.serializer(), u))
        val target = File(d, "character.json")
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        return u
    }

    /** Every ordinary change goes through here; it can never alter the identity (see [appendRevision]). */
    private fun update(id: String, f: (LibraryCharacter) -> LibraryCharacter): LibraryCharacter {
        val old = require(id)
        val new = f(old).copy(id = id)
        if (new.identity != old.identity) throw CharacterException("The locked identity can only be changed by an explicit identity action", "identity_locked")
        return save(new)
    }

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
        if (get(id)?.lockedVersion != null) throw CharacterException("This character's identity is locked. Unlock it before deleting the character.", "identity_locked")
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

    fun addReference(id: String, input: InputStream, sourceName: String, view: ReferenceView, fromModel: Boolean = false): LibraryCharacter {
        require(id)
        val refId = "ref_" + token()
        val refDir = File(dir(id), "references/$refId").apply { mkdirs() }
        val original = File(refDir, "original.${ext(sourceName, "img")}")
        copyChecked(input, original, MAX_IMAGE_BYTES)
        val info = images.inspect(original) ?: run { refDir.deleteRecursively(); throw CharacterException("The selected file is not a supported image", "not_image") }
        if (info.width < 64 || info.height < 64) { refDir.deleteRecursively(); throw CharacterException("The image is too small (minimum 64×64)", "image_too_small") }
        val w = images.makeWorkingCopy(original, File(refDir, "working.png"), WORKING_MAX)
        val ref = CharacterReference(refId, view, "references/$refId/${original.name}", "references/$refId/working.png",
            sha256Hex(original.readBytes()), w.width, w.height, w.hasAlpha, System.currentTimeMillis(), sourceName.take(120), fromModel)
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
        val used = recipe.copy(engine = DraftRecipe.CURRENT_ENGINE)
        val drawings = c.references.filter { !it.isModelSnapshot }
        val sources = if (recipe.includeModelSnapshots || drawings.isEmpty()) c.references else drawings
        val out = sources.mapIndexed { i, ref ->
            // Full quality: the uploaded original (orientation applied), reduced only if larger than draftMax.
            // The working copy is the fallback for originals this device cannot decode at that size.
            val original = File(dir(id), ref.originalFile)
            val full = if (original.exists()) runCatching { pixels.read(original, draftMax) }.getOrNull() else null
            val fromOriginal = full != null
            val decoded = full ?: pixels.read(File(dir(id), ref.workingFile), WORKING_MAX)
                ?: throw CharacterException("A reference image can no longer be read; replace it", "reference_unreadable")
            val src = Resample.downscale(decoded, draftMax)
            val result = Cutout.processWithReport(src, used)
            val p = result.pixels
            val f = File(ddir, "${i}_${ref.view.name.lowercase()}.png")
            pixels.writePng(p, f)
            // The decoder may already reduce a large original; the recorded size is the original's own.
            val size = if (fromOriginal) images.inspect(original)?.let { info ->
                if ((info.width > info.height) != (decoded.width > decoded.height) && info.width != info.height) info.height to info.width else info.width to info.height
            } ?: (decoded.width to decoded.height) else decoded.width to decoded.height
            CharacterImage(ref.view, "drafts/$draftId/${f.name}", p.width, p.height, p.argb.any { (it ushr 24) < 250 }, sha256Hex(f.readBytes()),
                ImageSource(fromOriginal, size.first, size.second, result.report))
        }
        return update(id) { it.copy(drafts = it.drafts + CharacterDraft(draftId, System.currentTimeMillis(), used, out, identityLinkFor(it))) }
    }

    fun deleteDraft(id: String, draftId: String): LibraryCharacter {
        File(dir(id), "drafts/$draftId").deleteRecursively()
        return update(id) { c -> c.copy(drafts = c.drafts.filter { it.id != draftId }) }
    }

    /**
     * Approves one draft as a new version. It becomes the active one, except while the identity is locked: then
     * the locked version stays in use and switching is a separate, explicit [restoreVersion]. Earlier versions stay.
     */
    fun approve(id: String, draftId: String, review: IdentityReview? = null): LibraryCharacter {
        val c = require(id)
        val d = c.drafts.firstOrNull { it.id == draftId } ?: throw CharacterException("Draft not found")
        // While a locked identity has a checklist, approval needs a review that confirms every point.
        effectiveIdentity(c)?.let { (_, ident) ->
            val items = ident.current.checklist
            if (items.isNotEmpty()) {
                val confirmed = review?.checklist?.filter { it.confirmed }?.map { it.item }?.toSet().orEmpty()
                if (!items.all { it in confirmed } || review?.identity != identityLinkFor(c))
                    throw CharacterException("Confirm every point of the identity checklist before approving", "identity_review_needed")
            }
        }
        val v = (c.versions.maxOfOrNull { it.version } ?: 0) + 1
        val vdir = File(dir(id), "versions/v$v").apply { mkdirs() }
        val imgs = d.images.map { img ->
            val dst = File(vdir, File(img.file).name)
            File(dir(id), img.file).copyTo(dst, overwrite = true)
            img.copy(file = "versions/v$v/${dst.name}")
        }
        return update(id) { it.copy(versions = it.versions + CharacterVersion(v, draftId, System.currentTimeMillis(), d.recipe, imgs, d.identity ?: identityLinkFor(it), review),
            activeVersion = if (it.lockedVersion != null) it.activeVersion else v) }
    }

    /** The locked identity that applies to [c]: its own, else the one it follows (only while locked). */
    fun effectiveIdentity(c: LibraryCharacter): Pair<LibraryCharacter, CharacterIdentity>? {
        c.identity?.takeIf { it.locked }?.let { return c to it }
        val src = c.identitySource?.let { get(it) } ?: return null
        return src.identity?.takeIf { it.locked }?.let { src to it }
    }

    /** Everything needed to review [draftId] against the locked identity; null when no identity applies. */
    fun reviewData(id: String, draftId: String): DraftReviewData? {
        val c = require(id)
        val d = c.drafts.firstOrNull { it.id == draftId } ?: throw CharacterException("Draft not found")
        val (owner, ident) = effectiveIdentity(c) ?: return null
        val rev = ident.current
        val link = identityLinkFor(c) ?: return null
        val images = owner.versions.firstOrNull { it.version == rev.approvedVersion }?.images.orEmpty().map { File(dir(owner.id), it.file) }
        val px = d.images.firstOrNull()?.let { pixels.read(File(dir(id), it.file), 1024) }
        val palette = if (px == null) emptyList() else PaletteCheck.check(px, rev.palette)
        return DraftReviewData(owner, link, rev, images, palette)
    }

    /** Whether [link] still describes the current state of its identity. */
    fun lineage(link: IdentityLink): LineageStatus {
        val ident = runCatching { get(link.characterId) }.getOrNull()?.identity
        return LineageStatus(link, ident?.current?.revision, ident?.current?.approvedVersion, ident?.locked == true)
    }

    /**
     * Makes an approved version the active one (used in new videos). While the identity is locked, using a version
     * other than the locked one needs [confirmedByUser]; the locked identity itself does not change.
     */
    fun restoreVersion(id: String, version: Int, confirmedByUser: Boolean = false): LibraryCharacter {
        val c = require(id)
        if (c.versions.none { it.version == version }) throw CharacterException("Version not found")
        if (c.lockedVersion != null && version != c.lockedVersion && !confirmedByUser)
            throw CharacterException("Using a version other than the locked identity needs confirmation", "identity_locked")
        return update(id) { it.copy(activeVersion = version) }
    }

    /** Deletes an approved version that is not the active one. */
    fun deleteVersion(id: String, version: Int): LibraryCharacter {
        val c = require(id)
        if (c.activeVersion == version) throw CharacterException("The version in use cannot be deleted; make another version active first", "version_in_use")
        if (c.lockedVersion == version) throw CharacterException("The locked identity version cannot be deleted", "identity_locked")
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
        return update(id) { it.copy(kind = CharacterKind.THREE_D, model = CharacterModel("model/${stored.name}", sourceName.take(120), sha256Hex(stored.readBytes()), stored.length(), info, System.currentTimeMillis(), identity = identityLinkFor(it))) }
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
        // The 3D silhouette comes from background removal, so its problems are shown on the picture.
        val warnings = runCatching { Cutout.refined(px, 36, removeEnclosed = false).report?.warnings.orEmpty() }.getOrDefault(emptyList())
            .filter { it != CutoutWarning.ENCLOSED_BACKDROP_REMOVED }
        return ModelInput(inId, view, "model_inputs/${f.name}", px.width, px.height, sourceName.take(120), sheet, System.currentTimeMillis(), warnings)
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
        val draft = ModelDraft(draftId, System.currentTimeMillis(), "model_drafts/$draftId/model.glb", f.length(), info, result.report, sideFacesRight, byView.values.map { it.id }, identityLinkFor(c))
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
        return update(id) { it.copy(kind = CharacterKind.THREE_D, model = CharacterModel("model/model.glb", "3D from reference images", sha256Hex(stored.readBytes()), stored.length(), d.info, System.currentTimeMillis(), ModelOrigin.GENERATED, d.report, d.identity)) }
    }

    fun removeModel(id: String): LibraryCharacter {
        File(dir(id), "model").deleteRecursively()
        return update(id) { it.copy(model = null) }
    }

    // ------------------------------------------------------------------ identity (source of truth)

    private fun revFile(id: String, n: Int) = File(dir(id), "identity/rev_%04d.json".format(n))

    /** Revisions from the write-once files, in order. A damaged file is skipped here and reported by [verifyIdentity]. */
    private fun readRevisions(id: String): List<IdentityRevision> =
        File(dir(id), "identity").listFiles { f -> REV_FILE.matches(f.name) }.orEmpty()
            .mapNotNull { f -> runCatching { StudioJson.decodeFromString(IdentityRevision.serializer(), f.readText()) }.getOrNull() }
            .sortedBy { it.revision }

    /**
     * The identity that new drafts, versions and models of [c] are made from: its own locked identity, or the
     * locked identity of the character it follows ([LibraryCharacter.identitySource]). Null when there is none.
     */
    fun identityLinkFor(c: LibraryCharacter): IdentityLink? {
        val owner = if (c.lockedVersion != null) c
            else c.identitySource?.let { src -> runCatching { get(src) }.getOrNull() }?.takeIf { it.lockedVersion != null } ?: return null
        val rev = owner.identity!!.current
        val f = revFile(owner.id, rev.revision)
        return IdentityLink(owner.id, rev.revision, rev.approvedVersion, if (f.exists()) sha256File(f) else "")
    }

    /** Copies [src] into the write-once identity store (named by its SHA-256). An existing file is never replaced. */
    private fun storeIdentityFile(id: String, src: File, role: IdentityFileRole, label: String, sourceName: String, expectedSha: String? = null): IdentityFile {
        val sha = sha256File(src)
        if (expectedSha != null && expectedSha != sha) throw CharacterException("${src.name} changed after it was approved", "identity_damaged")
        val rel = "identity/files/$sha.${ext(src.name, "bin")}"
        val dst = File(dir(id), rel)
        if (dst.exists()) {
            if (sha256File(dst) != sha) throw CharacterException("A stored identity file is damaged", "identity_damaged")
        } else {
            dst.parentFile.mkdirs()
            val tmp = File(dst.parentFile, "$sha.part")
            src.copyTo(tmp, overwrite = true)
            if (sha256File(tmp) != sha || !tmp.renameTo(dst)) { tmp.delete(); throw CharacterException("Could not store an identity file", "identity_damaged") }
            dst.setReadOnly()
        }
        return IdentityFile(role, label.take(60), rel, sha, dst.length(), sourceName.take(120))
    }

    /** The only way the identity changes: a new revision file is written once, then the character is saved. */
    private fun appendRevision(id: String, also: (LibraryCharacter) -> LibraryCharacter = { it }, build: (LibraryCharacter, Int) -> IdentityRevision): LibraryCharacter {
        val c = require(id)
        val n = (c.identity?.revisions?.maxOfOrNull { it.revision } ?: 0) + 1
        val rev = build(c, n).copy(revision = n)
        val f = revFile(id, n)
        if (f.exists()) throw CharacterException("Identity revision $n already exists", "identity_damaged")
        f.parentFile.mkdirs()
        val tmp = File(f.parentFile, f.name + ".part")
        tmp.writeText(StudioJson.encodeToString(IdentityRevision.serializer(), rev))
        if (!tmp.renameTo(f)) { tmp.delete(); throw CharacterException("Could not store the identity revision", "identity_damaged") }
        f.setReadOnly()
        return save(also(c).copy(identity = CharacterIdentity(c.identity?.revisions.orEmpty() + rev)))
    }

    private fun approvedFiles(c: LibraryCharacter, v: CharacterVersion) = v.images.map { img ->
        storeIdentityFile(c.id, File(dir(c.id), img.file), IdentityFileRole.APPROVED_IMAGE, img.view.name, "version ${v.version}", expectedSha = img.sha256)
    }

    private fun referenceFiles(c: LibraryCharacter) = c.references.mapNotNull { r ->
        File(dir(c.id), r.originalFile).takeIf { it.exists() }?.let { storeIdentityFile(c.id, it, IdentityFileRole.ORIGINAL_REFERENCE, r.view.name, r.sourceName) }
    }

    private fun requireLocked(c: LibraryCharacter): IdentityRevision {
        if (c.lockedVersion == null) throw CharacterException("Lock the identity first", "identity_not_locked")
        return c.identity!!.current
    }

    /**
     * Locks the active approved version as the character's permanent identity: its images and the original
     * reference files are copied byte for byte into the identity store. Only on the user's explicit request.
     */
    fun lockIdentity(id: String, confirmedByUser: Boolean, now: Long = System.currentTimeMillis()): LibraryCharacter {
        if (!confirmedByUser) throw CharacterException("Locking the identity requires confirmation")
        val c = require(id)
        if (c.lockedVersion != null) throw CharacterException("The identity is already locked", "identity_locked")
        val v = c.approved ?: throw CharacterException("Approve a version before locking the identity", "identity_needs_approved")
        val prev = c.identity?.current
        val files = approvedFiles(c, v) + referenceFiles(c) + prev?.files.orEmpty().filter { it.role == IdentityFileRole.CLOSE_UP }
        return appendRevision(id) { _, n -> IdentityRevision(n, now, IdentityChange.LOCKED, v.version, files, prev?.palette.orEmpty(), prev?.checklist.orEmpty()) }
    }

    /** Replaces the identity's exact palette (a new revision). */
    fun setPalette(id: String, palette: List<PaletteColor>, now: Long = System.currentTimeMillis()): LibraryCharacter {
        val cur = requireLocked(require(id))
        if (palette.size > 48) throw CharacterException("A palette holds at most 48 colours", "identity_invalid")
        val clean = palette.map { p -> PaletteColor(p.name.trim().take(40).ifBlank { throw CharacterException("Every colour needs a name", "identity_invalid") }, p.argb or (0xFF shl 24)) }
        if (clean == cur.palette) return require(id)
        return appendRevision(id) { _, n -> cur.copy(revision = n, createdAt = now, change = IdentityChange.PALETTE, palette = clean, note = "") }
    }

    /** Replaces the visual identity checklist (a new revision). */
    fun setChecklist(id: String, items: List<String>, now: Long = System.currentTimeMillis()): LibraryCharacter {
        val cur = requireLocked(require(id))
        val clean = items.map { it.trim().take(200) }.filter { it.isNotEmpty() }
        if (clean.size > 60) throw CharacterException("A checklist holds at most 60 items", "identity_invalid")
        if (clean == cur.checklist) return require(id)
        return appendRevision(id) { _, n -> cur.copy(revision = n, createdAt = now, change = IdentityChange.CHECKLIST, checklist = clean, note = "") }
    }

    /** Adds a close-up reference (mask, ornament, palette card…), stored byte for byte (a new revision). */
    fun addIdentityCloseUp(id: String, input: InputStream, sourceName: String, label: String, now: Long = System.currentTimeMillis()): LibraryCharacter {
        val cur = requireLocked(require(id))
        val name = label.trim().ifBlank { throw CharacterException("Name the close-up", "identity_invalid") }
        val tmp = File(dir(id), "identity/incoming.${ext(sourceName, "img")}")
        try {
            copyChecked(input, tmp, MAX_IMAGE_BYTES)
            if (images.inspect(tmp) == null) throw CharacterException("The selected file is not a supported image", "not_image")
            val f = storeIdentityFile(id, tmp, IdentityFileRole.CLOSE_UP, name, sourceName)
            if (cur.files.any { it.sha256 == f.sha256 && it.role == IdentityFileRole.CLOSE_UP }) return require(id)
            return appendRevision(id) { _, n -> cur.copy(revision = n, createdAt = now, change = IdentityChange.CLOSE_UP, files = cur.files + f, note = name) }
        } finally { tmp.delete() }
    }

    /**
     * Makes another approved version the locked identity and the version in use. Explicit, confirmed action only;
     * earlier revisions and their files stay.
     */
    fun changeLockedVersion(id: String, version: Int, confirmedByUser: Boolean, now: Long = System.currentTimeMillis()): LibraryCharacter {
        if (!confirmedByUser) throw CharacterException("Changing the locked identity requires confirmation", "identity_locked")
        val c = require(id)
        val cur = requireLocked(c)
        if (version == cur.approvedVersion) return c
        val v = c.versions.firstOrNull { it.version == version } ?: throw CharacterException("Version not found")
        val files = approvedFiles(c, v) + cur.files.filter { it.role != IdentityFileRole.APPROVED_IMAGE }
        return appendRevision(id, also = { it.copy(activeVersion = version) }) { _, n -> cur.copy(revision = n, createdAt = now, change = IdentityChange.CANONICAL_VERSION, approvedVersion = version, files = files, note = "") }
    }

    /** Ends the lock (a new revision; the history and all stored files remain). Explicit, confirmed action only. */
    fun unlockIdentity(id: String, confirmedByUser: Boolean, now: Long = System.currentTimeMillis()): LibraryCharacter {
        if (!confirmedByUser) throw CharacterException("Unlocking the identity requires confirmation", "identity_locked")
        val cur = requireLocked(require(id))
        return appendRevision(id) { _, n -> cur.copy(revision = n, createdAt = now, change = IdentityChange.UNLOCKED, note = "") }
    }

    /** Lets this character (e.g. a 3D character) follow another character's locked identity, or stop following ([sourceId] null). */
    fun setIdentitySource(id: String, sourceId: String?): LibraryCharacter {
        if (sourceId != null) {
            if (sourceId == id) throw CharacterException("A character cannot follow itself", "identity_invalid")
            if (get(sourceId)?.lockedVersion == null) throw CharacterException("That character has no locked identity", "identity_not_locked")
        }
        return update(id) { it.copy(identitySource = sourceId) }
    }

    /** Re-reads every identity file, every revision file and the locked version's images, comparing SHA-256. */
    fun verifyIdentity(id: String): IdentityCheck {
        val c = require(id)
        val idn = c.identity ?: return IdentityCheck(0, emptyList())
        val problems = ArrayList<String>(); var checked = 0
        val revFiles = File(dir(id), "identity").listFiles { f -> REV_FILE.matches(f.name) }.orEmpty()
        if (revFiles.size != idn.revisions.size) problems += "identity revision files: ${revFiles.size} found, ${idn.revisions.size} readable"
        for (f in idn.revisions.flatMap { it.files }.distinctBy { it.file }) {
            checked++
            val file = File(dir(id), f.file)
            when {
                !file.exists() -> problems += "missing: ${f.file}"
                sha256File(file) != f.sha256 -> problems += "changed: ${f.file}"
            }
        }
        c.versions.firstOrNull { it.version == c.lockedVersion }?.images?.forEach { img ->
            checked++
            val file = File(dir(id), img.file)
            if (!file.exists()) problems += "missing: ${img.file}" else if (sha256File(file) != img.sha256) problems += "changed: ${img.file}"
        }
        return IdentityCheck(checked, problems)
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

    // ------------------------------------------------------------------ 2D cut-out rig (Phase E)

    private fun rigDir(id: String) = File(dir(id), "rig")

    private fun pngBytes(p: Pixels, scratch: File): ByteArray { pixels.writePng(p, scratch); return scratch.readBytes().also { scratch.delete() } }

    /** The image the rig is compared with: the locked identity's approved image, else this character's approved one. */
    private fun rigReference(c: LibraryCharacter): Pair<Pixels?, List<PaletteColor>> {
        val eff = effectiveIdentity(c)
        val (owner, version, palette) = if (eff != null) Triple(eff.first, eff.first.versions.firstOrNull { it.version == eff.second.current.approvedVersion }, eff.second.current.palette)
            else Triple(c, c.approved, emptyList())
        val img = version?.images?.let { imgs -> imgs.firstOrNull { it.view == studio.unwritten.core.channels.ReferenceView.PRIMARY } ?: imgs.firstOrNull() }
        return img?.let { pixels.read(File(dir(owner.id), it.file), 1024) } to palette
    }

    /**
     * Imports layered artwork (OpenRaster, or a ZIP of PNG layers) as this character's cut-out rig. The uploaded
     * file is kept byte for byte; parts are rigged automatically from their names and compared with the locked
     * identity. The rig is not used in videos until the user confirms it. Replacing an existing rig needs
     * [replaceConfirmed].
     */
    fun importRig(id: String, input: InputStream, sourceName: String, replaceConfirmed: Boolean = false, now: Long = System.currentTimeMillis()): LibraryCharacter {
        val c = require(id)
        if (c.rig != null && !replaceConfirmed) throw CharacterException("This character already has a rig; confirm to replace it", "rig_exists")
        val staging = File(dir(id), "rig.new").apply { deleteRecursively(); mkdirs() }
        try {
            val e = ext(sourceName, "zip").let { if (it == "ora") "ora" else "zip" }
            val src = File(staging, "source.$e")
            try { copyChecked(input, src, 200L * 1024 * 1024) } catch (ex: CharacterException) { throw CharacterException("The layer file is larger than 200 MB", "rig_too_large") }
            val scratch = File(staging, "decode.tmp")
            val file = src.inputStream().buffered().use { s ->
                Rigging.readLayers(s) { bytes -> scratch.writeBytes(bytes); pixels.read(scratch, Rigging.MAX_CANVAS).also { scratch.delete() } }
            }
            val layers = file.layers
            var rig = Rigging.autoRig("rig_" + token(), now, sourceName, file.width, file.height, layers)
            // an ORA exported by this app carries its joints, poses and expressions
            file.rigJson?.let { j -> runCatching { StudioJson.decodeFromString(CharacterRig.serializer(), j) }.getOrNull() }?.let { rig = Rigging.restoreFrom(rig, it) }
            File(staging, "parts").mkdirs()
            rig.parts.forEachIndexed { i, p -> pixels.writePng(layers[i].pixels, File(staging, p.file)) }
            val parts = rig.parts.mapIndexed { i, p -> p.id to layers[i].pixels }.toMap()
            val (refPx, palette) = rigReference(c)
            rig = rig.copy(identity = identityLinkFor(c), validation = Rigging.validate(rig, parts, refPx, palette))
            val target = rigDir(id)
            val old = File(dir(id), "rig.old").apply { deleteRecursively() }
            if (target.exists() && !target.renameTo(old)) throw CharacterException("Could not replace the rig")
            if (!staging.renameTo(target)) { old.renameTo(target); throw CharacterException("Could not store the rig") }
            val saved = update(id) { it.copy(rig = rig) }
            old.deleteRecursively()
            return saved
        } finally { staging.deleteRecursively() }
    }

    fun requireRig(c: LibraryCharacter) = c.rig ?: throw CharacterException("This character has no rig", "rig_missing")

    fun rigFile(c: LibraryCharacter, p: RigPart) = File(rigDir(c.id), p.file)

    /** Part images at full resolution, by part id. */
    fun rigParts(c: LibraryCharacter): Map<String, Pixels> = requireRig(c).parts.mapNotNull { p -> pixels.read(rigFile(c, p), Rigging.MAX_CANVAS)?.let { p.id to it } }.toMap()

    private fun updateRig(id: String, f: (CharacterRig) -> CharacterRig) = update(id) { c -> c.copy(rig = f(requireRig(c)).copy(updatedAt = System.currentTimeMillis())) }

    /** Changes a part's joint: pivot, parent and rotation limits. A parent that would make a loop is refused. */
    fun editRigPart(id: String, partId: String, pivotX: Float, pivotY: Float, parent: String?, minAngle: Float, maxAngle: Float) = updateRig(id) { rig ->
        val byId = rig.parts.associateBy { it.id }
        if (partId !in byId) throw CharacterException("Part not found", "rig_part_missing")
        if (parent != null) {
            if (parent !in byId) throw CharacterException("Part not found", "rig_part_missing")
            var cur: String? = parent; var n = 0
            while (cur != null && n++ <= rig.parts.size) { if (cur == partId) throw CharacterException("A part cannot be attached to itself or its own children", "rig_parent_loop"); cur = byId[cur]?.parent }
        }
        val lo = minAngle.coerceIn(-180f, 180f); val hi = maxAngle.coerceIn(-180f, 180f)
        if (lo > hi) throw CharacterException("The lower limit is above the upper limit", "rig_bad_limits")
        rig.copy(parts = rig.parts.map { if (it.id == partId) it.copy(pivotX = pivotX, pivotY = pivotY, parent = parent, minAngle = lo, maxAngle = hi) else it })
    }

    /** Saves a pose (replacing one with the same name); angles are kept within each part's limits. */
    fun saveRigPose(id: String, pose: RigPose) = updateRig(id) { rig ->
        val name = pose.name.trim().ifBlank { throw CharacterException("A pose needs a name", "name_required") }
        rig.copy(poses = rig.poses.filterNot { it.name.equals(name, true) } + RigPose(name, Rigging.clamp(rig, pose.angles)))
    }

    fun deleteRigPose(id: String, name: String) = updateRig(id) { it.copy(poses = it.poses.filterNot { p -> p.name.equals(name, true) }) }

    /** Saves an expression: one variant per group, each of which must exist. */
    fun saveRigExpression(id: String, expression: RigExpression) = updateRig(id) { rig ->
        val name = expression.name.trim().ifBlank { throw CharacterException("An expression needs a name", "name_required") }
        for ((g, v) in expression.variants) if (rig.groups[g]?.none { it.variant == v } != false) throw CharacterException("Unknown variant $g=$v", "rig_variant_missing")
        rig.copy(expressions = rig.expressions.filterNot { it.name.equals(name, true) } + RigExpression(name, expression.variants))
    }

    fun deleteRigExpression(id: String, name: String) = updateRig(id) { it.copy(expressions = it.expressions.filterNot { e -> e.name.equals(name, true) }) }

    /** Compares the rig again with the current identity (after the identity was revised). */
    fun revalidateRig(id: String): LibraryCharacter {
        val c = require(id); val rig = requireRig(c)
        val (refPx, palette) = rigReference(c)
        return updateRig(id) { it.copy(identity = identityLinkFor(c), validation = Rigging.validate(rig, rigParts(c), refPx, palette)) }
    }

    /**
     * Uses the rig (or stops using it) for the presenter in new videos. Turning it on is an explicit user decision
     * ([confirmedByUser]) and needs an approved version; existing projects keep what they were made with.
     */
    fun setRigInVideos(id: String, use: Boolean, confirmedByUser: Boolean = false) = updateRig(id) { rig ->
        if (use && !confirmedByUser) throw CharacterException("Using the rig in videos requires confirmation", "confirmation_required")
        if (use && require(id).approved == null) throw CharacterException("Approve a version of the character first", "rig_needs_approval")
        rig.copy(useInVideos = use)
    }

    /** Removes the rig and its files. The uploaded artwork is part of it, so this needs confirmation. */
    fun removeRig(id: String, confirmedByUser: Boolean): LibraryCharacter {
        if (!confirmedByUser) throw CharacterException("Removing the rig requires confirmation", "confirmation_required")
        requireRig(require(id))
        val c = update(id) { it.copy(rig = null) }
        rigDir(id).deleteRecursively()
        return c
    }

    fun rigJson(rig: CharacterRig) = StudioJson.encodeToString(CharacterRig.serializer(), rig)

    /** OpenRaster export of the rig (layers, merged image, thumbnail and the rig description). */
    fun exportRigOra(id: String, out: java.io.OutputStream) {
        val c = require(id); val rig = requireRig(c); val parts = rigParts(c)
        val scratch = File(dir(id), "export.tmp")
        Rigging.writeOra(rig, { p -> rigFile(c, p).readBytes() }, { px -> pngBytes(px, scratch) }, parts, rigJson(rig), out)
    }

    /** PNG image sequence of a pose and expression (with talking and blinking); returns the frame count. */
    fun exportRigSequence(id: String, pose: CharacterPose, expression: CharacterExpression, out: java.io.OutputStream, seconds: Double = 2.0, fps: Int = 24, maxHeight: Int = 1080): Int {
        val c = require(id); val rig = requireRig(c); val parts = rigParts(c)
        val scratch = File(dir(id), "export.tmp")
        return Rigging.writeSequence(rig, parts, pose, expression, { px -> pngBytes(px, scratch) }, out, seconds, fps, maxHeight)
    }

    /** A rendered preview of the rig in [state] (software compositor), reduced to at most [maxDim]. */
    fun renderRig(id: String, state: RigState, maxDim: Int = 1024): Pixels {
        val c = require(id); val rig = requireRig(c)
        return Rigging.render(rig, rigParts(c), state, minOf(1f, maxDim.toFloat() / maxOf(rig.canvasWidth, rig.canvasHeight)))
    }
}
