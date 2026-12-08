package studio.unwritten.core

import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.character.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/** Phase D: identity review before approval, palette ΔE check, derived 3D snapshots and stale lineage. */
class UnifiedStudioTest {
    private val tmp: File = Files.createTempDirectory("unified").toFile()
    private fun lib() = CharacterLibrary(File(tmp, "characters"), TestImages(), TestPixels())

    @Test fun deltaE2000MatchesPublishedReferenceValues() {
        // Sharma, Wu & Dalal (2005) test pairs
        val pairs = listOf(
            Triple(doubleArrayOf(50.0, 2.6772, -79.7751), doubleArrayOf(50.0, 0.0, -82.7485), 2.0425),
            Triple(doubleArrayOf(50.0, 3.1571, -77.2803), doubleArrayOf(50.0, 0.0, -82.7485), 2.8615),
            Triple(doubleArrayOf(50.0, 2.5, 0.0), doubleArrayOf(73.0, 25.0, -18.0), 27.1492),
            Triple(doubleArrayOf(60.2574, -34.0099, 36.2677), doubleArrayOf(60.4626, -34.1751, 39.4387), 1.2644),
            Triple(doubleArrayOf(22.7233, 20.0904, -46.6940), doubleArrayOf(23.0331, 14.9730, -42.5619), 2.0373),
        )
        for ((a, b, want) in pairs) assertEquals(want, PaletteCheck.deltaE2000(a, b), 1e-3)
        val white = PaletteCheck.lab(0xFFFFFF)
        assertEquals(100.0, white[0], 0.01); assertEquals(0.0, white[1], 0.01)
    }

    @Test fun paletteCheckFindsExactCloseAndMissingColours() {
        val img = Pixels(100, 100, IntArray(10000) { i -> when { i < 6000 -> 0xFFD4AF37.toInt(); i < 9000 -> 0xFF1A1A1A.toInt(); else -> 0x00000000 } })
        val m = PaletteCheck.check(img, listOf(PaletteColor("Gold", 0xD4AF37), PaletteColor("Near black", 0x1D1D1D), PaletteColor("Red", 0xC0392B)))
        assertEquals(PaletteVerdict.EXACT, m[0].verdict); assertEquals(0.0, m[0].deltaE)
        assertEquals(66.7, m[0].coveragePercent, 0.1, "share of visible pixels (transparent ones ignored)")
        assertEquals(PaletteVerdict.EXACT, m[1].verdict, "ΔE ${m[1].deltaE}")
        assertEquals(PaletteVerdict.MISSING, m[2].verdict); assertEquals(0.0, m[2].coveragePercent)
    }

