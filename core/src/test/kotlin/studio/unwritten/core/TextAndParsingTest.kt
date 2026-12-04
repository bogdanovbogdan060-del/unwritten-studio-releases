package studio.unwritten.core

import studio.unwritten.core.llm.Tagged
import studio.unwritten.core.model.Language
import studio.unwritten.core.research.SourcePolicy
import studio.unwritten.core.model.SourceKind
import studio.unwritten.core.util.Text
import kotlin.test.*

class TextAndParsingTest {
    @Test fun sentencesRespectAbbreviationsAndDecimals() {
        val s = Text.sentences("Enron earned \$100.8 billion in 2000. Mr. Lay resigned in Jan. 2002! Was it fraud? Yes.")
        assertEquals(listOf("Enron earned \$100.8 billion in 2000.", "Mr. Lay resigned in Jan. 2002!", "Was it fraud?", "Yes."), s)
    }

    @Test fun numericValuesNormaliseAcrossFormats() {
        assertEquals(1.2e9, Text.numericValue("\$1.2 billion")!!, 1.0)
        assertEquals(1.2e9, Text.numericValue("1,200 million")!!, 1.0)
        assertEquals(63.4e9, Text.numericValue("63,4 Milliarden", Language.DE)!!, 1.0)
        assertEquals(12.5e9, Text.numericValue("12,5 mil millones", Language.ES)!!, 1.0)
        assertEquals(20000.0, Text.numericValue("20,000")!!, 0.01)
    }

    @Test fun numbersSkipBareYears() {
        val n = Text.numbers("In 2001 the stock fell 99% to \$0.26 from \$90.75, wiping out \$74 billion.")
        assertTrue("2001" !in n)
        assertTrue(n.any { it.startsWith("99") }); assertTrue(n.any { it.contains("74 billion") })
    }

    @Test fun simHashDetectsNearDuplicates() {
        val a = "The company reported record revenue of one hundred billion dollars in the year two thousand according to its annual filing"
        val b = "The company reported record revenue of one hundred billion dollars in the year two thousand according to its annual report"
        val c = "Prosecutors in Houston brought charges against former executives after a long investigation into accounting"
        assertTrue(Text.hamming(Text.simHash(a), Text.simHash(b)) < Text.hamming(Text.simHash(a), Text.simHash(c)))
    }

    @Test fun taggedBlocksTolerateMarkdownAndNumbering() {
        val out = """
            Here are the hooks:
            **HOOK 1:** First hook text that
            continues on a second line.
            CURIOSITY: 8
            ### Hook 2
            TEXT: second
            CURIOSITY: 7/10
        """.trimIndent()
        val b = Tagged.blocks(out, "HOOK")
        assertEquals(2, b.size)
        assertEquals("First hook text that continues on a second line.", b[0]["_header"])
        assertEquals(7.0, Tagged.score(b[1]["CURIOSITY"]))
        assertEquals(listOf("C1", "C12"), Tagged.ids("uses C1, C12 and C1"))
    }

    @Test fun sourcePolicyRejectsWikipediaAndRanksPrimary() {
        assertTrue(SourcePolicy.isBlocked("https://en.wikipedia.org/wiki/Enron"))
        assertTrue(SourcePolicy.isBlocked("https://www.wikiwand.com/en/Enron"))
        assertFalse(SourcePolicy.isBlocked("https://www.reuters.com/x"))
        assertEquals(SourceKind.SEC_FILING, SourcePolicy.classify("https://www.sec.gov/Archives/edgar/data/1/2/3.htm").first)
        assertEquals(SourceKind.COURT, SourcePolicy.classify("https://www.courtlistener.com/opinion/1/x/").first)
        assertEquals(SourceKind.GOVERNMENT, SourcePolicy.classify("https://www.justice.gov/archive/x").first)
        assertEquals("https://example.com/a?b=1", SourcePolicy.canonicalUrl("https://www.example.com/a/?utm_source=x&b=1"))
    }
}
