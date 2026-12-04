package studio.unwritten.app

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import studio.unwritten.app.channels.AndroidImageProcessor
import studio.unwritten.app.channels.AndroidPixelIO
import studio.unwritten.app.channels.ChannelRepository
import studio.unwritten.app.channels.CharacterRepository
import studio.unwritten.app.data.Settings
import studio.unwritten.core.channels.*
import studio.unwritten.core.character.CharacterKind
import studio.unwritten.core.character.CharacterLibrary
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.ProductionSettings
import studio.unwritten.core.pipeline.ProjectStore
import java.io.File

/**
 * Channels are internal workspaces of the app on a real Android runtime: every project and character belongs to
 * one channel, nothing leaks between channels, the active channel persists, and no external account is involved.
 */
@RunWith(AndroidJUnit4::class)
class ChannelWorkspaceDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(ctx.cacheDir, "workspace-test-" + System.nanoTime()).apply { mkdirs() }
    private val projects = ProjectStore(File(root, "projects"))
    private fun library() = CharacterLibrary(File(root, "characters"), AndroidImageProcessor(), AndroidPixelIO())
    private fun repo(): Pair<ChannelRepository, CharacterRepository> {
        val chars = CharacterRepository(ctx, library())
        return ChannelRepository(ctx, ChannelStore(File(root, "channels"), AndroidImageProcessor()), Settings(ctx), chars, projects) to chars
    }

    @Test fun charactersProjectsAndTheActiveChannelStaySeparate() = runBlocking {
        val (channels, chars) = repo(); channels.init()
        val a = channels.create("Alpha", ""); val b = channels.create("Beta", "")
        val ca = chars.create("Alpha hero", CharacterKind.TWO_D, a.id)
        val cb = chars.create("Beta hero", CharacterKind.TWO_D, b.id)
        assertEquals(listOf(ca.id), chars.library.listForChannel(a.id).map { it.id })
        assertEquals(listOf(cb.id), chars.library.listForChannel(b.id).map { it.id })

        // projects are owned by the channel they are made in
        val pa = ProjectFactory.create(projects, channels.store, a.id, "Alpha topic", "u", Language.EN, ProductionSettings(), library = chars.library)
        val pb = ProjectFactory.create(projects, channels.store, b.id, "Beta topic", "u", Language.EN, ProductionSettings(), library = chars.library)
        assertEquals(a.id, pa.settings.channelId); assertEquals(b.id, pb.settings.channelId)

        // a character of one channel can never become another channel's default
        channels.assignCharacter(a.id, ca.id)
        assertThrows(ChannelException::class.java) { runBlocking { channels.assignCharacter(b.id, ca.id) } }
        assertNull(channels.channels.value.first { it.id == b.id }.character.libraryId)
        val pb2 = ProjectFactory.create(projects, channels.store, b.id, "Beta second", "u", Language.EN, ProductionSettings(), library = chars.library)
        assertNull("beta's video does not get alpha's character", pb2.settings.characterId)
        assertEquals(setOf(pb.id, pb2.id), projects.listProjects().filter { it.settings.channelId == b.id }.map { it.id }.toSet())

        // the active channel survives an app restart (a new repository over the same files)
        channels.setActive(b.id)
        val (again, _) = repo(); again.init()
        assertEquals(b.id, again.active.value?.id)
        // restarting changes no ownership
        assertEquals(a.id, library().require(ca.id).ownerChannelId)
        assertEquals(b.id, projects.loadProject(pb.id)!!.settings.channelId)
    }

    @Test fun duplicateGetsItsOwnCharacterAndDeleteLosesNothing() = runBlocking {
        val (channels, chars) = repo(); channels.init()
        val a = channels.create("Source", "")
        val c = chars.create("Host", CharacterKind.TWO_D, a.id)
        channels.assignCharacter(a.id, c.id)
        val copy = channels.duplicate(a.id, "Copy")
        val copyChar = copy.character.libraryId!!
        assertNotEquals("the copy has its own character", c.id, copyChar)
        assertEquals(copy.id, chars.library.require(copyChar).ownerChannelId)
        chars.library.rename(copyChar, "Changed in copy")
        assertEquals("Host", chars.library.require(c.id).name)

        // the copy's character has no approved version, so the copy's video is made with no character
        channels.assignCharacter(copy.id, null)
        val p = ProjectFactory.create(projects, channels.store, copy.id, "Copy topic", "u", Language.EN, ProductionSettings(), library = chars.library)
        channels.setActive(a.id)
        channels.delete(copy.id)
        // its project and character are kept and moved to the active workspace, never left unreachable
        assertEquals(a.id, projects.loadProject(p.id)!!.settings.channelId)
        assertEquals(a.id, chars.library.require(copyChar).ownerChannelId)
    }

    @Test fun dataFromEarlierVersionsIsMigratedWithoutLoss() = runBlocking {
        // Earlier versions: characters had no owner, one character was shared by two channels, projects had no channel.
        val store = ChannelStore(File(root, "channels"), AndroidImageProcessor())
        val lib = library()
        val first = store.create("First"); val second = store.create("Second")
        val shared = lib.create("Shared", CharacterKind.TWO_D)
        val spare = lib.create("Spare", CharacterKind.TWO_D)
        val legacy = ProjectFactory.create(projects, store, first.id, "Legacy topic", "u", Language.EN, ProductionSettings(), library = lib)
            .let { it.copy(settings = it.settings.copy(channelId = null)) }.also { projects.saveProject(it) }
        for (ch in listOf(first, second)) store.update(ch.id) { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = shared.id)) }

        val (channels, chars) = repo(); channels.init()
        val all = chars.library.list()
        assertEquals("one copy for the second channel; nothing deleted", 3, all.size)
        assertEquals(first.id, chars.library.require(shared.id).ownerChannelId)
        val secondChar = channels.channels.value.first { it.id == second.id }.character.libraryId!!
        assertNotEquals(shared.id, secondChar)
        assertEquals(second.id, chars.library.require(secondChar).ownerChannelId)
        assertNotNull("unused character gets an owner", chars.library.require(spare.id).ownerChannelId)
        assertEquals(first.id, projects.loadProject(legacy.id)!!.settings.channelId)
        // running it again changes nothing
        val (twice, chars2) = repo(); twice.init()
        assertEquals(3, chars2.library.list().size)
    }

    @Test fun noExternalAccountIsNeeded() {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        val perms = info.requestedPermissions.orEmpty().toList()
        for (p in listOf("android.permission.GET_ACCOUNTS", "android.permission.USE_CREDENTIALS", "android.permission.MANAGE_ACCOUNTS", "android.permission.AUTHENTICATE_ACCOUNTS"))
            assertFalse("no account permission ($p)", p in perms)
        // creating a channel works with no account and no network: it is a local folder
        runBlocking {
            val (channels, _) = repo(); channels.init()
            val ch = channels.create("Offline channel", "")
            assertTrue(File(root, "channels/${ch.id}").isDirectory)
        }
        for (cls in listOf("com.google.android.gms.auth.api.signin.GoogleSignIn", "com.google.api.services.youtube.YouTube", "net.openid.appauth.AuthorizationService"))
            assertNull("no sign-in library bundled ($cls)", runCatching { Class.forName(cls) }.getOrNull())
    }
}
