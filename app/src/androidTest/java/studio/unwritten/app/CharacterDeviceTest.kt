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

    /** Phase B on Android: colour-managed decoding, drafts from the full-size original, refined edges, package export. */
    @Test fun fullQualityDraftsColourManagedDecodeAndPackage() = runBlocking {
        // A Display P3 picture of an sRGB colour decodes back to that sRGB colour.
        val p3 = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3)
        val srgb = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        val want = intArrayOf(200, 60, 40)
        val inP3 = android.graphics.ColorSpace.connect(srgb, p3).transform(want[0] / 255f, want[1] / 255f, want[2] / 255f)
        val pb = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888, true, p3)
        pb.eraseColor(Color.pack(inP3[0], inP3[1], inP3[2], 1f, p3))
        val p3File = File(root, "p3.png"); p3File.outputStream().use { pb.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(p3File.absolutePath, bounds)
        assertEquals("the test file carries its P3 profile", p3, bounds.outColorSpace)
        val dec = studio.unwritten.app.render.HighQualityDecode.read(p3File, 4096)!!
        val c0 = dec.argb[100 * 200 + 100]
        for ((k, s) in intArrayOf(16, 8, 0).withIndex()) assertTrue("channel $k: ${c0 shr s and 255} vs ${want[k]}", kotlin.math.abs((c0 shr s and 255) - want[k]) <= 3)

        // Drafts are made from the full-size original (not the 1600 px working copy), reduced to the library limit.
        val lib = CharacterLibrary(File(root, "hq"), AndroidImageProcessor(), AndroidPixelIO(), draftMax = 2048)
        val big = Bitmap.createBitmap(2400, 3600, Bitmap.Config.ARGB_8888)
        val cv = Canvas(big); cv.drawColor(Color.rgb(42, 111, 219))
        val paint = Paint().apply { color = Color.rgb(216, 27, 140); isAntiAlias = true }
        cv.drawCircle(1200f, 1400f, 700f, paint); cv.drawRect(700f, 1900f, 1700f, 3400f, paint)
        val bigFile = File(root, "big.png"); bigFile.outputStream().use { big.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val originalBytes = bigFile.readBytes()
        var c = lib.create("HQ", CharacterKind.TWO_D)
        c = bigFile.inputStream().use { lib.addReference(c.id, it, "big.png", ReferenceView.PRIMARY) }
        assertEquals(1600, c.references.single().height)
        c = lib.generateDraft(c.id, DraftRecipe(DraftStyle.ORIGINAL))
        val img = c.drafts.single().images.single()
        assertEquals(2048, img.height)
        assertEquals(ImageSource(true, 2400, 3600, null), img.source)
        c = lib.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT))
        val cut = c.drafts.last().images.single()
        assertEquals(DraftRecipe.CURRENT_ENGINE, c.drafts.last().recipe.engine)
        assertTrue("cut out", cut.hasAlpha && cut.source!!.cutout!!.removedPercent > 30)
        val cutPx = AndroidPixelIO().read(lib.file(c, cut.file), 4096)!!
        // edge pixels carry no blue from the old backdrop
        val edge = cutPx.argb.filter { (it ushr 24) in 20..235 }
        assertTrue("soft edge pixels exist (${edge.size})", edge.size > 200)
        assertTrue("edges keep the figure colour", edge.count { (it and 255) > 140 + 40 } < edge.size / 20)
        assertArrayEquals("the original upload is unchanged", originalBytes, File(lib.dir(c.id), c.references.single().originalFile).readBytes())

        // Package export (through a file here; the app writes to a document the user picks).
        c = lib.approve(c.id, c.drafts.last().id)
        val zip = File(root, "pkg.zip")
        zip.outputStream().use { CharacterPackage.write(lib, c, it) }
        val check = zip.inputStream().use { CharacterPackage.verify(it) }
        assertTrue(check.problems.toString(), check.ok)
        assertTrue(check.manifest!!.entries.any { it.path == c.references.single().originalFile && it.bytes == originalBytes.size.toLong() })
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

    /** Phase E: a layered OpenRaster file rigged, validated, rendered with Android's canvas and exported, on the device. */
    @Test fun cutOutRigImportRenderAndExport() = runBlocking {
        val lib = CharacterLibrary(File(root, "rig"), AndroidImageProcessor(), AndroidPixelIO())
        var c = lib.create("Rigged", CharacterKind.TWO_D)
        c = lib.addReference(c.id, RigFixture.flat().inputStream(), "figure.png", ReferenceView.PRIMARY)
        c = lib.approve(c.id, lib.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT)).drafts.single().id)
        lib.lockIdentity(c.id, true)
        lib.setPalette(c.id, listOf(PaletteColor("Coat", RigFixture.COAT and 0xFFFFFF)))
        val ora = RigFixture.ora()
        c = lib.importRig(c.id, ora.inputStream(), "figure.ora")
        val rig = c.rig!!
        assertEquals(12, rig.parts.size)
        assertEquals("upper_arm_r", rig.parts.first { it.id == "forearm_r" }.parent)
        assertTrue("silhouette IoU ${rig.validation.silhouetteIoU}", rig.validation.silhouetteIoU!! > 0.9)
        assertEquals("warnings ${rig.validation.warnings}", emptyList<RigWarning>(), rig.validation.warnings)
        assertEquals(PaletteVerdict.EXACT, rig.validation.palette.single().verdict)
        assertTrue("the identity is unchanged", lib.verifyIdentity(c.id).ok)
        assertArrayEquals("the upload is kept byte for byte", ora, File(lib.dir(c.id), "rig/source.ora").readBytes())

        // The video presenter, drawn by Android's canvas exactly as in a render
        val presenter = RigPresenter(rig, File(lib.dir(c.id), "rig").absolutePath)
        val fonts = studio.unwritten.app.render.Typefaces(ctx)
        fun frame(pose: studio.unwritten.core.model.CharacterPose, voice: Float, t: Double) = studio.unwritten.app.render.AndroidRasterizer(fonts).render(960, 540) { cv ->
            cv.scale(0.5f, 0.5f); cv.clear(0xFF30343C.toInt())
            presenter.draw(cv, pose, studio.unwritten.core.model.CharacterExpression.NEUTRAL, studio.unwritten.core.model.CharacterFraming.FULL_BODY, t, voice, 960f)
        }
        val standing = frame(studio.unwritten.core.model.CharacterPose.STANDING, 0f, 1.2)
        val pointing = frame(studio.unwritten.core.model.CharacterPose.POINTING, 0.9f, 1.2)
        val shots = File(ctx.getExternalFilesDir(null), "shots").apply { mkdirs() }
        for ((n, px) in listOf("rig_standing" to standing, "rig_pointing" to pointing))
            File(shots, "$n.png").outputStream().use { Bitmap.createBitmap(px, 960, 540, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        // the figure is centred at x=480 (half scale); the raised right arm reaches well to the left of the body
        fun coatLeftOf(px: IntArray, xMax: Int) = (0 until 540).sumOf { y -> (0 until xMax).count { x -> val v = px[y * 960 + x]; kotlin.math.abs((v shr 16 and 255) - 43) < 12 && kotlin.math.abs((v and 255) - 85) < 12 } }
        assertEquals("nothing left of the body when standing", 0, coatLeftOf(standing, 380))
        assertTrue("the raised arm when pointing", coatLeftOf(pointing, 380) > 500)

        // Exports: OpenRaster and a PNG sequence that Android decodes
        val oraOut = java.io.ByteArrayOutputStream(); lib.exportRigOra(c.id, oraOut)
        val names = ArrayList<String>(); java.util.zip.ZipInputStream(oraOut.toByteArray().inputStream()).use { z -> while (true) names += (z.nextEntry ?: break).name }
        assertEquals("mimetype", names.first()); assertTrue(names.containsAll(listOf("stack.xml", "mergedimage.png", "unwritten-rig.json")))
        val seq = java.io.ByteArrayOutputStream()
        assertEquals(12, lib.exportRigSequence(c.id, studio.unwritten.core.model.CharacterPose.PRESENTING, studio.unwritten.core.model.CharacterExpression.SURPRISED, seq, seconds = 0.5, fps = 24, maxHeight = 450))
        java.util.zip.ZipInputStream(seq.toByteArray().inputStream()).use { z ->
            assertEquals("frame_0001.png", z.nextEntry!!.name)
            val bytes = z.readBytes(); val b = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
            assertEquals(300 to 450, b.width to b.height)
        }
    }
}
