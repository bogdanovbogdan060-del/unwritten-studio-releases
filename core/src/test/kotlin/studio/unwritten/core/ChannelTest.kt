package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.channels.*
import studio.unwritten.core.llm.Prompts
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.*
import studio.unwritten.core.pipeline.ProjectStore
import studio.unwritten.core.util.sha256Hex
import studio.unwritten.core.visual.ScenePlanner
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*

/** JVM image processor for tests (the app uses Android Bitmap, the harness its own ImageIO version). */
class TestImages : ImageProcessor {
    override fun inspect(file: File) = runCatching { ImageIO.read(file) }.getOrNull()?.let { ImageInfo(it.width, it.height, it.colorModel.hasAlpha()) }
    override fun makeWorkingCopy(original: File, out: File, maxDim: Int): ImageInfo {
        val src = ImageIO.read(original)
        val k = minOf(1.0, maxDim.toDouble() / maxOf(src.width, src.height))
        val w = (src.width * k).toInt().coerceAtLeast(1); val h = (src.height * k).toInt().coerceAtLeast(1)
        val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        dst.createGraphics().apply { drawImage(src, 0, 0, w, h, null); dispose() }
        ImageIO.write(dst, "png", out); return ImageInfo(w, h, src.colorModel.hasAlpha())
    }
}

fun pngBytes(color: Int, w: Int = 400, h: Int = 600): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, color)
    val f = File.createTempFile("ref", ".png"); ImageIO.write(img, "png", f)
    return f.readBytes().also { f.delete() }
}

class ChannelTest {
    private val tmp: File = Files.createTempDirectory("channels").toFile()
    private fun store() = ChannelStore(File(tmp, "channels"), TestImages())

    @Test fun createRenameSwitchDeleteAndSurviveRestart() {
        val s = store()
        val a = s.create("The Unwritten") { it.copy(description = "Business documentaries") }
        val b = s.create("Technology Explained")
        val c = s.create("History Files")
        assertEquals(a.id, s.activeId(), "first channel becomes active")
        assertEquals(3, s.list().size)
        assertNotEquals(a.id, b.id)
        s.update(b.id) { it.copy(name = "Tech Explained") }
        s.setActive(c.id)
        // "restart": a brand-new store instance reading only from disk
        val s2 = store()
        assertEquals(listOf("The Unwritten", "Tech Explained", "History Files"), s2.list().map { it.name })
        assertEquals(c.id, s2.activeId())
        assertEquals("Business documentaries", s2.require(a.id).description)
        assertFailsWith<ChannelException> { s2.delete(b.id, confirmedByUser = false) }
        s2.delete(c.id, confirmedByUser = true)
        assertNull(s2.get(c.id))
        assertEquals(2, s2.list().size)
        assertTrue(s2.activeId() in setOf(a.id, b.id), "active falls back to an existing channel")
        assertFailsWith<ChannelException> { s2.create("   ") }
    }

    @Test fun settingsAreIndependentPerChannel() {
        val s = store()
        val a = s.create("A"); val b = s.create("B")
        s.update(a.id) { it.copy(voice = it.voice.with(Language.EN, LanguageVoice("kokoro:bf_emma", 1.2)), instructions = "Business only", pacing = VideoPacing.FAST) }
        val bAfter = s.require(b.id)
        assertEquals("kokoro:am_michael", bAfter.voice.forLanguage(Language.EN).voiceId, "B keeps its own default voice")
        assertEquals(0.95, bAfter.voice.forLanguage(Language.EN).speed)
        assertEquals("", bAfter.instructions)
        assertEquals(VideoPacing.STANDARD, bAfter.pacing)
        assertEquals("kokoro:bf_emma", s.require(a.id).voice.forLanguage(Language.EN).voiceId)
    }

    @Test fun characterReferenceKeepsOriginalAndDeletionIsScoped() {
        val s = store()
        val a = s.create("A"); val b = s.create("B")
        val bytesA = pngBytes(0xFF2040)
        val withRef = s.addCharacterReference(a.id, bytesA.inputStream(), "hero.png", ReferenceView.PRIMARY)
        val ref = withRef.character.references.single()
        assertEquals(CharacterMode.REFERENCE_IMAGE, withRef.character.mode)
        assertContentEquals(bytesA, s.originalFile(withRef, ref).readBytes(), "original stored byte-for-byte")
        assertEquals(sha256Hex(bytesA), ref.sha256)
        assertTrue(s.workingFile(withRef, ref).isFile)
        s.addCharacterReference(b.id, pngBytes(0x2040FF).inputStream(), "other.png", ReferenceView.PRIMARY)
        // replace: new image takes the slot, old files removed, originals of B untouched
        val replaced = s.replaceCharacterReference(a.id, ref.id, pngBytes(0x10FF10).inputStream(), "hero2.png")
        assertEquals(1, replaced.character.references.size)
        assertNotEquals(ref.id, replaced.character.references.single().id)
        assertFalse(File(s.dir(a.id), "character/${ref.id}").exists())
        // invalid file is rejected and leaves nothing behind
        assertFailsWith<ChannelException> { s.addCharacterReference(a.id, "not an image".toByteArray().inputStream(), "x.png", ReferenceView.PORTRAIT) }
        assertEquals(1, s.require(a.id).character.references.size)
        // deleting A removes only A's directory
        val bRef = s.require(b.id).character.references.single()
        s.delete(a.id, confirmedByUser = true)
        assertTrue(s.originalFile(s.require(b.id), bRef).isFile)
        assertFailsWith<ChannelException> { s.dir("../../etc") }
        // remove last reference -> back to built-in character
        assertEquals(CharacterMode.BUILTIN, s.removeCharacterReference(b.id, bRef.id).character.mode)
    }

