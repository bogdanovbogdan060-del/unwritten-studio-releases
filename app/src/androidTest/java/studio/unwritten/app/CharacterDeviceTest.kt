package studio.unwritten.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import studio.unwritten.app.channels.*
import studio.unwritten.app.data.Settings
import studio.unwritten.core.channels.*
import studio.unwritten.core.character.*
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.ProductionSettings
import studio.unwritten.core.pipeline.ProjectStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Character Library on a real Android runtime: Bitmap-based drafts, approval, assignment, project snapshots, 3D import. */
@RunWith(AndroidJUnit4::class)
class CharacterDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(ctx.cacheDir, "char-test-" + System.nanoTime()).apply { mkdirs() }
    private val chars = CharacterRepository(ctx, CharacterLibrary(File(root, "characters"), AndroidImageProcessor(), AndroidPixelIO()))
    private val channels = ChannelRepository(ctx, ChannelStore(File(root, "channels"), AndroidImageProcessor()), Settings(ctx), chars)

    /** Magenta figure on a flat blue backdrop. */
    private fun reference(): Uri {
        val b = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.rgb(42, 111, 219))
        val p = Paint().apply { color = Color.rgb(216, 27, 140) }
        c.drawRect(90f, 150f, 210f, 420f, p); c.drawCircle(150f, 90f, 55f, p)
        val f = File(root, "ref_${System.nanoTime()}.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    @Test fun draftsApprovalAssignmentAndProjectSnapshot() = runBlocking {
        val c = chars.create("Hero", CharacterKind.TWO_D, null)
        var lc = chars.addReference(c.id, reference(), ReferenceView.PRIMARY)
        lc = chars.addReference(c.id, reference(), ReferenceView.SIDE)
        lc = chars.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT))
        assertNull("not approved automatically", lc.activeVersion)
        val draft = lc.drafts.single()
        assertTrue("background removed with Android Bitmap processing", draft.images.all { it.hasAlpha })
        val px = AndroidPixelIO().read(chars.file(lc, draft.images[0].file), 2000)!!
        assertEquals(0, px.argb[0] ushr 24)                                       // corner transparent
        assertEquals(255, px.argb[(px.height / 2) * px.width + px.width / 2] ushr 24) // body opaque
        lc = chars.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER))
        lc = chars.approve(c.id, lc.drafts.last().id)
        assertEquals(1, lc.activeVersion)

        val a = channels.create("A", ""); val b = channels.create("B", "")
        channels.assignCharacter(a.id, c.id)
        val projects = ProjectStore(File(root, "projects"))
        val pa = ProjectFactory.create(projects, channels.store, a.id, "Topic A", "u", Language.EN, ProductionSettings(), library = chars.library)
        val pb = ProjectFactory.create(projects, channels.store, b.id, "Topic B", "u", Language.EN, ProductionSettings(), library = chars.library)
        assertEquals(c.id, pa.settings.characterId); assertEquals(1, pa.settings.characterVersion)
        assertEquals(CharacterMode.REFERENCE_IMAGE, pa.settings.presenter.mode)
        assertNull("channel B is not given the character", pb.settings.characterId)
        // v2 later: project A keeps v1
        lc = chars.approve(c.id, lc.drafts.first().id); assertEquals(2, lc.activeVersion)
        assertEquals(1, projects.loadProject(pa.id)!!.settings.characterVersion)
        chars.restoreVersion(c.id, 1); chars.deleteVersion(c.id, 2)
        assertEquals(listOf(1), chars.library.require(c.id).versions.map { it.version })
    }

    /** Phase A on Android: locking keeps every existing file, copies the identity byte for byte and protects it. */
    @Test fun identityLockKeepsTheApprovedCharacterUnchanged() = runBlocking {
        val c = chars.create("Identity", CharacterKind.TWO_D, null)
        chars.addReference(c.id, reference(), ReferenceView.PRIMARY)
        var lc = chars.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT))
        lc = chars.approve(c.id, lc.drafts.single().id)
        val dir = chars.library.dir(c.id)
        fun hashes() = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to studio.unwritten.core.util.sha256Hex(it.readBytes()) }
        val before = hashes()
        lc = chars.lockIdentity(c.id)
        val after = hashes()
        for ((path, sha) in before) if (path != "character.json") assertEquals("unchanged: $path", sha, after[path])
        assertTrue((after.keys - before.keys).all { it.startsWith("identity/") })
        assertEquals(1, lc.lockedVersion); assertEquals(1, lc.activeVersion)
        val files = lc.identity!!.current.files
        assertEquals(lc.approved!!.images.map { it.sha256 }, files.filter { it.role == IdentityFileRole.APPROVED_IMAGE }.map { it.sha256 })
        assertArrayEquals(chars.file(lc, lc.references[0].originalFile).readBytes(), File(dir, files.single { it.role == IdentityFileRole.ORIGINAL_REFERENCE }.file).readBytes())
        lc = chars.setPalette(c.id, listOf(PaletteColor("Gold", 0xD4AF37)))
        lc = chars.addIdentityCloseUp(c.id, reference(), "Mask")
        assertEquals(3, lc.identity!!.current.revision)
        assertTrue(chars.verifyIdentity(c.id).ok)
        // a new approval is recorded with its lineage but does not replace the locked version in videos
        lc = chars.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER))
        lc = chars.approve(c.id, lc.drafts.last().id)
        assertEquals(1, lc.activeVersion); assertEquals(3, lc.versions.last().identity!!.revision)
        val ch = channels.create("Identity channel", ""); channels.assignCharacter(ch.id, c.id)
        val p = ProjectFactory.create(ProjectStore(File(root, "projects")), channels.store, ch.id, "Topic", "u", Language.EN, ProductionSettings(), library = chars.library)
        assertEquals("videos use the locked version", 1, p.settings.characterVersion)
        try { chars.delete(c.id); fail("a locked character must not be deletable") } catch (e: CharacterException) { assertEquals("identity_locked", e.code) }
        assertNotNull(chars.library.get(c.id))
    }

    @Test fun glbImportIsValidatedAndStored() = runBlocking {
        val c = chars.create("Model", CharacterKind.THREE_D, null)
        val f = File(root, "m.glb").apply { writeBytes(minimalGlb()) }
        val lc = chars.importModel(c.id, Uri.fromFile(f))
        assertEquals(ModelFormat.GLB, lc.model!!.info.format)
        assertArrayEquals(f.readBytes(), chars.file(lc, lc.model!!.file).readBytes())
        val bad = File(root, "bad.glb").apply { writeText("nope") }
        try { chars.importModel(c.id, Uri.fromFile(bad)); fail("invalid file accepted") } catch (e: CharacterException) { }
    }

    /** A three-view turnaround sheet like the one in the bug report: front, side (narrower) and back on one backdrop. */
    private fun turnaroundSheet(): File {
        val b = Bitmap.createBitmap(900, 560, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.rgb(245, 245, 245))
        val skin = Paint().apply { color = Color.rgb(224, 176, 144); isAntiAlias = true }
        fun figure(cx: Float, half: Float, body: Int) {
            val p = Paint().apply { color = body; isAntiAlias = true }
            c.drawCircle(cx, 90f, 45f, skin)
            c.drawRect(cx - 12f, 130f, cx + 12f, 150f, skin) // neck
            c.drawRect(cx - half, 148f, cx + half, 340f, p)
            c.drawRect(cx - half * 0.9f, 340f, cx - half * 0.15f, 530f, p); c.drawRect(cx + half * 0.15f, 340f, cx + half * 0.9f, 530f, p)
        }
        figure(150f, 70f, Color.rgb(48, 96, 192)); figure(450f, 32f, Color.rgb(48, 96, 192)); figure(750f, 70f, Color.rgb(32, 48, 64))
        val text = Paint().apply { color = Color.BLACK; textSize = 18f }
        c.drawText("FRONT", 120f, 552f, text); c.drawText("SIDE", 430f, 552f, text); c.drawText("BACK", 720f, 552f, text)
        return File(root, "sheet_${System.nanoTime()}.png").apply { outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun pictureGivenToModelImporterGetsAClearErrorAndNothingChanges() = runBlocking {
        val c = chars.create("Sheet", CharacterKind.THREE_D, null)
        val sheet = turnaroundSheet()
        val e = try { chars.importModel(c.id, Uri.fromFile(sheet)); null } catch (e: CharacterException) { e }
        assertNotNull("a picture is never accepted as a model", e)
        assertEquals("model_is_image", e!!.code)
        assertTrue(studio.unwritten.app.ui.userMessage(ctx, e).isNotBlank())
        assertNull(chars.library.require(c.id).model)
        assertFalse(File(chars.library.dir(c.id), "model.new").exists())
    }

    @Test fun threeDFromReferenceImagesBuildsATexturedModelOnTheDevice() = runBlocking {
        val c = chars.create("Turnaround", CharacterKind.THREE_D, null)
        var lc = chars.addModelSheet(c.id, Uri.fromFile(turnaroundSheet()))
        assertEquals("three figures found, captions ignored", listOf(TurnaroundView.FRONT, TurnaroundView.SIDE, TurnaroundView.BACK), lc.modelInputs.map { it.view })
        val t0 = System.currentTimeMillis()
        lc = chars.generateModelDraft(c.id, sideFacesRight = true)
        val ms = System.currentTimeMillis() - t0
        val d = lc.modelDrafts.single()
        android.util.Log.i("THREED-TEST", "reconstruction on device: ${d.report.triangles} triangles, ${d.report.vertices} vertices, ${d.bytes / 1024} KiB, $ms ms (core ${d.report.millis} ms)")
        assertEquals("silhouette_hull", d.report.method)
        assertEquals(3, d.info.textures)
        assertTrue(d.report.triangles > 2000)
        assertNull("the model is not replaced until the user approves", lc.model)
        lc = chars.useModelDraft(c.id, d.id)
        assertEquals(ModelOrigin.GENERATED, lc.model!!.origin)
        // the stored file passes the same validation as an imported model
        assertEquals(ModelFormat.GLB, ModelFiles.inspect(chars.file(lc, lc.model!!.file), "model.glb").format)
    }

    @Test fun duplicateChannelCopiesFilesAndKeepsIndependence() = runBlocking {
        val a = channels.create("Source", "d")
        channels.update(a.id) { it.copy(category = "Tech", branding = it.branding.copy(subtitleSize = SubtitleSize.LARGE)) }
        channels.setLogo(a.id, reference())
        val d = channels.duplicate(a.id, "Copy")
        assertNotEquals(a.id, d.id)
        assertEquals(SubtitleSize.LARGE, d.branding.subtitleSize)
        assertTrue(channels.logoFile(d)!!.isFile)
        channels.update(d.id) { it.copy(category = "Other") }
        assertEquals("Tech", channels.channels.value.first { it.id == a.id }.category)
    }

    companion object {
        fun minimalGlb(): ByteArray {
            var json = """{"asset":{"version":"2.0"},"buffers":[{"byteLength":36}],"bufferViews":[{"buffer":0,"byteLength":36}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","max":[1,1,0],"min":[0,0,0]}],"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}"""
            while (json.length % 4 != 0) json += " "
            val bin = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN).apply { floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f).forEach { putFloat(it) } }.array()
            val total = 12 + 8 + json.length + 8 + bin.size
            return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x46546C67); putInt(2); putInt(total)
                putInt(json.length); putInt(0x4E4F534A); put(json.toByteArray())
                putInt(bin.size); putInt(0x004E4942); put(bin)
            }.array()
        }
    }
}