    private fun lockedWithChecklist(l: CharacterLibrary): LibraryCharacter {
        var c = l.create("Hero", CharacterKind.TWO_D)
        c = l.addReference(c.id, characterPng(body = 0xD4AF37).inputStream(), "ref.png", ReferenceView.PRIMARY)
        c = l.approve(c.id, l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT)).drafts.single().id)
        l.lockIdentity(c.id, true)
        l.setPalette(c.id, listOf(PaletteColor("Gold", 0xD4AF37), PaletteColor("Red", 0xC0392B)))
        return l.setChecklist(c.id, listOf("Gold body", "Round head"))
    }

    @Test fun approvalNeedsAConfirmedChecklistWhileTheIdentityIsLocked() {
        val l = lib()
        var c = lockedWithChecklist(l)
        c = l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER))
        val draft = c.drafts.last()
        assertEquals("identity_review_needed", assertFailsWith<CharacterException> { l.approve(c.id, draft.id) }.code)
        val data = l.reviewData(c.id, draft.id)!!
        assertEquals(c.id, data.identityOwner.id); assertEquals(listOf("Gold body", "Round head"), data.revision.checklist)
        assertEquals(1, data.identityImages.size); assertTrue(data.identityImages.single().exists())
        assertEquals(listOf(PaletteVerdict.EXACT, PaletteVerdict.MISSING), data.palette.map { it.verdict })
        val partial = IdentityReview(1L, data.link, listOf(ChecklistAnswer("Gold body", true), ChecklistAnswer("Round head", false)), data.palette)
        assertEquals("identity_review_needed", assertFailsWith<CharacterException> { l.approve(c.id, draft.id, partial) }.code)
        val full = partial.copy(checklist = partial.checklist.map { it.copy(confirmed = true) })
        // a review of an older revision is not accepted
        assertFailsWith<CharacterException> { l.approve(c.id, draft.id, full.copy(identity = full.identity.copy(revision = 1))) }
        c = l.approve(c.id, draft.id, full)
        assertEquals(full, c.versions.last().review, "the review is recorded with the version")
        assertEquals(1, c.activeVersion, "the locked version stays in use")
        assertTrue(l.verifyIdentity(c.id).ok)
    }

    @Test fun charactersWithoutAChecklistApproveAsBefore() {
        val l = lib()
        var c = l.create("Plain", CharacterKind.TWO_D)
        c = l.addReference(c.id, characterPng().inputStream(), "ref.png", ReferenceView.PRIMARY)
        c = l.approve(c.id, l.generateDraft(c.id, DraftRecipe()).drafts.single().id)
        assertNull(c.versions.single().review)
        assertNull(l.reviewData(c.id, c.drafts.single().id), "no identity, nothing to review against")
    }

    @Test fun modelSnapshotsAreDerivedAndLeftOutOfDraftsByDefault() {
        val l = lib()
        var c = l.create("Mixed", CharacterKind.TWO_D)
        c = l.addReference(c.id, characterPng().inputStream(), "drawing.png", ReferenceView.PRIMARY)
        c = l.addReference(c.id, characterPng(body = 0x30A030).inputStream(), "3d-snapshot.png", ReferenceView.SIDE, fromModel = true)
        assertEquals(listOf(false, true), c.references.map { it.isModelSnapshot })
        c = l.generateDraft(c.id, DraftRecipe())
        assertEquals(listOf(ReferenceView.PRIMARY), c.drafts.last().images.map { it.view }, "drafts come from the drawings only")
        c = l.generateDraft(c.id, DraftRecipe(includeModelSnapshots = true))
        assertEquals(listOf(ReferenceView.PRIMARY, ReferenceView.SIDE), c.drafts.last().images.map { it.view })
        // a character with only snapshots still makes drafts from them
        var s = l.create("3D only", CharacterKind.THREE_D)
        s = l.addReference(s.id, characterPng().inputStream(), "3d-snapshot.png", ReferenceView.PRIMARY, fromModel = true)
        assertEquals(1, l.generateDraft(s.id, DraftRecipe()).drafts.single().images.size)
        // snapshots stored before the flag existed are recognised by name
        val old = studio.unwritten.core.util.StudioJson.decodeFromString(studio.unwritten.core.channels.CharacterReference.serializer(),
            """{"id":"ref_x","view":"PRIMARY","originalFile":"a","workingFile":"b","sha256":"c","width":1,"height":1,"hasAlpha":true,"addedAt":0,"sourceName":"3d-snapshot.png"}""")
        assertTrue(old.isModelSnapshot && !old.fromModel)
    }

    @Test fun lineageBecomesStaleWhenTheIdentityChanges() {
        val l = lib()
        var c = lockedWithChecklist(l)
        val m = l.create("Hero 3D", CharacterKind.THREE_D)
        l.setIdentitySource(m.id, c.id)
        val model = l.importModel(m.id, glbBytes().inputStream(), "hero.glb").model!!
        assertFalse(l.lineage(model.identity!!).stale)
        l.setPalette(c.id, listOf(PaletteColor("Gold", 0xD4AF37)))
        val st = l.lineage(model.identity!!)
        assertTrue(st.stale); assertFalse(st.versionChanged)
        assertEquals(model.identity!!.revision + 1, st.currentRevision)
        // a new approved version becoming the source of truth also changes the version
        c = l.approve(c.id, l.generateDraft(c.id, DraftRecipe()).drafts.last().id, l.reviewData(c.id, l.require(c.id).drafts.last().id)!!.let { d ->
            IdentityReview(1L, d.link, d.revision.checklist.map { ChecklistAnswer(it, true) }, d.palette) })
        l.changeLockedVersion(c.id, 2, confirmedByUser = true)
        assertTrue(l.lineage(model.identity!!).versionChanged)
        l.unlockIdentity(c.id, confirmedByUser = true)
        assertTrue(l.lineage(model.identity!!).stale)
    }
}
