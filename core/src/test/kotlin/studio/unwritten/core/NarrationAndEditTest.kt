package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.edit.EditDecisions
import studio.unwritten.core.edit.Subtitles
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.*
import studio.unwritten.core.visual.ScenePlanner
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class NarrationAndEditTest {
    private val tmp: File = Files.createTempDirectory("ustudio").toFile()
    private val angle = StoryAngle("Enron", "How?", "c", "s", "s", "r", listOf("C1"))

    private fun script() = Script("Enron: The Vanishing Giant", Language.EN, angle, emptyList(),
        Hook(HookTechnique.MYSTERY, "In 2000 a Houston company reported \$100.8 billion in revenue. A year later it was gone. How does a giant disappear?"),
        listOf(
            Chapter(1, "The Machine", "p", 100, listOf(
                ScriptSegment("ch1_p1", "Enron reported total revenues of \$100.8 billion in 2000. The company was headquartered in Houston, Texas. Its traders moved energy across America.", listOf("C1", "C2")),
                ScriptSegment("ch1_p2", "From the outside, everything looked unstoppable. Analysts kept recommending the stock. Few asked how the profits were made.", listOf("C1")),
            ), MusicMood.DISCOVERY),
            Chapter(2, "The Fall", "p", 100, listOf(
                ScriptSegment("ch2_p1", "Enron filed for bankruptcy in December 2001. Prosecutors alleged the company hid debt from investors. A Houston jury convicted former chief executives in 2006.", listOf("C5", "C4", "C3")),
            ), MusicMood.REVEAL),
        ), 120)

    @Test fun narrationTimingsAndResumeFromCache() = runTest {
        val tts = ToneTts()
        val b = NarrationBuilder(tts, File(tmp, "cache"))
        val track = b.build(script(), ProductionSettings(), emptyMap(), File(tmp, "n.wav")) {}
        val all = track.segments.flatMap { it.sentences }
        assertEquals(12, all.size)
        assertTrue(all.zipWithNext().all { (a, c) -> c.startSec >= a.endSec + 0.25 }, "pauses between sentences")
        assertEquals("hook", track.segments.first().segmentId)
        assertTrue(track.measuredWordsPerMinute in 120.0..180.0)
        val firstCalls = tts.calls
        NarrationBuilder(tts, File(tmp, "cache")).build(script(), ProductionSettings(), emptyMap(), File(tmp, "n2.wav")) {}
        assertEquals(firstCalls, tts.calls, "second build must reuse the sentence cache")
    }

    @Test fun normalizerSpeaksFiguresPerLanguage() {
        assertEquals("100.8 billion dollars and 45 percent", TextNormalizer(Language.EN).normalize("\$100.8bn and 45%"))
        assertEquals("100,8 mil millones dólares", TextNormalizer(Language.ES).normalize("\$100.8 billion"))
        assertEquals("63,4 Milliarden Dollar", TextNormalizer(Language.DE).normalize("\$63.4 billion"))
        assertEquals("the S.E.C. said", TextNormalizer(Language.EN).normalize("the SEC said"))
    }

    @Test fun scenePlanCoversTimelineWithVarietyAndSourcedNumbers() = runTest {
        val track = NarrationBuilder(ToneTts(), File(tmp, "c2")).build(script(), ProductionSettings(), emptyMap(), File(tmp, "n3.wav")) {}
        val plan = ScenePlanner(Fixtures.dossier(), script(), track, ProductionSettings()).plan()
        val sc = plan.scenes
        assertEquals(0.0, sc.first().startSec, 1e-9)
        assertTrue(sc.zipWithNext().all { (a, b) -> kotlin.math.abs(b.startSec - a.endSec) < 1e-6 }, "contiguous scenes")
        assertEquals(track.totalSec + 6.0, plan.totalSec, 1e-6)
        assertTrue(sc.any { it.format == VisualFormat.TITLE_CARD })
        assertTrue(sc.map { it.format }.toSet().size >= 4, "formats: ${sc.map { it.format }}")
        sc.mapNotNull { it.spec as? SceneSpec.BigNumber }.forEach { n -> assertTrue(n.sourceLabel.isNotBlank(), "numbers always carry a source") }
        val edl = EditDecisions.build(script(), track, plan, ProductionSettings())
        assertTrue(edl.music.zipWithNext().all { (a, b) -> b.startSec >= a.startSec })
        assertTrue(edl.sfx.zipWithNext().all { (a, b) -> b.timeSec - a.timeSec >= 4.0 }, "sound effects are sparse")
        val subs = Subtitles.build(track)
        assertTrue(subs.zipWithNext().all { (a, b) -> b.startSec >= a.endSec })
        assertTrue(subs.all { c -> c.lines.size <= 2 && c.lines.all { it.length <= 46 } })
        assertTrue(Subtitles.toSrt(subs).startsWith("1\n00:00:00,"))
    }

    @Test fun displayNumbersParse() {
        assertEquals(ScenePlanner.DisplayNumber(100.8, "$", "B", 1), ScenePlanner.parseDisplayNumber("\$100.8 billion", Language.EN), "display units: \$100.8 + B")
        assertEquals("%", ScenePlanner.parseDisplayNumber("62%", Language.EN)!!.suffix)
    }
}
