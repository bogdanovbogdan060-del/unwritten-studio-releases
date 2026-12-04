package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class VoiceTest {
    private fun kokoroOptions(lexicon: Boolean = true) = KokoroV1Voices.SPEAKERS.map { n ->
        VoiceOption("kokoro:$n", n, TtsEngineKind.KOKORO, KokoroV1Voices.voiceLanguageCode(n), KokoroV1Voices.narrationLanguages(n, lexicon))
    }

    @Test fun kokoroCatalogueMatchesUpstreamShape() {
        assertEquals(54, KokoroV1Voices.SPEAKERS.size)
        assertEquals(54, KokoroV1Voices.SPEAKERS.toSet().size, "no duplicates")
        assertEquals(16, KokoroV1Voices.sid("am_michael"))
        assertEquals("em_santa", KokoroV1Voices.SPEAKERS.last())
        assertNull(KokoroV1Voices.sid("am_nobody"))
        assertEquals(54, KokoroV1Voices.speakerCount(54 * 510L * 256 * 4))
        assertNull(KokoroV1Voices.speakerCount(54 * 510L * 256 * 4 + 7), "partial/corrupt voices.bin")
    }

    @Test fun defaultsAreMichaelAt095() {
        val s = VoiceSettings()
        assertEquals("kokoro:am_michael", s.voiceFor(Language.EN))
        assertEquals(0.95, s.speed)
        assertEquals("system:default", s.voiceFor(Language.DE))
    }

    @Test fun validatorRejectsUnsupportedChoicesWithReasons() {
        val k = kokoroOptions()
        assertNull(VoiceValidator.check("kokoro:am_michael", Language.EN, 0.95, k))
        assertNull(VoiceValidator.check("kokoro:bf_emma", Language.EN, 1.0, k))
        assertTrue(VoiceValidator.check("kokoro:am_michael", Language.DE, 0.95, k)!!.contains("English narration only"))
        assertTrue(VoiceValidator.check("kokoro:ef_dora", Language.ES, 0.95, k)!!.contains("cannot narrate Spanish"))
        assertTrue(VoiceValidator.check("kokoro:am_ghost", Language.EN, 0.95, k)!!.contains("not available"))
        assertTrue(VoiceValidator.check("kokoro:am_michael", Language.EN, 3.0, k)!!.contains("outside the supported range"))
        assertTrue(VoiceValidator.check("elevenlabs:x", Language.EN, 1.0, k)!!.contains("Unknown voice"))
        // without an English lexicon, no Kokoro voice may narrate
        assertNotNull(VoiceValidator.check("kokoro:am_michael", Language.EN, 0.95, kokoroOptions(lexicon = false)))
    }

    /** Engine that refuses German, like Kokoro does, and records whether synthesis was ever attempted. */
    private class EnglishOnlyTts : TtsEngine {
        var synthCalls = 0
        override val info = TtsInfo("test", "en-only", 24000, true, isTestDouble = true)
        override fun voices() = emptyList<VoiceInfo>()
        override fun check(voiceId: String, language: Language, speed: Double) =
            VoiceValidator.check(voiceId, language, speed, listOf(VoiceOption("kokoro:am_michael", "am_michael", TtsEngineKind.KOKORO, "en-US", setOf(Language.EN))))
        override suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): studio.unwritten.core.audio.PcmClip {
            synthCalls++; return studio.unwritten.core.audio.PcmClip(FloatArray(2400) { 0.1f }, 24000)
        }
    }

    @Test fun narrationStopsWithClearErrorInsteadOfSwitchingVoices() = runTest {
        val tmp: File = Files.createTempDirectory("voice").toFile()
        val tts = EnglishOnlyTts()
        val script = Script("T", Language.DE, StoryAngle("a", "q", "c", "s", "s", "r", emptyList()), emptyList(),
            Hook(HookTechnique.MYSTERY, "Ein Satz zum Testen der Stimme."), listOf(Chapter(1, "K", "p", 10, listOf(ScriptSegment("ch1_p1", "Noch ein Satz.")))), 60)
        val e = assertFailsWith<ProductionException> {
            NarrationBuilder(tts, File(tmp, "c")).build(script, ProductionSettings(language = Language.DE, voiceId = "kokoro:am_michael", voiceSpeed = 0.95), emptyMap(), File(tmp, "n.wav")) {}
        }
        assertEquals(ErrorCodes.TTS_UNSUPPORTED_VOICE, e.error.code)
        assertFalse(e.error.recoverable)
        assertEquals(0, tts.synthCalls, "no audio is produced with a substitute voice")
        // the same voice in English goes through and is used as configured
        val ok = NarrationBuilder(tts, File(tmp, "c2")).build(script.copy(language = Language.EN), ProductionSettings(language = Language.EN, voiceId = "kokoro:am_michael", voiceSpeed = 0.95), emptyMap(), File(tmp, "n2.wav")) {}
        assertEquals("kokoro:am_michael", ok.voiceId)
        assertTrue(tts.synthCalls > 0)
    }
}