    @Test fun projectsSnapshotTheirChannelAndStaySeparate() {
        val s = store(); val projects = ProjectStore(File(tmp, "projects"))
        val a = s.create("The Unwritten") { it.copy(instructions = "Business stories", pacing = VideoPacing.FAST) }
        val b = s.create("History Files") { it.copy(instructions = "History only", character = it.character.copy(presence = CharacterPresence.MINIMAL)) }
        s.addCharacterReference(a.id, pngBytes(0xFF2040).inputStream(), "a.png", ReferenceView.PRIMARY)
        s.update(b.id) { it.copy(voice = it.voice.with(Language.DE, LanguageVoice("system:de-de-x-deb-local", 1.1))) }
        val pa = ProjectFactory.create(projects, s, a.id, "The collapse of Enron", "u1", Language.EN)
        val pb = ProjectFactory.create(projects, s, b.id, "Der Fall der Mauer", "u1", Language.DE)
        assertEquals(a.id, pa.settings.channelId); assertEquals(b.id, pb.settings.channelId)
        assertEquals("kokoro:am_michael", pa.settings.voiceId); assertEquals(0.95, pa.settings.voiceSpeed)
        assertEquals("system:de-de-x-deb-local", pb.settings.voiceId); assertEquals(1.1, pb.settings.voiceSpeed)
        assertEquals("Business stories", pa.settings.channelInstructions); assertEquals("History only", pb.settings.channelInstructions)
        assertEquals(CharacterMode.REFERENCE_IMAGE, pa.settings.presenter.mode)
        assertEquals(CharacterMode.BUILTIN, pb.settings.presenter.mode)
        assertEquals(0.06, pb.settings.presenter.share)
        val img = File(pa.settings.presenter.images.single().path)
        assertTrue(img.path.startsWith(projects.dir(pa.id).path), "character copied into the project")
        assertEquals("THE UNWRITTEN".lowercase(), pa.settings.branding.watermark.lowercase())
        // later channel edits / deletion do not change existing projects
        s.update(a.id) { it.copy(instructions = "changed") }
        s.delete(a.id, confirmedByUser = true)
        val reloaded = projects.loadProject(pa.id)!!
        assertEquals("Business stories", reloaded.settings.channelInstructions)
        assertTrue(File(reloaded.settings.presenter.images.single().path).isFile)
        assertTrue(projects.file(pa.id, "channel_snapshot.json").readText().contains("Business stories"))
        assertEquals(listOf(pa.id), projects.listProjects().filter { it.settings.channelId == a.id }.map { it.id })
    }

    @Test fun legacyVoiceSettingsMigrateToEveryLanguage() {
        val v = VoiceSettings(voices = mapOf(Language.EN to "kokoro:bf_emma", Language.ES to "system:default", Language.DE to "system:default"), speed = 1.1).toChannelVoice()
        assertEquals(LanguageVoice("kokoro:bf_emma", 1.1), v.forLanguage(Language.EN))
        assertEquals(listOf(TtsEngineKind.KOKORO, TtsEngineKind.SYSTEM), ChannelVoice.enginesFor(Language.EN))
        assertEquals(listOf(TtsEngineKind.SYSTEM), ChannelVoice.enginesFor(Language.DE))
    }

    @Test fun channelBriefReachesTheWriter() {
        val p = Prompts.systemWriter(Language.EN, "Focus on technology companies for a teenage audience.", "Technology Explained")
        assertTrue(p.contains("Technology Explained")); assertTrue(p.contains("teenage audience")); assertTrue(p.contains("never at the expense of accuracy"))
        assertFalse(Prompts.systemWriter(Language.EN).contains("CHANNEL BRIEF"))
    }

    @Test fun presenceSettingChangesPresenterScreenTime() = runTest {
        val script = Script("T", Language.EN, StoryAngle("a", "q", "c", "s", "s", "r", emptyList()), emptyList(), Hook(HookTechnique.MYSTERY, "Hook sentence here for the test."),
            (1..6).map { ch -> Chapter(ch, "C$ch", "p", 100, (1..3).map { i -> ScriptSegment("ch${ch}_p$i", "Sentence one of paragraph $i. Sentence two follows here. A third sentence closes it.") }) }, 300)
        val track = NarrationBuilder(ToneTts(), File(tmp, "c")).build(script, ProductionSettings(), emptyMap(), File(tmp, "n.wav")) {}
        fun presenterSec(share: Double, enabled: Boolean = true) = ScenePlanner(Fixtures.dossier(), script, track,
            ProductionSettings(characterEnabled = enabled, presenter = PresenterSettings(share = share))).plan().scenes
            .filter { it.format == VisualFormat.CHARACTER && it.segmentId != "end" }.sumOf { it.durationSec }
        assertTrue(presenterSec(0.20) > presenterSec(0.06), "frequent > minimal")
        assertEquals(0.0, presenterSec(0.2, enabled = false))
        val noPresenter = ScenePlanner(Fixtures.dossier(), script, track, ProductionSettings(characterEnabled = false)).plan()
        assertTrue(noPresenter.scenes.none { it.format == VisualFormat.CHARACTER }, "channel without presenter has no presenter scenes, not even the end card")
        val branded = ScenePlanner(Fixtures.dossier(), script, track, ProductionSettings(channelName = "History Files")).plan()
        assertTrue(branded.scenes.any { (it.spec as? SceneSpec.Title)?.kicker == "A History Files documentary" })
    }
}
