package studio.unwritten.core

import studio.unwritten.core.channels.*
import studio.unwritten.core.character.*
import studio.unwritten.core.model.*
import studio.unwritten.core.pipeline.ProjectStore
import studio.unwritten.core.util.sha256Hex
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.*

/** Phase E: cut-out rig import, automatic rigging, validation against the identity, poses, expressions, exports. */
class RigTest {
    private val tmp: File = Files.createTempDirectory("rig").toFile()
    private fun lib() = CharacterLibrary(File(tmp, "characters"), TestImages(), TestPixels())

    companion object {
        const val BODY = 0xD81B8C
        const val MOUTH = 0x401020

        /** A full-canvas (300×450) PNG layer with the pixels where [inside] holds. */
        fun layer(color: Int = BODY, inside: (Int, Int) -> Boolean): ByteArray {
            val img = BufferedImage(300, 450, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until 450) for (x in 0 until 300) if (inside(x, y)) img.setRGB(x, y, color or (0xFF shl 24))
            return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        }

        /** Parts of the same figure as [characterPng]: head, torso, two-piece arms, legs, two mouths, two eye states. */
        val parts: List<Triple<String, Int, (Int, Int) -> Boolean>> = listOf(
            Triple("Leg.L", BODY) { x, y -> x in 150..192 && y in 331..420 },
            Triple("Leg.R", BODY) { x, y -> x in 108..149 && y in 331..420 },
            Triple("Torso", BODY) { x, y -> x in 108..192 && y in 150..330 },
            Triple("Upper arm.L", BODY) { x, y -> x in 193..210 && y in 150..285 },
            Triple("Forearm.L", BODY) { x, y -> x in 193..210 && y in 286..420 },
            Triple("Upper arm.R", BODY) { x, y -> x in 90..107 && y in 150..285 },
            Triple("Forearm.R", BODY) { x, y -> x in 90..107 && y in 286..420 },
            Triple("Head", BODY) { x, y -> (x - 150) * (x - 150) + (y - 90) * (y - 90) < 55 * 55 },
            Triple("mouth=neutral", MOUTH) { x, y -> x in 135..165 && y in 115..119 },
            Triple("mouth=open", MOUTH) { x, y -> x in 138..162 && y in 108..126 },
            Triple("eyes=open", 0x101010) { x, y -> (x in 125..135 || x in 165..175) && y in 75..88 },
            Triple("eyes=closed", 0x101010) { x, y -> (x in 123..137 || x in 163..177) && y in 82..84 },
        )

        /** OpenRaster file of [parts] (stack.xml lists the top layer first); "mouth=open" and "eyes=closed" are hidden. */
        fun ora(skip: Set<String> = emptySet(), extra: Map<String, ByteArray> = emptyMap()): ByteArray {
            val bos = ByteArrayOutputStream()
            ZipOutputStream(bos).use { z ->
                z.putNextEntry(ZipEntry("mimetype")); z.write("image/openraster".toByteArray()); z.closeEntry()
                val ps = parts.filter { it.first !in skip }
                val stack = buildString {
                    append("<?xml version='1.0' encoding='UTF-8'?><image w=\"300\" h=\"450\"><stack>")
                    ps.withIndex().reversed().forEach { (i, p) ->
                        val hidden = p.first == "mouth=open" || p.first == "eyes=closed"
                        append("<layer name=\"${p.first}\" src=\"data/l$i.png\" x=\"0\" y=\"0\" visibility=\"${if (hidden) "hidden" else "visible"}\"/>")
                    }
                    append("</stack></image>")
                }
                z.putNextEntry(ZipEntry("stack.xml")); z.write(stack.toByteArray()); z.closeEntry()
                ps.forEachIndexed { i, p -> z.putNextEntry(ZipEntry("data/l$i.png")); z.write(layer(p.second, p.third)); z.closeEntry() }
                for ((k, v) in extra) { z.putNextEntry(ZipEntry(k)); z.write(v); z.closeEntry() }
            }
            return bos.toByteArray()
        }

        fun decode(b: ByteArray): Pixels? = runCatching { ImageIO.read(ByteArrayInputStream(b)) }.getOrNull()?.let { Pixels(it.width, it.height, it.getRGB(0, 0, it.width, it.height, null, 0, it.width)) }
    }

