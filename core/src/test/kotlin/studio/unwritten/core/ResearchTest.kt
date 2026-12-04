package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.model.*
import studio.unwritten.core.research.*
import kotlin.test.*

class ResearchTest {
    private val texts = mapOf(
        "S1" to "Enron reported revenues of \$100.8 billion in 2000. Its stock traded at \$90.75 in August 2000.",
        "S2" to "According to Fortune, Enron's revenue in 2000 was \$100.8 billion, the seventh largest in America.",
        "S3" to "The company said revenue reached \$101 billion in 2000 in its own announcement.",
    )
    private val sources = listOf(
        Source("S1", "https://www.sec.gov/Archives/edgar/data/1/a.htm", "10-K", "SEC", SourceKind.SEC_FILING, reliability = 0.98, liveVerified = true),
        Source("S2", "https://fortune.com/x", "Article", "Fortune", SourceKind.JOURNALISM, reliability = 0.82, liveVerified = true),
        Source("S3", "https://example-blog.net/x", "Blog", "Blog", SourceKind.OTHER, reliability = 0.4, liveVerified = true),
    )

    @Test fun groundsNumbersMergesCorroborationAndFlagsInvented() {
        val raw = listOf(
            Claim("C1", "Enron reported revenues of \$100.8 billion in 2000.", ClaimStatus.CONFIRMED, listOf("S1"), listOf("\$100.8 billion"), listOf("2000")),
            Claim("C2", "Enron revenue in 2000 was \$100.8 billion.", ClaimStatus.CONFIRMED, listOf("S2"), listOf("\$100.8 billion"), listOf("2000")),
            Claim("C3", "Enron had 45,000 employees in 2000.", ClaimStatus.CONFIRMED, listOf("S1"), listOf("45,000"), listOf("2000")),
            Claim("C4", "Executives allegedly hid losses.", ClaimStatus.CONFIRMED, listOf("S2")),
        )
        val v = ClaimVerifier(Language.EN).verify(raw, sources, texts)
        val revenue = v.first { it.text.contains("100.8") }
        assertEquals(setOf("S1", "S2"), revenue.sourceIds.toSet(), "independent sources merged")
        assertEquals(ClaimStatus.CONFIRMED, revenue.status)
        val invented = v.first { it.text.contains("45,000") }
        assertEquals(ClaimStatus.UNVERIFIED, invented.status, "number absent from source must not be confirmed")
        assertEquals(ClaimStatus.ALLEGATION, v.first { it.text.contains("allegedly") }.status)
    }

    @Test fun detectsContradictionsBetweenSources() {
        val claims = listOf(
            Claim("C1", "Enron revenue in 2000 reached \$100.8 billion", ClaimStatus.CONFIRMED, listOf("S1"), listOf("\$100.8 billion"), listOf("2000")),
            Claim("C2", "Enron revenue in 2000 reached \$120 billion", ClaimStatus.CONFIRMED, listOf("S3"), listOf("\$120 billion"), listOf("2000")),
        )
        assertEquals(1, ClaimVerifier(Language.EN).contradictions(claims).size)
    }

    @Test fun parsesSecSubmissionsAndXbrlFacts() {
        val sub = """{"filings":{"recent":{"accessionNumber":["0001-01-000001","0001-01-000002","0001-01-000003"],"filingDate":["2024-02-01","2024-05-01","2024-06-01"],
            "form":["10-K","4","8-K"],"primaryDocument":["a10k.htm","f4.xml","e8k.htm"],"primaryDocDescription":["10-K","4","8-K"]}}}"""
        val c = SecEdgarProvider().parseFilings(sub, "320193", "Apple Inc.")
        assertEquals(2, c.size)
        assertEquals("https://www.sec.gov/Archives/edgar/data/320193/000101000001/a10k.htm", c[0].url)
        val facts = """{"facts":{"us-gaap":{"Revenues":{"units":{"USD":[
            {"end":"2021-12-31","val":100,"form":"10-K","frame":"CY2021"},{"end":"2022-12-31","val":120,"form":"10-K","frame":"CY2022"},
            {"end":"2023-12-31","val":150,"form":"10-K","frame":"CY2023"},{"end":"2023-03-31","val":30,"form":"10-Q","frame":"CY2023Q1"}]}}}}}"""
        val s = SecEdgarProvider().parseFacts(facts, "Acme")
        assertEquals(listOf("2021", "2022", "2023"), s.single().points.map { it.label })
    }

    @Test fun gdeltFiltersToReputableJournalism() {
        val body = """{"articles":[{"url":"https://www.reuters.com/a","title":"A","seendate":"20240101T000000Z","domain":"reuters.com"},
            {"url":"https://en.wikipedia.org/wiki/X","title":"W"},{"url":"https://random-site.biz/b","title":"B"}]}"""
        val c = GdeltProvider().parse(body)
        assertEquals(listOf("https://www.reuters.com/a"), c.map { it.url })
        assertEquals("2024-01-01", c.single().date)
    }

    @Test fun offlineResearchUsesNotesAndWarns() = runTest {
        val llm = ScriptedLlm(mapOf("claims:" to { _ -> "CLAIM: Enron filed for bankruptcy protection on December 2, 2001.\nTYPE: FACT" }))
        val engine = ResearchEngine(llm, OfflineHttpClient, ResearchConfig())
        val d = engine.research("Enron", TopicAnalysis("Enron", listOf("Enron"), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), Language.EN,
            "Enron filed for bankruptcy protection on December 2, 2001, in New York.", allowNetwork = true)
        assertFalse(d.online)
        assertTrue(d.warnings.any { it.contains("offline", true) })
        assertEquals(SourceKind.USER_PROVIDED, d.sources.single().kind)
        assertTrue(d.claims.isNotEmpty())
    }

    @Test fun offlineWithoutMaterialFailsWithExplanation() = runTest {
        val engine = ResearchEngine(ScriptedLlm(emptyMap()), OfflineHttpClient, ResearchConfig())
        val e = assertFailsWith<ProductionException> {
            engine.research("X", TopicAnalysis("X", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), Language.EN, "", true)
        }
        assertEquals(ErrorCodes.RESEARCH_NO_SOURCES, e.error.code)
    }
}
