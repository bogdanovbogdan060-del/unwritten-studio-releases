package studio.unwritten.core

import kotlinx.serialization.json.*
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.character.*
import studio.unwritten.core.util.StudioJson
import studio.unwritten.core.util.sha256Hex
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class IdentityTest {
    private val tmp: File = Files.createTempDirectory("identity").toFile()
    private fun lib() = CharacterLibrary(File(tmp, "characters"), TestImages(), TestPixels())

    /** A 2D character with two references and an approved, active version 1 (like THE UNWRITTEN today). */
    private fun approvedCharacter(l: CharacterLibrary): LibraryCharacter {
        val c = l.create("THE UNWRITTEN", CharacterKind.TWO_D)
        l.addReference(c.id, characterPng(body = 0x1A1A1A).inputStream(), "front.png", ReferenceView.PRIMARY)
        l.addReference(c.id, characterPng(body = 0xD4AF37).inputStream(), "mask.jpg", ReferenceView.PORTRAIT)
        val d = l.generateDraft(c.id, DraftRecipe(DraftStyle.CUTOUT)).drafts.single()
        return l.approve(c.id, d.id)
    }

    /** SHA-256 of every file under the character directory, by relative path. */
    private fun snapshot(l: CharacterLibrary, id: String): Map<String, String> {
        val d = l.dir(id)
        return d.walkTopDown().filter { it.isFile }.associate { it.relativeTo(d).path to sha256Hex(it.readBytes()) }
    }

    @Test fun lockingCopiesTheApprovedIdentityByteForByteAndChangesNothingElse() {
        val l = lib()
        val c = approvedCharacter(l)
        val before = snapshot(l, c.id)
        assertFailsWith<CharacterException> { l.lockIdentity(c.id, confirmedByUser = false) }
        val locked = l.lockIdentity(c.id, confirmedByUser = true, now = 1000)
        assertEquals(1, locked.lockedVersion)
        assertEquals(1, locked.activeVersion, "the version in use is unchanged")
        val rev = locked.identity!!.current
        assertEquals(1, rev.revision); assertEquals(IdentityChange.LOCKED, rev.change)
        // every pre-existing file is untouched; only identity/ files were added (and character.json rewritten)
        val after = snapshot(l, c.id)
        for ((path, sha) in before) if (path != "character.json") assertEquals(sha, after[path], "unchanged: $path")
        assertTrue((after.keys - before.keys).all { it.startsWith("identity/") }, (after.keys - before.keys).toString())
        assertEquals(c.copy(updatedAt = 0), l.require(c.id).copy(identity = null, updatedAt = 0), "nothing but the identity changed in the record")
        // the identity holds exact copies of the approved images and of the original uploads
        val approved = rev.files.filter { it.role == IdentityFileRole.APPROVED_IMAGE }
        assertEquals(c.approved!!.images.map { it.sha256 }, approved.map { it.sha256 })
        val originals = rev.files.filter { it.role == IdentityFileRole.ORIGINAL_REFERENCE }
        assertEquals(c.references.map { it.sha256 }, originals.map { it.sha256 })
        for (f in rev.files) assertEquals(f.sha256, sha256Hex(File(l.dir(c.id), f.file).readBytes()))
        assertContentEquals(l.file(c, c.references[1].originalFile).readBytes(), File(l.dir(c.id), originals[1].file).readBytes())
        assertTrue(l.verifyIdentity(c.id).ok)
    }

    @Test fun lockedIdentityCannotBeChangedByAccident() {
        val l = lib()
        val c = approvedCharacter(l)
        l.lockIdentity(c.id, true)
        // a newly approved version does not replace the locked one in use
        var ch = l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER))
        ch = l.approve(c.id, ch.drafts.last().id)
        assertEquals(2, ch.versions.size); assertEquals(1, ch.activeVersion); assertEquals(1, ch.lockedVersion)
        // switching away from the locked version needs confirmation and never changes the lock
        assertEquals("identity_locked", assertFailsWith<CharacterException> { l.restoreVersion(c.id, 2) }.code)
        ch = l.restoreVersion(c.id, 2, confirmedByUser = true)
        assertEquals(2, ch.activeVersion); assertEquals(1, ch.lockedVersion)
        // the locked version cannot be deleted even when it is not the one in use, nor can the character
        assertEquals("identity_locked", assertFailsWith<CharacterException> { l.deleteVersion(c.id, 1) }.code)
        ch = l.restoreVersion(c.id, 1)
        assertEquals("identity_locked", assertFailsWith<CharacterException> { l.delete(c.id, confirmedByUser = true) }.code)
        // removing or replacing working references does not touch the identity's own copies
        val idFiles = ch.identity!!.current.files
        l.replaceReference(c.id, ch.references[0].id, characterPng(body = 0x00FF00).inputStream(), "other.png")
        l.removeReference(c.id, l.require(c.id).references.last().id)
        for (f in idFiles) assertEquals(f.sha256, sha256Hex(File(l.dir(c.id), f.file).readBytes()))
        assertEquals(idFiles, l.require(c.id).identity!!.current.files)
        // identity files are write-once
        assertFalse(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE in Files.getPosixFilePermissions(File(l.dir(c.id), idFiles[0].file).toPath()), "identity files are read-only")
        // an older app that rewrites character.json without the identity cannot drop it: it is restored from the revision files
        val json = File(l.dir(c.id), "character.json")
        val stripped = StudioJson.parseToJsonElement(json.readText()).jsonObject.filterKeys { it != "identity" }
        json.writeText(JsonObject(stripped).toString())
        assertEquals(1, lib().require(c.id).lockedVersion)
        // tampering is detected
        val f = File(l.dir(c.id), idFiles[0].file); f.setWritable(true); f.appendBytes(byteArrayOf(1))
        val check = l.verifyIdentity(c.id)
        assertFalse(check.ok); assertTrue(check.problems.single().startsWith("changed: identity/files/"))
    }

    @Test fun paletteChecklistAndCloseUpsAreRevisionsWithHistory() {
        val l = lib()
        val c = approvedCharacter(l)
        assertEquals("identity_not_locked", assertFailsWith<CharacterException> { l.setPalette(c.id, listOf(PaletteColor("Gold", 0xD4AF37))) }.code)
        l.lockIdentity(c.id, true)
        var ch = l.setPalette(c.id, listOf(PaletteColor(" Mask gold ", 0xD4AF37), PaletteColor("Suit black", 0x1A1A1A)))
        assertEquals(listOf("#D4AF37", "#1A1A1A"), ch.identity!!.current.palette.map { it.hex })
        assertEquals("Mask gold", ch.identity!!.current.palette[0].name)
        ch = l.setChecklist(c.id, listOf("Gold mask with angled brows", "  ", "Gold U insignia on the chest"))
        assertEquals(2, ch.identity!!.current.checklist.size)
        val closeUp = characterPng(body = 0xD4AF37, w = 200, h = 200)
        ch = l.addIdentityCloseUp(c.id, closeUp.inputStream(), "mask_profile.png", "Mask profile")
        val cu = ch.identity!!.current.files.single { it.role == IdentityFileRole.CLOSE_UP }
        assertEquals("Mask profile", cu.label); assertContentEquals(closeUp, File(l.dir(c.id), cu.file).readBytes())
        assertFailsWith<CharacterException> { l.addIdentityCloseUp(c.id, "nope".byteInputStream(), "x.png", "X") }
        // unchanged input makes no new revision
        assertEquals(4, l.setChecklist(c.id, listOf("Gold mask with angled brows", "Gold U insignia on the chest")).identity!!.revisions.size)
        val revs = ch.identity!!.revisions
        assertEquals(listOf(IdentityChange.LOCKED, IdentityChange.PALETTE, IdentityChange.CHECKLIST, IdentityChange.CLOSE_UP), revs.map { it.change })
        assertEquals(listOf(1, 2, 3, 4), revs.map { it.revision })
        assertTrue(revs[1].checklist.isEmpty() && revs[0].palette.isEmpty(), "earlier revisions keep their own state")
        // every revision is also a write-once file
        assertEquals(4, File(l.dir(c.id), "identity").listFiles { f -> f.name.startsWith("rev_") }!!.size)
        assertTrue(l.verifyIdentity(c.id).ok)
    }

    @Test fun draftsVersionsAndModelsRecordTheIdentityTheyWereMadeFrom() {
        val l = lib()
        val c = approvedCharacter(l)
        assertNull(c.drafts.single().identity, "no identity before locking")
        l.lockIdentity(c.id, true)
        l.setPalette(c.id, listOf(PaletteColor("Gold", 0xD4AF37)))
        var ch = l.generateDraft(c.id, DraftRecipe(DraftStyle.ORIGINAL))
        val link = ch.drafts.last().identity!!
        assertEquals(c.id, link.characterId); assertEquals(2, link.revision); assertEquals(1, link.approvedVersion)
        assertEquals(sha256Hex(File(l.dir(c.id), "identity/rev_0002.json").readBytes()), link.recordSha256)
        ch = l.approve(c.id, ch.drafts.last().id)
        assertEquals(link, ch.versions.last().identity, "the version keeps the draft's lineage")
        // a 3D character follows the 2D identity: its models record it
        val m = l.create("THE UNWRITTEN 3D", CharacterKind.THREE_D)
        assertEquals("identity_not_locked", assertFailsWith<CharacterException> { l.setIdentitySource(m.id, l.create("Other", CharacterKind.TWO_D).id) }.code)
        l.setIdentitySource(m.id, c.id)
        val imported = l.importModel(m.id, glbBytes().inputStream(), "hero.glb")
        assertEquals(c.id, imported.model!!.identity!!.characterId); assertEquals(2, imported.model!!.identity!!.revision)
        val front = File(tmp, "front.png").also { TestPixels().writePng(Pixels(200, 400, figure(200, 400, 0xFF3060C0.toInt())), it) }
        l.addModelInput(m.id, front.inputStream(), "front.png", TurnaroundView.FRONT)
        val withDraft = l.generateModelDraft(m.id, sideFacesRight = true, resolution = 40)
        assertEquals(c.id, withDraft.modelDrafts.single().identity!!.characterId)
        assertEquals(withDraft.modelDrafts.single().identity, l.useModelDraft(m.id, withDraft.modelDrafts.single().id).model!!.identity)
    }

    @Test fun changingOrUnlockingTheIdentityIsExplicitAndKeepsHistory() {
        val l = lib()
        val c = approvedCharacter(l)
        l.lockIdentity(c.id, true)
        var ch = l.approve(c.id, l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER)).drafts.last().id)
        assertFailsWith<CharacterException> { l.changeLockedVersion(c.id, 2, confirmedByUser = false) }
        ch = l.changeLockedVersion(c.id, 2, confirmedByUser = true)
        assertEquals(2, ch.lockedVersion); assertEquals(2, ch.activeVersion)
        assertEquals(1, ch.identity!!.revisions[0].approvedVersion, "revision 1 still describes version 1")
        assertTrue(File(l.dir(c.id), ch.identity!!.revisions[0].files[0].file).exists(), "version 1's identity copy is kept")
        assertFailsWith<CharacterException> { l.unlockIdentity(c.id, confirmedByUser = false) }
        ch = l.unlockIdentity(c.id, confirmedByUser = true)
        assertNull(ch.lockedVersion); assertEquals(3, ch.identity!!.revisions.size)
        assertNull(l.identityLinkFor(ch), "no lineage while unlocked")
        ch = l.lockIdentity(c.id, true)
        assertEquals(4, ch.identity!!.current.revision); assertEquals(2, ch.lockedVersion)
    }

    @Test fun charactersWithoutIdentityLoadAndBehaveAsBefore() {
        val l = lib()
        val c = approvedCharacter(l)
        // a record written by the previous release (no identity fields) still loads
        val json = File(l.dir(c.id), "character.json")
        val old = StudioJson.parseToJsonElement(json.readText()).jsonObject.filterKeys { it != "identity" && it != "identitySource" }
        json.writeText(JsonObject(old).toString())
        val loaded = lib().require(c.id)
        assertNull(loaded.identity); assertNull(loaded.lockedVersion)
        val ch = l.approve(c.id, l.generateDraft(c.id, DraftRecipe(DraftStyle.STICKER)).drafts.last().id)
        assertEquals(2, ch.activeVersion, "without a lock, approving makes the new version active as before")
        l.delete(c.id, confirmedByUser = true)
        assertNull(l.get(c.id))
    }
}
