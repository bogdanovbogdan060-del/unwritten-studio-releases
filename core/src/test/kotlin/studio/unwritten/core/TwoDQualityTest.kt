package studio.unwritten.core

import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.character.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.*

/** Phase B: exact downscaling, refined cut-out edges with warnings, and full-quality drafts. */
class TwoDQualityTest {
    private val tmp: File = Files.createTempDirectory("q2d").toFile()
    private fun px(w: Int, h: Int, f: (Int, Int) -> Int) = Pixels(w, h, IntArray(w * h) { f(it % w, it / w) })
    private fun at(p: Pixels, x: Int, y: Int) = p.argb[y * p.width + x]
    private fun ch(c: Int, s: Int) = c shr s and 255

    @Test fun downscaleKeepsFlatColoursExactAndAveragesInLinearLight() {
        val gold = 0xFFD4A537.toInt()
        val flat = Resample.downscale(px(999, 701) { _, _ -> gold }, 300)
        assertEquals(300, flat.width); assertEquals(211, flat.height)
        assertTrue(flat.argb.all { it == gold }, "a flat colour stays exactly that colour")
        // 1-px black/white stripes average to the linear-light mid grey (sRGB 188), not 128 (gamma-space average)
        val stripes = Resample.resize(px(400, 400) { x, _ -> if (x % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, 100, 100)
        assertTrue(stripes.argb.all { ch(it, 16) in 187..189 }, "stripes average in linear light: ${ch(stripes.argb[0], 16)}")
        // no dark fringe where an opaque colour meets transparency (premultiplied averaging)
        val edge = Resample.resize(px(4, 4) { x, _ -> if (x < 2) 0xFFE01020.toInt() else 0x00000000 }, 1, 1)
        assertEquals(0xE01020, edge.argb[0] and 0xFFFFFF, "colour kept at a transparent edge")
        assertEquals(128, edge.argb[0] ushr 24)
        // never enlarged
        val small = px(50, 40) { x, y -> (0xFF shl 24) or (x shl 8) or y }
        assertContentEquals(small.argb, Resample.downscale(small, 3072).argb)
        // fine detail is averaged, never dropped: a 1-px line in every 8 columns still shows at 1/8 scale
        val lines = Resample.resize(px(800, 80) { x, _ -> if (x % 8 == 3) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, 100, 10)
        assertTrue(lines.argb.all { ch(it, 16) in 240..246 }, "every output pixel holds 1/8 of a line: ${ch(lines.argb[0], 16)}")
    }

    /** An anti-aliased disc of [fg] on [bg]: edge pixels are mixes with known coverage. */
    private fun disc(fg: Int, bg: Int, w: Int = 240, h: Int = 240, r: Double = 80.0): Pair<Pixels, (Int, Int) -> Double> {
        val cov = { x: Int, y: Int ->
            var n = 0
            for (sy in 0 until 4) for (sx in 0 until 4) if (hypot(x + (sx + 0.5) / 4 - w / 2.0, y + (sy + 0.5) / 4 - h / 2.0) < r) n++
            n / 16.0
        }
        val p = px(w, h) { x, y ->
            val c = cov(x, y)
            fun mix(s: Int) = (ch(fg, s) * c + ch(bg, s) * (1 - c)).roundToInt()
            (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }
        return p to cov
    }

    @Test fun refinedEdgesRemoveTheBackdropColourAndEstimateCoverage() {
        val fg = 0xFFD81B8C.toInt(); val bg = 0xFF2A6FDB.toInt()
        val (src, cov) = disc(fg, bg)
        val r = Cutout.refined(src, 36, removeEnclosed = false)
        val out = r.pixels
        var checked = 0; var worstColour = 0; var worstAlpha = 0.0
        for (y in 0 until src.height) for (x in 0 until src.width) {
            val c = cov(x, y); val o = at(out, x, y)
            if (c >= 1.0) { assertEquals(at(src, x, y), o, "inside the character every pixel is unchanged"); continue }
            if (c <= 0.0 || (o ushr 24) == 0) continue
            if (c < 0.25) continue // the faintest mixes are legitimately removed with the backdrop
            checked++
            worstAlpha = maxOf(worstAlpha, abs((o ushr 24) / 255.0 - c))
            for (s in intArrayOf(16, 8, 0)) worstColour = maxOf(worstColour, abs(ch(o, s) - ch(fg, s)))
        }
        assertTrue(checked > 100, "edge pixels checked: $checked")
        assertTrue(worstAlpha <= 0.12, "coverage estimated within 0.12 (worst $worstAlpha)")
        assertTrue(worstColour <= 14, "edge colour is the character colour without the blue backdrop (worst $worstColour)")
        assertTrue(r.report!!.softEdgePixels > 100)
        assertEquals(bg, r.report!!.backdrop)
        assertTrue(r.report!!.warnings.isEmpty(), "clean image: no warnings (${r.report!!.warnings})")
        // engine 1 on the same image leaves blue-tinted edge pixels; engine 2 is what removes the halo
        val old = Cutout.removeBackground(src, 36)
        val blueOld = old.argb.count { (it ushr 24) in 1..254 && ch(it, 0) - ch(fg, 0) > 30 }
        val blueNew = out.argb.count { (it ushr 24) in 1..254 && ch(it, 0) - ch(fg, 0) > 30 }
        assertTrue(blueNew < blueOld, "fewer backdrop-tinted edge pixels ($blueNew vs $blueOld)")
    }

    @Test fun darkOutlinesStayExactOnALightBackdrop() {
        // a black-outlined character: the outline is further from the backdrop than the fill, so it stays opaque
        val white = 0xFFFFFFFF.toInt(); val black = 0xFF000000.toInt(); val skin = 0xFFE6BEA0.toInt()
        val src = px(200, 200) { x, y -> val d = hypot(x - 100.0, y - 100.0); when { d < 60 -> skin; d < 64 -> black; else -> white } }
        val out = Cutout.refined(src, 36, false).pixels
        for (i in src.argb.indices) if (src.argb[i] == black || src.argb[i] == skin) assertEquals(src.argb[i], out.argb[i], "outline and fill kept exactly")
    }

    @Test fun enclosedBackdropIsKeptByDefaultAndRemovedOnlyWhenAsked() {
        val src = TestPixels().read(File(tmp, "c.png").apply { writeBytes(characterPng()) }, 2000)!!
        val kept = Cutout.refined(src, 36, removeEnclosed = false)
        assertEquals(255, at(kept.pixels, 150, 260) ushr 24, "enclosed area kept")
        assertTrue(CutoutWarning.ENCLOSED_BACKDROP_KEPT in kept.report!!.warnings)
        val removed = Cutout.refined(src, 36, removeEnclosed = true)
        assertEquals(0, at(removed.pixels, 150, 260) ushr 24, "enclosed area removed on request")
        assertTrue(CutoutWarning.ENCLOSED_BACKDROP_REMOVED in removed.report!!.warnings)
        assertEquals(0xD81B8C, at(removed.pixels, 150, 300) and 0xFFFFFF, "body unchanged")
        assertEquals(255, at(removed.pixels, 150, 300) ushr 24)
    }

    @Test fun warningsForDifficultImages() {
        val dark = Cutout.refined(disc(0xFFD4A537.toInt(), 0xFF0A0A0A.toInt()).first, 36, false).report!!
        assertTrue(CutoutWarning.DARK_BACKDROP in dark.warnings)
        val noise = Cutout.refined(px(200, 200) { x, y -> (0xFF shl 24) or ((x * 37 + y * 91) % 256 shl 16) or ((x * 13 + y * 7) % 256 shl 8) or ((x * y) % 256) }, 36, false).report!!
        assertTrue(CutoutWarning.NO_BACKDROP_FOUND in noise.warnings)
        val cropped = Cutout.refined(px(200, 200) { _, y -> if (y > 120) 0xFFD81B8C.toInt() else 0xFF2A6FDB.toInt() }, 36, false).report!!
        assertTrue(CutoutWarning.TOUCHES_EDGE in cropped.warnings)
        val lowContrast = Cutout.refined(disc(0xFF3A7FE0.toInt(), 0xFF2A6FDB.toInt()).first, 8, false).report!!
        assertTrue(CutoutWarning.LOW_CONTRAST_EDGES in lowContrast.warnings, "${lowContrast.warnings}")
        val transparent = Cutout.refined(px(100, 100) { x, _ -> if (x < 50) 0 else 0xFFFFFFFF.toInt() }, 36, false).report!!
        assertEquals(listOf(CutoutWarning.ALREADY_TRANSPARENT), transparent.warnings)
    }

    private fun detailedPng(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) {
            val body = x in w / 4..3 * w / 4 && y in h / 5 until h - h / 20
            img.setRGB(x, y, if (!body) 0x2A6FDB else if ((x / 3 + y / 3) % 2 == 0) 0xD81B8C else 0xF2C14E)
        }
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    @Test fun draftsAreMadeFromTheOriginalAtFullQuality() {
        val original = detailedPng(2400, 3600)
        val l = CharacterLibrary(File(tmp, "characters"), TestImages(), TestPixels())
        var c = l.create("Hi-res", CharacterKind.TWO_D)
        c = l.addReference(c.id, original.inputStream(), "big.png", ReferenceView.PRIMARY)
        val ref = c.references.single()
        assertTrue(ref.height == 1600 && ref.width in 1066..1067, "the working copy is reduced")
        c = l.generateDraft(c.id, DraftRecipe(DraftStyle.ORIGINAL))
        val d = c.drafts.single()
        val img = d.images.single()
        assertEquals(2048 to 3072, img.width to img.height, "draft made from the original, long side ${CharacterLibrary.DRAFT_MAX}")
        assertEquals(ImageSource(true, 2400, 3600, null), img.source)
        assertEquals(DraftRecipe.CURRENT_ENGINE, d.recipe.engine, "the engine used is recorded")
        assertContentEquals(original, File(l.dir(c.id), ref.originalFile).readBytes(), "the original is never modified")
        // the cut-out draft reports what background removal did
        c = l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT))
        val cut = c.drafts.last().images.single()
        assertTrue(cut.source!!.fromOriginal)
        assertEquals(0xFF2A6FDB.toInt(), cut.source!!.cutout!!.backdrop)
        // small originals are never enlarged; the library limit is configurable for low-memory devices
        val l2 = CharacterLibrary(File(tmp, "characters2"), TestImages(), TestPixels(), draftMax = 1000)
        var c2 = l2.create("Low", CharacterKind.TWO_D)
        c2 = l2.addReference(c2.id, original.inputStream(), "big.png", ReferenceView.PRIMARY)
        assertEquals(667 to 1000, l2.generateDraft(c2.id, DraftRecipe(DraftStyle.ORIGINAL)).drafts.single().images.single().let { it.width to it.height })
        c2 = l2.addReference(c2.id, characterPng().inputStream(), "small.png", ReferenceView.PORTRAIT)
        val smallImg = l2.generateDraft(c2.id, DraftRecipe(DraftStyle.ORIGINAL)).drafts.last().images.last()
        assertEquals(300 to 450, smallImg.width to smallImg.height)
    }

    @Test fun recordsWithoutTheNewFieldsStillLoad() {
        val json = """{"view":"PRIMARY","file":"versions/v1/0_primary.png","width":10,"height":10,"hasAlpha":true,"sha256":"ab"}"""
        val img = studio.unwritten.core.util.StudioJson.decodeFromString(CharacterImage.serializer(), json)
        assertNull(img.source)
        val recipe = studio.unwritten.core.util.StudioJson.decodeFromString(DraftRecipe.serializer(), """{"style":"STICKER","tolerance":36}""")
        assertEquals(1, recipe.engine, "older recipes keep the engine they were made with")
        assertFalse(recipe.removeEnclosed)
    }

    @Test fun characterPackageHoldsTheApprovedCharacterByteForByte() {
        val l = CharacterLibrary(File(tmp, "pkg"), TestImages(), TestPixels())
        var c = l.create("THE TEST", CharacterKind.TWO_D)
        val upload = characterPng()
        c = l.addReference(c.id, upload.inputStream(), "ref.png", ReferenceView.PRIMARY)
        c = l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT))
        c = l.approve(c.id, c.drafts.single().id)
        c = l.lockIdentity(c.id, confirmedByUser = true)
        c = l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER)) // unapproved: not in the package
        val bytes = java.io.ByteArrayOutputStream().also { CharacterPackage.write(l, c, it) }.toByteArray()
        val check = CharacterPackage.verify(bytes.inputStream())
        assertTrue(check.ok, "${check.problems}")
        val m = check.manifest!!
        assertEquals(1, m.lockedVersion); assertEquals(1, m.identityRevision)
        val paths = m.entries.map { it.path }
        assertTrue("character.json" in paths)
        assertTrue(paths.none { it.startsWith("drafts/") }, "drafts are left out")
        assertTrue(paths.any { it.startsWith("identity/files/") } && paths.any { it.startsWith("identity/rev_") })
        // the original upload and the approved image are in the zip exactly as stored
        val zipped = HashMap<String, ByteArray>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; zipped[e.name] = z.readBytes() } }
        assertContentEquals(upload, zipped[c.references.single().originalFile])
        val v = c.versions.single().images.single()
        assertContentEquals(File(l.dir(c.id), v.file).readBytes(), zipped[v.file])
        assertTrue(l.verifyIdentity(c.id).ok, "exporting changes nothing")
        // a changed file is detected
        val tampered = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(tampered).use { z -> zipped.forEach { (k, b) -> z.putNextEntry(java.util.zip.ZipEntry(k)); z.write(if (k == v.file) b + byteArrayOf(0) else b); z.closeEntry() } }
        assertEquals(listOf("changed: ${v.file}"), CharacterPackage.verify(tampered.toByteArray().inputStream()).problems)
        assertEquals("THE_TEST_package.zip", CharacterPackage.fileName(c))
    }
}
