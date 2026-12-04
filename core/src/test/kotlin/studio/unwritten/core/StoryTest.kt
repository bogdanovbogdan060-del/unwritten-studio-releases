package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.model.*
import studio.unwritten.core.story.*
import kotlin.test.*

class StoryTest {
    private val angle = StoryAngle("The Smartest Guys", "How did America's seventh-largest company vanish in weeks?", "Executives vs reality", "\$100.8 billion", "s", "r", listOf("C1", "C5"))

    @Test fun fiveHooksScoredAndPenalised() = runTest {
        var n = 0
        val llm = ScriptedLlm(mapOf(
            "hook:" to { _ -> n++; when (n) {
                1 -> "HOOK: Welcome back to the channel! Today we look at a company that reported revenues of \$100.8 billion in 2000 and then collapsed within a year, leaving thousands of employees with nothing."
                2 -> "HOOK: In 2000 one Houston company reported \$100.8 billion in revenue. Fourteen months later it filed for bankruptcy. The question is not whether the numbers were wrong. It is who knew, and when, and why nobody stopped it."
                3 -> "HOOK: The company claimed revenue of \$500 billion and everyone believed it for years until the day the auditors arrived and the entire house of cards finally came crashing down."
                else -> "HOOK: A company that Fortune praised for innovation filed for bankruptcy in December 2001. Its auditors were shredding documents. Its executives would face a Houston jury. How does a giant disappear this fast, and what did it leave behind?"
            } },
            "hook_judge" to { _ -> (1..5).joinToString("\n") { "HOOK: $it\nCURIOSITY: 8\nCLARITY: 8\nORIGINALITY: 7\nEMOTION: 7\nRELEVANCE: 8\nCONNECTION: 8" } },
        ))
        val hooks = StoryEngine(llm).generateHooks(Fixtures.dossier(), angle, Language.EN, 5)
        assertEquals(5, hooks.size)
        assertEquals(5, hooks.map { it.technique }.distinct().size, "each hook uses a different technique")
        assertTrue(hooks[0].penalties.any { it.contains("greeting") })
        assertTrue(hooks[2].penalties.any { it.contains("unsupported") }, "invented \$500 billion must be penalised")
        assertTrue(hooks.maxBy { it.total }.penalties.isEmpty())
    }

    @Test fun segmentsExtractCitationsAndStripThemFromSpeech() {
        val segs = StoryEngine(ScriptedLlm(emptyMap())).toSegments("## Chapter 1\n\nEnron reported \$100.8 billion in revenue [C1]. It was based in Houston (C2).\n\nNarration:\n\nShort.\n\nThe jury convicted them [C3, C99].", 1, setOf("C1", "C2", "C3"), MusicMood.NEUTRAL)
        assertEquals(2, segs.size)
        assertEquals("Enron reported \$100.8 billion in revenue. It was based in Houston.", segs[0].narration)
        assertEquals(listOf("C1", "C2"), segs[0].claimIds, "bracket and parenthesis citations")
        assertEquals(listOf("C3"), segs[1].claimIds, "unknown IDs are dropped")
    }

    @Test fun lintRemovesSentencesWithUnsupportedFigures() {
        val d = Fixtures.dossier()
        val seg = ScriptSegment("ch1_p1", "Revenue hit \$100.8 billion in 2000. Insiders made \$1.1 billion selling stock. The end came quickly.", listOf("C1"))
        val s = Script("T", Language.EN, angle, emptyList(), Hook(HookTechnique.MYSTERY, "x"), listOf(Chapter(1, "A", "p", 30, listOf(seg))), 600)
        val issues = ScriptLint.chapterIssues(s.chapters[0], d, Language.EN)
        assertFalse(issues.first { it.name.startsWith("Numbers grounded") }.passed)
        val (safe, removed) = ScriptLint.removeUnsupportedSentences(s, d)
        assertEquals(1, removed.size)
        assertEquals("Revenue hit \$100.8 billion in 2000. The end came quickly.", safe.chapters[0].segments[0].narration)
    }

    @Test fun roundedFiguresAreAccepted() {
        assertTrue(ScriptLint.unsupportedNumbers("roughly \$100 billion", listOf(100.8e9), Language.EN).isEmpty())
        assertTrue(ScriptLint.unsupportedNumbers("\$63 billion in assets", listOf(63.4e9), Language.EN).isEmpty())
        assertEquals(1, ScriptLint.unsupportedNumbers("\$80 billion", listOf(63.4e9), Language.EN).size)
    }

    @Test fun pacingUsesLanguageRateAndEvidence() {
        assertEquals(2565, Pacing.targetWords(18.0, Language.EN, 0.95))
        assertTrue(Pacing.targetWords(18.0, Language.DE, 0.95) < Pacing.targetWords(18.0, Language.EN, 0.95))
        val (w, note) = Pacing.evidenceAdjustedWords(2565, 10)
        assertEquals(1100, w); assertNotNull(note)
        assertNull(Pacing.evidenceAdjustedWords(2565, 40).second)
        assertTrue(Pacing.chapterCount(2565) in 8..10)
    }
}
