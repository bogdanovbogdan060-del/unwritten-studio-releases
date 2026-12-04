package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.channels.*
import studio.unwritten.core.character.*
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.NarrationBuilder
import studio.unwritten.core.pipeline.ProjectStore
import studio.unwritten.core.visual.ScenePlanner
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*

/** JVM pixel IO for tests (the app uses Android Bitmap). */
class TestPixels : PixelIO {
    override fun read(file: File, maxDim: Int): Pixels? {
        val img = runCatching { ImageIO.read(file) }.getOrNull() ?: return null
        val w = img.width; val h = img.height
        return Pixels(w, h, img.getRGB(0, 0, w, h, null, 0, w))
    }
    override fun writePng(p: Pixels, file: File) {
        val img = BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, p.width, p.height, p.argb, 0, p.width)
        file.parentFile.mkdirs(); ImageIO.write(img, "png", file)
    }
}

/** A character on a flat backdrop: body and head in [body], with a backdrop-coloured "hole" fully enclosed by the body. */
fun characterPng(backdrop: Int = 0x2A6FDB, body: Int = 0xD81B8C, w: Int = 300, h: Int = 450): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until h) for (x in 0 until w) {
        val inBody = x in 90..210 && y in 150..420
        val inHead = (x - 150) * (x - 150) + (y - 90) * (y - 90) < 55 * 55
        val hole = x in 140..160 && y in 250..270 // same colour as the backdrop, but enclosed
        img.setRGB(x, y, when { hole -> backdrop; inBody || inHead -> body; else -> backdrop })
    }
    return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
}

/** Smallest valid GLB: one mesh (triangle) with an optional extension list. */
fun glbBytes(extensions: List<String> = emptyList(), version: Int = 2): ByteArray {
    val ext = if (extensions.isEmpty()) "" else ""","extensionsUsed":[${extensions.joinToString(",") { "\"$it\"" }}]"""
    var json = """{"asset":{"version":"2.0"},"buffers":[{"byteLength":36}],"bufferViews":[{"buffer":0,"byteLength":36}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","max":[1,1,0],"min":[0,0,0]}],"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0$ext}"""
    while (json.length % 4 != 0) json += " "
    val bin = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN).apply { floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f).forEach { putFloat(it) } }.array()
    val total = 12 + 8 + json.length + 8 + bin.size
    return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0x46546C67); putInt(version); putInt(total)
        putInt(json.length); putInt(0x4E4F534A); put(json.toByteArray())
        putInt(bin.size); putInt(0x004E4942); put(bin)
    }.array()
}

class CharacterLibraryTest {
    private val tmp: File = Files.createTempDirectory("chars").toFile()
    private fun lib() = CharacterLibrary(File(tmp, "characters"), TestImages(), TestPixels())
    private fun channels() = ChannelStore(File(tmp, "channels"), TestImages())

    @Test fun cutoutRemovesOnlyTheBorderConnectedBackdrop() {
        val src = TestPixels().read(File(tmp, "c.png").apply { writeBytes(characterPng()) }, 2000)!!
        val cut = Cutout.removeBackground(src, 36)
        fun at(p: Pixels, x: Int, y: Int) = p.argb[y * p.width + x]
        assertEquals(0, at(cut, 5, 5) ushr 24, "backdrop corner is transparent")
        assertEquals(0xD81B8C, at(cut, 150, 300) and 0xFFFFFF, "body colour unchanged")
        assertEquals(255, at(cut, 150, 300) ushr 24)
        assertEquals(255, at(cut, 150, 260) ushr 24, "backdrop-coloured pixels enclosed by the character are kept")
        val trimmed = Cutout.trim(cut, opaqueTrim = true)
        assertTrue(trimmed.width < 200 && trimmed.height < 420, "trimmed to the character (${trimmed.width}x${trimmed.height})")
        val sticker = Cutout.process(src, DraftRecipe(DraftStyle.STICKER, outlineColor = 0xFFFFFFFF.toInt()))
        assertTrue(sticker.argb.count { it == 0xFFFFFFFF.toInt() } > 500, "outline drawn")
        assertTrue(sticker.argb.count { (it and 0xFFFFFF) == 0xD81B8C && (it ushr 24) == 255 } > 20000, "character pixels preserved inside the outline")
        val original = Cutout.process(src, DraftRecipe(DraftStyle.ORIGINAL))
        assertEquals(src.argb.toList(), original.argb.toList(), "ORIGINAL keeps an opaque reference exactly")
    }