    /** A character with an approved, cut-out version, locked identity and palette. */
    private fun lockedHero(l: CharacterLibrary): LibraryCharacter {
        var c = l.create("Hero", CharacterKind.TWO_D)
        c = l.addReference(c.id, characterPng().inputStream(), "hero.png", ReferenceView.PRIMARY)
        c = l.approve(c.id, l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT)).drafts.single().id)
        l.lockIdentity(c.id, true)
        return l.setPalette(c.id, listOf(PaletteColor("Magenta", BODY)))
    }

    private fun alphaAt(p: Pixels, x: Int, y: Int) = p.argb[y * p.width + x] ushr 24
    private fun rgbAt(p: Pixels, x: Int, y: Int) = p.argb[y * p.width + x] and 0xFFFFFF

    @Test fun openRasterImportRigsThePartsByNameAndKeepsTheUpload() {
        val l = lib(); val c0 = lockedHero(l)
        val bytes = ora()
        val c = l.importRig(c0.id, bytes.inputStream(), "hero.ora")
        val rig = c.rig!!
        assertEquals(12, rig.parts.size); assertEquals(300 to 450, rig.canvasWidth to rig.canvasHeight)
        val p = rig.parts.associateBy { it.id }
        assertEquals(listOf("leg_l", "leg_r", "torso"), rig.parts.take(3).map { it.id }, "bottom layer first")
        assertNull(p["torso"]!!.parent)
        assertEquals("torso", p["head"]!!.parent); assertEquals("upper_arm_l", p["forearm_l"]!!.parent); assertEquals("torso", p["upper_arm_l"]!!.parent)
        assertEquals("torso", p["leg_l"]!!.parent, "no hips layer: legs hang from the torso")
        assertEquals("head", p["mouth_open"]!!.parent); assertEquals("head", p["eyes_closed"]!!.parent)
        // joints: top centre of the upper arm (shoulder), bottom centre of the head (neck)
        assertEquals(193 + 18 / 2f, p["upper_arm_l"]!!.pivotX); assertEquals(150f, p["upper_arm_l"]!!.pivotY)
        assertEquals(145f, p["head"]!!.pivotY)
        assertEquals(-130f to 130f, p["upper_arm_l"]!!.minAngle to p["upper_arm_l"]!!.maxAngle)
        // cropped to the visible pixels, positioned on the canvas
        assertEquals(Triple(193, 150, 18), Triple(p["upper_arm_l"]!!.x, p["upper_arm_l"]!!.y, p["upper_arm_l"]!!.width))
        // variant groups: the visible layer is the default
        assertEquals(setOf("mouth", "eyes"), rig.groups.keys)
        assertEquals(mapOf("mouth" to "neutral", "eyes" to "open"), Rigging.rest(rig).variants)
        // validation against the locked identity
        val v = rig.validation
        assertTrue(v.silhouetteIoU!! > 0.95, "IoU ${v.silhouetteIoU}")
        assertEquals(emptyList(), v.warnings)
        assertEquals(PaletteVerdict.EXACT, v.palette.single().verdict)
        assertEquals(l.identityLinkFor(c), rig.identity)
        assertFalse(rig.useInVideos, "never used in videos without confirmation")
        // the upload is kept byte for byte
        assertEquals(sha256Hex(bytes), sha256Hex(File(l.dir(c.id), "rig/source.ora").readBytes()))
        // the identity is untouched
        assertTrue(l.verifyIdentity(c.id).ok)
        assertEquals(c0.identity, c.identity)
        // survives a restart
        assertEquals(rig, lib().require(c.id).rig)
    }

    @Test fun zipOfPngLayersUsesFileOrderAndReportsProblems() {
        val l = lib(); val c0 = lockedHero(l)
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            listOf("02_head.png" to layer { x, y -> (x - 150) * (x - 150) + (y - 90) * (y - 90) < 55 * 55 },
                "01_body.png" to layer(0x2050F0) { x, y -> x in 90..210 && y in 150..300 },
                "03_hat.png" to layer(0x2050F0) { x, y -> x in 100..200 && y in 20..40 }).forEach { (n, b) -> z.putNextEntry(ZipEntry("layers/$n")); z.write(b); z.closeEntry() }
        }
        val rig = l.importRig(c0.id, bos.toByteArray().inputStream(), "parts.zip").rig!!
        assertEquals(listOf("body", "head", "hat"), rig.parts.map { it.id }, "the leading number is the stacking order")
        assertEquals("body", rig.parts[1].parent)
        val w = rig.validation.warnings
        assertTrue(RigWarning.SILHOUETTE_DIFFERS in w, "legs are missing: $w")
        assertTrue(RigWarning.UNRECOGNISED_PARTS in w); assertEquals(listOf("hat"), rig.validation.unrecognised)
        assertTrue(RigWarning.PALETTE_COLOUR_MISSING !in w, "the head is still magenta")
        // a second import needs confirmation, and replaces the rig completely
        assertEquals("rig_exists", assertFailsWith<CharacterException> { l.importRig(c0.id, ora().inputStream(), "hero.ora") }.code)
        assertEquals(12, l.importRig(c0.id, ora().inputStream(), "hero.ora", replaceConfirmed = true).rig!!.parts.size)
        assertFalse(File(l.dir(c0.id), "rig/source.zip").exists())
        // not a layer file
        assertFailsWith<CharacterException> { l.importRig(l.create("X", CharacterKind.TWO_D).id, "nope".byteInputStream(), "x.zip") }
    }

    @Test fun posesRotatePartsAboutTheirJointsWithChildrenFollowing() {
        val l = lib(); val c = l.importRig(lockedHero(l).id, ora().inputStream(), "hero.ora")
        val rig = c.rig!!; val parts = l.rigParts(c)
        val rest = Rigging.render(rig, parts, Rigging.rest(rig))
        assertEquals(BODY, rgbAt(rest, 98, 400), "right forearm hangs down at rest"); assertEquals(255, alphaAt(rest, 98, 400))
        assertEquals(MOUTH, rgbAt(rest, 150, 117), "neutral mouth"); assertEquals(BODY, rgbAt(rest, 150, 110), "open mouth hidden")
        // pointing: the character's right arm (screen left) is raised outward, and the forearm moves with it
        val angles = Rigging.poseAngles(rig, CharacterPose.POINTING)
        assertEquals(75f, angles["upper_arm_r"])
        val pointing = Rigging.render(rig, parts, RigState(angles, Rigging.rest(rig).variants))
        assertEquals(0, alphaAt(pointing, 98, 400), "nothing left where the forearm hung")
        // shoulder at (98.5, 150): the arm now extends to the left, slightly downward
        assertEquals(255, alphaAt(pointing, 21, 171), "the raised arm, 80 px from the shoulder"); assertEquals(0, alphaAt(rest, 21, 171))
        assertEquals(rgbAt(rest, 150, 250), rgbAt(pointing, 150, 250), "the torso does not move")
        // limits are applied
        assertEquals(130f, Rigging.clamp(rig, mapOf("upper_arm_r" to 400f))["upper_arm_r"])
        // world transforms compose: rotating the upper arm moves the forearm's pivot
        val w = Rigging.worldTransforms(rig, mapOf("upper_arm_r" to 90f))
        val f = rig.parts.first { it.id == "forearm_r" }; val m = w["forearm_r"]!!
        val ex = m[0] * f.pivotX + m[2] * f.pivotY + m[4]; val ey = m[1] * f.pivotX + m[3] * f.pivotY + m[5]
        assertEquals(99f - (286 - 150), ex, 0.01f); assertEquals(150f, ey, 0.01f)
    }

    @Test fun expressionsTalkingAndBlinkingChooseVariants() {
        val l = lib(); val rig = l.importRig(lockedHero(l).id, ora().inputStream(), "hero.ora").rig!!
        assertEquals("open", Rigging.expressionVariants(rig, CharacterExpression.SURPRISED)["mouth"])
        assertEquals("neutral", Rigging.expressionVariants(rig, CharacterExpression.SERIOUS)["mouth"], "no 'serious' mouth: falls back to neutral")
        val base = Rigging.expressionVariants(rig, CharacterExpression.NEUTRAL)
        assertEquals("open", Rigging.live(rig, base, 0.5, voice = 0.9f)["mouth"])
        assertEquals("neutral", Rigging.live(rig, base, 0.5, voice = 0.1f)["mouth"])
        assertEquals("closed", Rigging.live(rig, base, 2.05, voice = 0f)["eyes"])
        assertEquals("open", Rigging.live(rig, base, 1.0, voice = 0f)["eyes"])
    }

    @Test fun jointsPosesAndExpressionsCanBeEdited() {
        val l = lib(); val id = l.importRig(lockedHero(l).id, ora().inputStream(), "hero.ora").id
        assertEquals("rig_parent_loop", assertFailsWith<CharacterException> { l.editRigPart(id, "torso", 150f, 240f, "forearm_l", -10f, 10f) }.code)
        assertEquals("rig_bad_limits", assertFailsWith<CharacterException> { l.editRigPart(id, "head", 150f, 146f, "torso", 30f, -30f) }.code)
        var c = l.editRigPart(id, "head", 150f, 140f, "torso", -20f, 20f)
        assertEquals(140f, c.rig!!.parts.first { it.id == "head" }.pivotY)
        c = l.saveRigPose(id, RigPose("Pointing", mapOf("upper_arm_l" to -90f, "head" to 45f)))
        assertEquals(mapOf("upper_arm_l" to -90f, "head" to 20f), c.rig!!.poses.single().angles, "clamped to the limits")
        assertEquals(-90f, Rigging.poseAngles(c.rig!!, CharacterPose.POINTING)["upper_arm_l"], "a saved pose replaces the built-in one")
        assertEquals("rig_variant_missing", assertFailsWith<CharacterException> { l.saveRigExpression(id, RigExpression("Knowing", mapOf("mouth" to "smirk"))) }.code)
        c = l.saveRigExpression(id, RigExpression("Knowing", mapOf("mouth" to "open")))
        assertEquals("open", Rigging.expressionVariants(c.rig!!, CharacterExpression.KNOWING)["mouth"])
        c = l.deleteRigPose(id, "pointing"); assertTrue(c.rig!!.poses.isEmpty())
        assertTrue(l.verifyIdentity(id).ok)
    }

    @Test fun exportsOpenRasterThatRoundTripsAndAnImageSequence() {
        val l = lib(); val id = l.importRig(lockedHero(l).id, ora().inputStream(), "hero.ora").id
        l.editRigPart(id, "head", 150f, 140f, "torso", -20f, 20f)
        l.saveRigPose(id, RigPose("Thinking", mapOf("upper_arm_r" to -20f)))
        val out = ByteArrayOutputStream(); l.exportRigOra(id, out)
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(out.toByteArray().inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; entries[e.name] = z.readBytes() } }
        assertEquals("mimetype", entries.keys.first(), "OpenRaster: the mimetype comes first")
        assertEquals("image/openraster", entries["mimetype"]!!.decodeToString())
        assertTrue(listOf("stack.xml", "mergedimage.png", "Thumbnails/thumbnail.png", "unwritten-rig.json").all { it in entries })
        assertEquals(12, entries.keys.count { it.startsWith("data/") })
        assertTrue(entries["stack.xml"]!!.decodeToString().contains("name=\"mouth=open\" src=\"data/mouth_open.png\" x=\"138\" y=\"108\" visibility=\"hidden\""))
        val merged = decode(entries["mergedimage.png"]!!)!!
        assertEquals(300 to 450, merged.width to merged.height); assertEquals(BODY, rgbAt(merged, 150, 250))
        // re-importing the export gives the same parts and keeps the edited joint and pose
        val again = l.importRig(l.create("Copy", CharacterKind.TWO_D).id, out.toByteArray().inputStream(), "export.ora").rig!!
        val orig = l.require(id).rig!!
        assertEquals(orig.parts.map { Triple(it.id, it.x to it.y, it.width to it.height) }, again.parts.map { Triple(it.id, it.x to it.y, it.width to it.height) })
        assertEquals(140f, again.parts.first { it.id == "head" }.pivotY)
        assertEquals(orig.poses, again.poses)
        // PNG sequence
        val seq = ByteArrayOutputStream()
        assertEquals(24, l.exportRigSequence(id, CharacterPose.POINTING, CharacterExpression.NEUTRAL, seq, seconds = 1.0, fps = 24, maxHeight = 225))
        val frames = LinkedHashMap<String, ByteArray>()
        ZipInputStream(seq.toByteArray().inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; frames[e.name] = z.readBytes() } }
        assertEquals((1..24).map { "frame_%04d.png".format(it) }, frames.keys.toList())
        val first = decode(frames["frame_0001.png"]!!)!!; val mid = decode(frames["frame_0012.png"]!!)!!
        assertEquals(150 to 225, first.width to first.height)
        assertFalse(first.argb.contentEquals(mid.argb), "the pose moves")
    }

    @Test fun videosUseTheRigOnlyAfterConfirmationAndKeepTheirCopy() {
        val l = lib(); val chs = ChannelStore(File(tmp, "channels"), TestImages()); val projects = ProjectStore(File(tmp, "projects"))
        val c = lockedHero(l)
        val ch = chs.create("A") { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = c.id)) }
        l.setOwner(c.id, ch.id)
        l.importRig(c.id, ora().inputStream(), "hero.ora")
        val before = ProjectFactory.create(projects, chs, ch.id, "Topic one", "u", Language.EN, library = l)
        assertNull(before.settings.presenter.rig, "not used until confirmed")
        assertTrue(Presenters.of(before.settings) is ReferenceImagePresenter)
        assertEquals("confirmation_required", assertFailsWith<CharacterException> { l.setRigInVideos(c.id, true) }.code)
        l.setRigInVideos(c.id, true, confirmedByUser = true)
        val p = ProjectFactory.create(projects, chs, ch.id, "Topic two", "u", Language.EN, library = l)
        val rs = p.settings.presenter
        assertNotNull(rs.rig); assertTrue(rs.rigDir!!.contains(p.id), "rig copied into the project")
        assertEquals(12, File(rs.rigDir!!, "parts").listFiles()!!.size)
        assertEquals(1, rs.images.size, "the approved image is still copied, as the fallback")
        val presenter = Presenters.of(p.settings)
        assertTrue(presenter is RigPresenter)
        // the presenter's pose eases in and the mouth follows the voice
        val s0 = presenter.state(CharacterPose.POINTING, CharacterExpression.NEUTRAL, 0.0, 0f)
        val s1 = presenter.state(CharacterPose.POINTING, CharacterExpression.NEUTRAL, 1.0, 0.9f)
        assertEquals(0f, s0.angles["upper_arm_r"]); assertEquals(75f, s1.angles["upper_arm_r"]!!, 0.01f)
        assertEquals("open", s1.variants["mouth"])
        // later changes to the library do not affect the project
        l.removeRig(c.id, confirmedByUser = true)
        assertTrue(File(rs.rigDir!!, "parts/head.png").isFile)
        // a project whose rig files are gone falls back to the approved image
        File(rs.rigDir!!).deleteRecursively()
        assertTrue(Presenters.of(p.settings) is ReferenceImagePresenter)
    }

    @Test fun charactersAndProjectsWithoutARigReadAsBefore() {
        val old = studio.unwritten.core.util.StudioJson.decodeFromString(PresenterSettings.serializer(), """{"mode":"REFERENCE_IMAGE","images":[],"share":0.2}""")
        assertNull(old.rig); assertNull(old.rigDir)
        val l = lib(); val c = lockedHero(l)
        assertNull(c.rig)
        assertEquals("rig_missing", assertFailsWith<CharacterException> { l.exportRigOra(c.id, ByteArrayOutputStream()) }.code)
        // the character package includes the rig when there is one
        l.importRig(c.id, ora().inputStream(), "hero.ora")
        val pkg = ByteArrayOutputStream(); CharacterPackage.write(l, l.require(c.id), pkg)
        val names = ArrayList<String>(); ZipInputStream(pkg.toByteArray().inputStream()).use { z -> while (true) names += (z.nextEntry ?: break).name }
        assertTrue(names.any { it.endsWith("rig/source.ora") }, "$names"); assertTrue(names.any { it.endsWith("rig/parts/head.png") })
        assertTrue(CharacterPackage.verify(pkg.toByteArray().inputStream()).ok)
    }
}
