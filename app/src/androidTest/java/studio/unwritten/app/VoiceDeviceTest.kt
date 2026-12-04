package studio.unwritten.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import studio.unwritten.app.tts.KokoroInstalls
import studio.unwritten.app.tts.SystemLanguageStatus
import studio.unwritten.app.tts.TtsSlot
import studio.unwritten.app.tts.VoiceCatalog
import studio.unwritten.core.model.Language
import studio.unwritten.core.narration.KokoroV1Voices
import studio.unwritten.core.narration.TtsEngineKind
import java.io.File

/**
 * Speech engines on a real Android runtime. Android TTS: detection always; synthesis when the device has
 * offline English data. Kokoro: requires the model to be placed in the app's models directory beforehand
 * (CI does this); with instrumentation argument requireKokoro=true a missing model is a failure, not a skip.
 */
@RunWith(AndroidJUnit4::class)
class VoiceDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val models = File(ctx.filesDir, "models")

    @Test fun systemTtsDetectionReportsEveryLanguage() = runBlocking {
        val s = VoiceCatalog.load(ctx, models)
        println("VOICE-TEST system engines=${s.systemStatus?.engines} default=${s.systemStatus?.defaultEngine} status=${s.systemStatus?.languages} voices=${s.system.size} error=${s.systemError}")
        if (s.systemError == null) {
            val st = s.systemStatus!!
            assertEquals(Language.entries.toSet(), st.languages.keys)
            // Offered voices are exactly those that can narrate offline.
            s.system.forEach { v -> assertTrue(v.id.startsWith(TtsEngineKind.SYSTEM.prefix)); assertTrue(v.narrationLanguages.isNotEmpty()) }
            Language.entries.forEach { l -> if (st.languages[l] != SystemLanguageStatus.AVAILABLE) assertTrue("no $l voices offered without data", s.compatible(TtsEngineKind.SYSTEM, l).isEmpty() || st.languages[l] == SystemLanguageStatus.AVAILABLE) }
        }
    }

    @Test fun systemTtsSynthesisesWithSelectedSpeed() = runBlocking {
        val s = VoiceCatalog.load(ctx, models)
        val en = s.compatible(TtsEngineKind.SYSTEM, Language.EN).firstOrNull()
        assumeTrue("device has no offline English system voice", en != null)
        val text = VoiceCatalog.previewSentence(Language.EN)
        val slow = synth(en!!.id, 0.7, text); val fast = synth(en.id, 1.4, text)
        println("VOICE-TEST system ${en.id}: 0.7x=${"%.2f".format(slow)}s 1.4x=${"%.2f".format(fast)}s")
        assertTrue("speech produced", slow > 1.0 && fast > 0.5)
        assertTrue("higher speed gives shorter audio", fast < slow * 0.85)
    }

    @Test fun kokoroHas54SpeakersAndUsesTheChosenVoiceAndSpeed() = runBlocking {
        val k = KokoroInstalls.inspect(models)
        val required = args.getString("requireKokoro") == "true"
        println("VOICE-TEST kokoro runtime=${k.runtimeIncluded} problem=${k.problem} speakers=${k.speakerCount} dir=${k.dir}")
        if (required) assertNull("Kokoro must be usable: ${k.problem}", k.problem) else assumeTrue("Kokoro not installed on this device", k.usable)
        assertEquals(54, k.speakerCount)
        assertEquals(54, k.options.size)
        val text = "The company reported one hundred billion dollars in revenue."
        val michael = synth("kokoro:am_michael", 0.95, text)
        val michaelFast = synth("kokoro:am_michael", 1.4, text)
        val emma = synth("kokoro:bf_emma", 0.95, text)
        println("VOICE-TEST kokoro am_michael 0.95x=${"%.2f".format(michael)}s 1.4x=${"%.2f".format(michaelFast)}s bf_emma=${"%.2f".format(emma)}s")
        assertTrue(michael > 1.0 && emma > 1.0)
        assertTrue("speed changes the audio", michaelFast < michael * 0.85)
        assertEquals(16, KokoroV1Voices.sid("am_michael"))
    }

    private suspend fun synth(voiceId: String, speed: Double, text: String): Double {
        val slot = TtsSlot(ctx, { voiceId }, models, File(ctx.cacheDir, "tts"))
        try {
            val tts = slot.acquire()
            tts.check(voiceId, Language.EN, speed)?.let { fail(it) }
            return tts.synthesize(text, voiceId, speed, Language.EN).durationSec
        } finally { slot.release() }
    }
}