    @Test fun referencesDraftsApprovalAndVersions() {
        val l = lib()
        val c = l.create("Byte", CharacterKind.TWO_D)
        val bytes = characterPng()
        var ch = l.addReference(c.id, bytes.inputStream(), "front.png", ReferenceView.PRIMARY)
        ch = l.addReference(c.id, characterPng(body = 0x22AA44).inputStream(), "side.png", ReferenceView.SIDE)
        assertEquals(2, ch.references.size)
        assertContentEquals(bytes, l.file(ch, ch.references[0].originalFile).readBytes(), "original kept byte-for-byte")
        ch = l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT))
        assertEquals(1, ch.drafts.size); assertNull(ch.activeVersion, "drafts are never approved automatically"); assertTrue(ch.drafts[0].images.all { it.hasAlpha })
        ch = l.approve(c.id, ch.drafts[0].id)
        assertEquals(1, ch.activeVersion)
        val v1 = ch.approved!!; val v1Bytes = l.file(ch, v1.images[0].file).readBytes()
        // A second draft with another style, approved as v2; v1 stays recoverable and unchanged.
        ch = l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER))
        ch = l.approve(c.id, ch.drafts.last().id)
        assertEquals(2, ch.activeVersion); assertEquals(2, ch.versions.size)
        // Replacing a reference does not alter approved versions
        ch = l.replaceReference(c.id, ch.references[0].id, characterPng(body = 0x000000).inputStream(), "new.png")
        assertContentEquals(v1Bytes, l.file(ch, v1.images[0].file).readBytes())
        assertFailsWith<CharacterException> { l.deleteVersion(c.id, 2) }
        ch = l.restoreVersion(c.id, 1); assertEquals(1, ch.activeVersion)
        ch = l.deleteVersion(c.id, 2); assertEquals(listOf(1), ch.versions.map { it.version })
        ch = l.deleteDraft(c.id, ch.drafts.first().id); assertEquals(1, ch.drafts.size)
        assertEquals(1, ch.activeVersion, "deleting a draft never touches approved versions")
        // survives restart
        assertEquals(ch, lib().require(c.id))
        assertFailsWith<CharacterException> { l.addReference(c.id, "not an image".byteInputStream(), "x.png", ReferenceView.PRIMARY) }
    }

    @Test fun projectsUseTheApprovedVersionAndKeepItWhenTheCharacterChanges() {
        val l = lib(); val chs = channels(); val projects = ProjectStore(File(tmp, "projects"))
        val c = l.create("Hero", CharacterKind.TWO_D)
        l.addReference(c.id, characterPng().inputStream(), "hero.png", ReferenceView.PRIMARY)
        val a = chs.create("A") { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = c.id)) }
        val b = chs.create("B")
        // Not approved yet: generation is blocked with a clear reason
        val e = assertFailsWith<ChannelException> { ProjectFactory.create(projects, chs, a.id, "Topic", "u", Language.EN, library = l) }
        assertTrue(e.message!!.contains("approved"))
        var ch = l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT)); ch = l.approve(c.id, ch.drafts[0].id)
        val pa = ProjectFactory.create(projects, chs, a.id, "Topic A", "u", Language.EN, library = l)
        assertEquals(c.id, pa.settings.characterId); assertEquals(1, pa.settings.characterVersion)
        assertEquals(ch.approved!!.images[0].sha256, pa.settings.presenter.images.single().sha256)
        assertTrue(pa.settings.presenter.images.single().path.contains(pa.id), "image copied into the project")
        // Channel B without an assignment does not get the character
        val pb = ProjectFactory.create(projects, chs, b.id, "Topic B", "u", Language.EN, library = l)
        assertEquals(CharacterMode.BUILTIN, pb.settings.presenter.mode); assertNull(pb.settings.characterId)
        // New version + deletion of the character: the existing project keeps its frozen image
        ch = l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER)); l.approve(c.id, ch.drafts.last().id)
        l.delete(c.id, confirmedByUser = true)
        assertTrue(File(pa.settings.presenter.images.single().path).isFile)
        assertFailsWith<ChannelException> { ProjectFactory.create(projects, chs, a.id, "Topic A2", "u", Language.EN, library = l) }
    }

    @Test fun migrationFromChannelImagesIsIdenticalAndRunsOnce() {
        val l = lib(); val chs = channels()
        val a = chs.create("Legacy")
        val withRef = chs.addCharacterReference(a.id, characterPng().inputStream(), "old.png", ReferenceView.PRIMARY)
        val refs = withRef.character.references.map { it to (chs.originalFile(withRef, it) to chs.workingFile(withRef, it)) }
        val m1 = l.migrateFromChannel(a.id, "Legacy character", refs)
        val m2 = l.migrateFromChannel(a.id, "Legacy character", refs)
        assertEquals(m1.id, m2.id); assertEquals(1, l.list().size)
        assertEquals(1, m1.activeVersion)
        assertContentEquals(chs.workingFile(withRef, withRef.character.references[0]).readBytes(), l.file(m1, m1.approved!!.images[0].file).readBytes())
        assertTrue(chs.workingFile(withRef, withRef.character.references[0]).isFile, "channel files are not removed by migration")
    }

    @Test fun modelImportValidatesGlbVrmAndGltf() {
        val l = lib(); val c = l.create("3D hero", CharacterKind.THREE_D)
        val glb = glbBytes()
        var ch = l.importModel(c.id, glb.inputStream(), "hero.glb")
        assertEquals(ModelFormat.GLB, ch.model!!.info.format); assertEquals(1, ch.model!!.info.meshes)
        assertContentEquals(glb, l.file(ch, ch.model!!.file).readBytes(), "model stored byte-for-byte")
        ch = l.importModel(c.id, glbBytes(listOf("VRMC_vrm")).inputStream(), "avatar.vrm")
        assertEquals(ModelFormat.VRM, ch.model!!.info.format)
        assertFailsWith<CharacterException> { l.importModel(c.id, glb.copyOf(glb.size - 4).inputStream(), "broken.glb") }
        assertFailsWith<CharacterException> { l.importModel(c.id, glbBytes(version = 1).inputStream(), "old.glb") }
        assertFailsWith<CharacterException> { l.importModel(c.id, """{"asset":{"version":"2.0"},"meshes":[{}],"buffers":[{"uri":"mesh.bin"}]}""".byteInputStream(), "x.gltf") }
        ch = l.importModel(c.id, """{"asset":{"version":"2.0"},"meshes":[{}],"buffers":[{"uri":"data:application/octet-stream;base64,AAAA"}]}""".byteInputStream(), "y.gltf")
        assertEquals(ModelFormat.GLTF, ch.model!!.info.format)
        assertEquals(ModelFormat.GLTF, lib().require(c.id).model!!.info.format, "persists")
    }

    @Test fun modelImportRejectsPicturesAndOtherFormatsWithSpecificCodes() {
        val l = lib(); val c = l.create("Sheet", CharacterKind.THREE_D)
        fun code(bytes: ByteArray, name: String) = assertFailsWith<CharacterException> { l.importModel(c.id, bytes.inputStream(), name) }.code
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(200)
        val webp = "RIFF".toByteArray() + ByteArray(4) + "WEBPVP8 ".toByteArray() + ByteArray(200)
        assertEquals("model_is_image", code(characterPng(), "three_view_sheet.png"), "the reported bug: a PNG sheet")
        assertEquals("model_is_image", code(characterPng(), "renamed.glb"), "judged by content, not by name")
        assertEquals("model_is_image", code(jpeg, "sheet.jpg"))
        assertEquals("model_is_image", code(webp, "sheet.webp"))
        assertEquals("model_fbx", code("Kaydara FBX Binary  ".toByteArray() + ByteArray(100), "hero.fbx"))
        assertEquals("model_obj", code("# Blender\nmtllib a.mtl\no Cube\nv 1 1 1\n".toByteArray(), "hero.obj"))
        assertEquals("model_zip", code(byteArrayOf(0x50, 0x4B, 3, 4) + ByteArray(100), "hero.zip"))
        assertEquals("model_invalid", code("{ not json".toByteArray(), "x.gltf"))
        assertEquals("model_invalid", code("""{"asset":{"version":"2.0"},"meshes":5}""".toByteArray(), "x.gltf"), "unexpected JSON shapes are reported, not thrown raw")
        assertFalse(File(l.dir(c.id), "model.new").exists(), "staging folder cleaned up after every failure")
        assertNull(l.require(c.id).model)
    }

    @Test fun threeDFromReferenceImagesIsADraftUntilApproved() {
        val l = lib(); val c = l.create("Turnaround", CharacterKind.THREE_D)
        // an existing imported model must survive generation until the user approves a draft
        var ch = l.importModel(c.id, glbBytes().inputStream(), "old.glb")
        val oldSha = ch.model!!.sha256
        // a turnaround sheet with three figures side by side
        val w = 660; val h = 420
        val sheet = IntArray(w * h) { 0xFFF4F4F4.toInt() }
        figure(200, 400, 0xFF3060C0.toInt(), offsetX = 10, canvas = sheet, cw = w)
        figure(200, 400, 0xFF3060C0.toInt(), widthScale = 0.45, offsetX = 230, canvas = sheet, cw = w)
        figure(200, 400, 0xFF203040.toInt(), offsetX = 450, canvas = sheet, cw = w)
        val sheetFile = File(tmp, "sheet.png"); TestPixels().writePng(Pixels(w, h, sheet), sheetFile)
        // the picture is refused by the model importer but accepted by the image workflow
        assertEquals("model_is_image", assertFailsWith<CharacterException> { l.importModel(c.id, sheetFile.inputStream(), "sheet.png") }.code)
        assertEquals(oldSha, l.require(c.id).model!!.sha256, "a failed import leaves the existing model untouched")
        ch = l.addModelSheet(c.id, sheetFile.inputStream(), "sheet.png")
        assertEquals(listOf(TurnaroundView.FRONT, TurnaroundView.SIDE, TurnaroundView.BACK), ch.modelInputs.map { it.view })
        assertTrue(ch.modelInputs.all { it.sheetFile != null && l.file(ch, it.sheetFile!!).exists() }, "uploaded sheet kept")
        // a model file given to the image workflow gets a pointer to the right workflow
        assertEquals("input_is_model", assertFailsWith<CharacterException> { l.addModelInput(c.id, glbBytes().inputStream(), "m.glb", TurnaroundView.FRONT) }.code)
        ch = l.generateModelDraft(c.id, sideFacesRight = true, resolution = 72)
        assertEquals(1, ch.modelDrafts.size)
        val d = ch.modelDrafts[0]
        assertEquals("silhouette_hull", d.report.method); assertEquals(3, d.info.textures)
        assertEquals(oldSha, ch.model!!.sha256, "generation never replaces the model by itself")
        assertEquals(ModelOrigin.IMPORTED, ch.model!!.origin)
        ch = l.useModelDraft(c.id, d.id)
        assertEquals(ModelOrigin.GENERATED, ch.model!!.origin)
        assertNotEquals(oldSha, ch.model!!.sha256)
        assertEquals(d.report, ch.model!!.report)
        assertTrue(l.file(ch, ch.model!!.file).length() > 1000)
        // the draft stays available; reassigning roles keeps them unique
        val side = ch.modelInputs.first { it.view == TurnaroundView.SIDE }
        ch = l.setModelInputView(c.id, side.id, TurnaroundView.FRONT)
        assertEquals(1, ch.modelInputs.count { it.view == TurnaroundView.FRONT })
        ch = l.deleteModelDraft(c.id, d.id); assertTrue(ch.modelDrafts.isEmpty())
        assertTrue(l.file(ch, ch.model!!.file).exists(), "deleting the draft keeps the approved model")
        // without a front picture there is nothing to reconstruct
        ch.modelInputs.filter { it.view == TurnaroundView.FRONT }.forEach { ch = l.setModelInputView(c.id, it.id, TurnaroundView.UNUSED) }
        assertEquals("no_front_view", assertFailsWith<CharacterException> { l.generateModelDraft(c.id, true) }.code)
        // removing all pictures deletes the stored sheet too
        ch.modelInputs.forEach { ch = l.removeModelInput(c.id, it.id) }
        assertFalse(File(l.dir(c.id), "model_inputs/sheets").listFiles().orEmpty().any())
        assertEquals(ch, lib().require(c.id), "persists across restarts")
    }

    @Test fun channelsAreSeparateWorkspacesForCharactersAndProjects() {
        val l = lib(); val chs = channels(); val projects = ProjectStore(File(tmp, "projects"))
        fun approvedCharacter(name: String, owner: String?): LibraryCharacter {
            val c = l.create(name, CharacterKind.TWO_D, ownerChannelId = owner)
            l.addReference(c.id, characterPng().inputStream(), "$name.png", ReferenceView.PRIMARY)
            val d = l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT)); return l.approve(c.id, d.drafts[0].id)
        }
        // Data from an earlier version: one character shared by two channels, one unused, projects without a channel.
        val shared = approvedCharacter("Shared", null); val unused = approvedCharacter("Spare", null)
        val unwritten = chs.create("THE UNWRITTEN") { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = shared.id)) }
        val empire = chs.create("BUSINESS EMPIRE") { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = shared.id)) }
        val tech = chs.create("TECH INSIDER")
        chs.setActive(tech.id)
        val legacy = studio.unwritten.core.model.Project("p_legacy0001", "Old topic", "u", 1L, studio.unwritten.core.model.ProductionSettings())
        projects.saveProject(legacy)

        val r = Workspaces.separate(chs, l, projects)
        assertEquals(1, r.projectsAssigned); assertEquals(1, r.charactersCopied)
        assertEquals(unwritten.id, projects.loadProject(legacy.id)!!.settings.channelId, "pre-channel projects go to the first channel")
        val empireChar = chs.require(empire.id).character.libraryId!!
        assertNotEquals(shared.id, empireChar, "the second channel gets its own copy")
        assertEquals(listOf(shared.id), l.listForChannel(unwritten.id).map { it.id })
        assertEquals(listOf(empireChar), l.listForChannel(empire.id).map { it.id })
        assertEquals(listOf(unused.id), l.listForChannel(tech.id).map { it.id }, "unused characters go to the active channel")
        assertEquals(1, l.require(empireChar).activeVersion, "the copy keeps the approved version")
        assertTrue(l.file(l.require(empireChar), l.require(empireChar).approved!!.images[0].file).isFile)
        // idempotent
        assertEquals(Workspaces.Report(0, 0, 0), Workspaces.separate(chs, l, projects))

        // Projects belong to the channel they were made in and use only that channel's character.
        val pu = ProjectFactory.create(projects, chs, unwritten.id, "Topic U", "u", Language.EN, library = l)
        val pe = ProjectFactory.create(projects, chs, empire.id, "Topic E", "u", Language.EN, library = l)
        val pt = ProjectFactory.create(projects, chs, tech.id, "Topic T", "u", Language.EN, library = l)
        assertEquals(unwritten.id, pu.settings.channelId); assertEquals(shared.id, pu.settings.characterId)
        assertEquals(empire.id, pe.settings.channelId); assertEquals(empireChar, pe.settings.characterId)
        assertEquals(tech.id, pt.settings.channelId); assertNull(pt.settings.characterId, "no other channel's character leaks in")
        // Editing one channel's character never changes the other's.
        l.rename(empireChar, "Empire host")
        assertEquals("Shared", l.require(shared.id).name)
        // Guard: a character of another channel is refused even if assigned by mistake.
        chs.update(tech.id) { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = shared.id)) }
        assertTrue(assertFailsWith<ChannelException> { ProjectFactory.create(projects, chs, tech.id, "Topic X", "u", Language.EN, library = l) }.message!!.contains("another channel"))
        // Active channel persists (stored on disk).
        assertEquals(tech.id, channels().activeId())
    }

    @Test fun duplicateCopiesConfigurationAndFilesWithNewId() {
        val chs = channels()
        val a = chs.create("Source") { it.copy(category = "Tech", instructions = "brief", branding = it.branding.copy(accentColor = 0xFF00AAFF.toInt())) }
        chs.setLogo(a.id, characterPng().inputStream(), "logo.png")
        val d = chs.duplicate(a.id, "Copy")
        assertNotEquals(a.id, d.id); assertEquals("Copy", d.name); assertEquals("Tech", d.category); assertEquals(0xFF00AAFF.toInt(), d.branding.accentColor)
        assertTrue(chs.resolve(d, d.logoFile)!!.isFile)
        chs.update(d.id) { it.copy(instructions = "changed") }
        assertEquals("brief", chs.require(a.id).instructions, "editing the copy does not change the source")
    }

    @Test fun brandingAndContentOptionsReachThePipeline() = runTest {
        val chs = channels(); val projects = ProjectStore(File(tmp, "projects"))
        val a = chs.create("Docs") {
            it.copy(category = "Business history", content = ContentProfile(subjects = "bankruptcies", audience = "students", tone = "calm", researchInstructions = "Prefer court filings"),
                branding = it.branding.copy(accentColor = 0xFF3399FF.toInt(), logoPosition = LogoPosition.TOP_LEFT, subtitleSize = SubtitleSize.LARGE, openingTitle = false, endCard = false, thumbnailStyle = ThumbnailStyle.BOLD_TYPE))
        }
        val p = ProjectFactory.create(projects, chs, a.id, "Topic", "u", Language.EN)
        val st = p.settings
        assertTrue(st.channelInstructions.contains("Business history") && st.channelInstructions.contains("bankruptcies") && st.channelInstructions.contains("students"))
        assertEquals("Prefer court filings", st.researchInstructions)
        assertTrue(studio.unwritten.core.llm.Prompts.topicAnalysis("T", st.researchInstructions).contains("Prefer court filings"))
        assertEquals(LogoPosition.TOP_LEFT, st.branding.logoPosition); assertEquals(SubtitleSize.LARGE, st.branding.subtitleSize); assertEquals("contrast", st.branding.thumbnailDesign)
        // Planner: no opening title card, no end card
        val script = Script("T", Language.EN, StoryAngle("a", "q", "c", "s", "s", "r", emptyList()), emptyList(), Hook(HookTechnique.MYSTERY, "Hook sentence here for the test."),
            (1..3).map { ch -> Chapter(ch, "C$ch", "p", 100, (1..2).map { i -> ScriptSegment("ch${ch}_p$i", "Sentence one of paragraph $i. Sentence two follows here.") }) }, 200)
        val track = NarrationBuilder(ToneTts(), File(tmp, "c")).build(script, ProductionSettings(), emptyMap(), File(tmp, "n.wav")) {}
        val plan = ScenePlanner(Fixtures.dossier(), script, track, st).plan()
        assertEquals(track.totalSec, plan.totalSec, 1e-6)
        assertTrue(plan.scenes.none { it.segmentId == "end" })
        assertTrue(plan.scenes.none { (it.spec as? SceneSpec.Title)?.title == script.title })
        val withCards = ScenePlanner(Fixtures.dossier(), script, track, ProductionSettings()).plan()
        assertTrue(withCards.scenes.any { it.segmentId == "end" } && withCards.totalSec > track.totalSec)
    }
}
