package studio.unwritten.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import studio.unwritten.app.channels.AndroidImageProcessor
import studio.unwritten.app.channels.ChannelRepository
import studio.unwritten.app.channels.CharacterRepository
import studio.unwritten.app.channels.AndroidPixelIO
import studio.unwritten.core.character.CharacterLibrary
import studio.unwritten.app.data.Settings
import studio.unwritten.core.channels.*
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.ProductionSettings
import studio.unwritten.core.narration.LanguageVoice
import studio.unwritten.core.narration.VoiceSettings
import studio.unwritten.core.pipeline.ProjectStore
import studio.unwritten.core.util.StudioJson
import java.io.File

/** Channel storage, image import, migration and per-channel project creation on a real Android runtime. */
@RunWith(AndroidJUnit4::class)
class ChannelsDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File

    @Before fun setUp() {
        root = File(ctx.cacheDir, "channel-test-" + System.nanoTime()).apply { mkdirs() }
    }

    private fun repo(dir: String = "channels") = ChannelRepository(ctx, ChannelStore(File(root, dir), AndroidImageProcessor()), Settings(ctx),
        CharacterRepository(ctx, CharacterLibrary(File(root, "characters-$dir"), AndroidImageProcessor(), AndroidPixelIO())))

    private fun png(w: Int, h: Int, transparent: Boolean): Uri {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        if (!transparent) c.drawColor(Color.DKGRAY)
        c.drawOval(w * 0.2f, h * 0.1f, w * 0.8f, h * 0.9f, Paint().apply { color = Color.MAGENTA })
        val f = File(root, "img_${System.nanoTime()}.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    @Test fun twoChannelsKeepIndependentSettingsAndSurviveReload() = runBlocking {
        val r = repo(); r.init()
        val a = r.create("Channel A", "first"); val b = r.create("Channel B", "second")
        r.update(a.id) { it.copy(voice = it.voice.with(Language.EN, LanguageVoice("kokoro:bf_emma", 1.2)), instructions = "A only") }
        r.setActive(b.id)
        val r2 = repo(); r2.init()                      // fresh instance, reads only from disk
        val a2 = r2.channels.value.first { it.id == a.id }; val b2 = r2.channels.value.first { it.id == b.id }
        assertEquals("kokoro:bf_emma", a2.voice.forLanguage(Language.EN).voiceId)
        assertEquals(1.2, a2.voice.forLanguage(Language.EN).speed, 0.0)
        assertEquals("kokoro:am_michael", b2.voice.forLanguage(Language.EN).voiceId)
        assertEquals(0.95, b2.voice.forLanguage(Language.EN).speed, 0.0)
        assertEquals("", b2.instructions)
        assertEquals(b.id, r2.active.value?.id)
        r2.delete(a.id)
        assertNull(r2.channels.value.firstOrNull { it.id == a.id })
        assertNotNull(r2.channels.value.firstOrNull { it.id == b.id })
    }

    @Test fun characterImageImportKeepsOriginalAndTransparency() = runBlocking {
        val r = repo(); r.init()
        val ch = r.create("Character", "")
        val src = png(400, 700, transparent = true)
        val withRef = r.addReference(ch.id, src, ReferenceView.PRIMARY)
        val ref = withRef.character.references.single()
        assertEquals(CharacterMode.REFERENCE_IMAGE, withRef.character.mode)
        assertTrue("transparency detected", ref.hasAlpha)
        assertEquals(400, ref.width); assertEquals(700, ref.height)
        val original = r.store.originalFile(withRef, ref)
        assertArrayEquals("original kept byte-for-byte", File(src.path!!).readBytes(), original.readBytes())
        assertTrue(r.workingFile(withRef, ref).length() > 0)
        // Replace, then delete: files of the old reference are gone, the channel stays consistent.
        val replaced = r.replaceReference(ch.id, ref.id, png(300, 300, transparent = false))
        val ref2 = replaced.character.references.single()
        assertFalse(ref2.hasAlpha)
        assertFalse(original.exists())
        val cleared = r.removeReference(ch.id, ref2.id)
        assertTrue(cleared.character.references.isEmpty())
        assertEquals(CharacterMode.BUILTIN, cleared.character.mode)
    }

    @Test fun exifRotationIsApplied() = runBlocking {
        val b = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val f = File(root, "rot.jpg"); f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(f.absolutePath).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        val r = repo(); r.init()
        val ch = r.create("Rotated", "")
        val ref = r.addReference(ch.id, Uri.fromFile(f), ReferenceView.PRIMARY).character.references.single()
        assertEquals("width after rotation", 100, ref.width)
        assertEquals("height after rotation", 200, ref.height)
    }

    @Test fun notAnImageIsRejected() = runBlocking {
        val r = repo(); r.init()
        val ch = r.create("Bad", "")
        val f = File(root, "x.png").apply { writeText("not an image") }
        try { r.addReference(ch.id, Uri.fromFile(f), ReferenceView.PRIMARY); fail("expected rejection") } catch (e: ChannelException) { }
        assertTrue(r.channels.value.first { it.id == ch.id }.character.references.isEmpty())
    }

    @Test fun legacySettingsMigrateIntoFirstChannelOnce() = runBlocking {
        val prefs = ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        try {
            val legacy = VoiceSettings(language = Language.DE, voices = mapOf(Language.EN to "kokoro:bm_george", Language.ES to "system:default", Language.DE to "system:de-de-x-deb-local"), speed = 1.1)
            prefs.edit().clear().putString("voice_settings", StudioJson.encodeToString(VoiceSettings.serializer(), legacy)).commit()
            val r = repo("migrate"); r.init()
            val ch = r.channels.value.single()
            assertEquals(Language.DE, ch.language)
            assertEquals("kokoro:bm_george", ch.voice.forLanguage(Language.EN).voiceId)
            assertEquals("system:de-de-x-deb-local", ch.voice.forLanguage(Language.DE).voiceId)
            assertEquals(1.1, ch.voice.forLanguage(Language.DE).speed, 0.0)
            r.delete(ch.id)
            val again = repo("migrate"); again.init()
            assertTrue("migration does not run twice", again.channels.value.isEmpty())
        } finally {
            prefs.edit().clear().apply { before.forEach { (k, v) -> when (v) { is String -> putString(k, v); is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is Long -> putLong(k, v); is Float -> putFloat(k, v) } } }.commit()
        }
    }

    @Test fun projectsUseOnlyTheirOwnChannel() = runBlocking {
        val r = repo(); r.init()
        val a = r.create("A", ""); val b = r.create("B", "")
        r.update(a.id) { it.copy(voice = it.voice.with(Language.EN, LanguageVoice("kokoro:af_heart", 1.3)), instructions = "brief A") }
        r.addReference(b.id, png(300, 500, true), ReferenceView.PRIMARY)
        r.update(b.id) { it.copy(instructions = "brief B") }
        val projects = ProjectStore(File(root, "projects"))
        val pa = ProjectFactory.create(projects, r.store, a.id, "Topic for A", "u1", Language.EN, ProductionSettings())
        val pb = ProjectFactory.create(projects, r.store, b.id, "Topic for B", "u1", Language.EN, ProductionSettings())
        assertEquals(a.id, pa.settings.channelId); assertEquals(b.id, pb.settings.channelId)
        assertEquals("kokoro:af_heart", pa.settings.voiceId); assertEquals(1.3, pa.settings.voiceSpeed, 0.0)
        assertEquals("kokoro:am_michael", pb.settings.voiceId); assertEquals(0.95, pb.settings.voiceSpeed, 0.0)
        assertEquals("brief A", pa.settings.channelInstructions); assertEquals("brief B", pb.settings.channelInstructions)
        assertEquals(CharacterMode.BUILTIN, pa.settings.presenter.mode)
        assertEquals(CharacterMode.REFERENCE_IMAGE, pb.settings.presenter.mode)
        assertTrue(pb.settings.presenter.images.all { File(it.path).isFile && it.path.contains(pb.id) })
        // Deleting channel B does not touch its project or the copied character image
        r.delete(b.id)
        assertTrue(File(pb.settings.presenter.images.first().path).isFile)
        assertNotNull(projects.loadProject(pb.id))
    }
}
