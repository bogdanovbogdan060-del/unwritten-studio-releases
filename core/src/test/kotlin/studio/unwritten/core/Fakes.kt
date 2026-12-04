package studio.unwritten.core

import studio.unwritten.core.audio.PcmClip
import studio.unwritten.core.llm.*
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.narration.TtsInfo
import studio.unwritten.core.narration.VoiceInfo
import kotlin.math.PI
import kotlin.math.sin

/** Test double: answers by task prefix. Never used in production builds. */
class ScriptedLlm(private val rules: Map<String, (LlmRequest) -> String>) : LlmEngine {
    val calls = mutableListOf<String>()
    override val info = LlmInfo("scripted", "test", 8192, isTestDouble = true)
    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult {
        calls += request.task
        val rule = rules.entries.firstOrNull { request.task.startsWith(it.key) } ?: error("No scripted answer for ${request.task}")
        val text = rule.value(request)
        return LlmResult(text, 10, text.length / 4, 5, false)
    }
}

class ToneTts(private val sr: Int = 24000) : TtsEngine {
    var calls = 0
    override val info = TtsInfo("tone", "test", sr, true, isTestDouble = true)
    override fun voices() = listOf(VoiceInfo("tone", "Tone", Language.EN, "tone"))
    override suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): PcmClip {
        calls++
        val dur = text.wordCount() / (150.0 * speed / 60.0)
        val n = (dur * sr).toInt()
        val pad = sr / 10
        return PcmClip(FloatArray(n + 2 * pad) { i -> if (i < pad || i >= n + pad) 0f else (0.3 * sin(2 * PI * 220 * i / sr)).toFloat() }, sr)
    }
}

object Fixtures {
    fun dossier(): ResearchDossier {
        val s1 = Source("S1", "https://www.sec.gov/Archives/edgar/data/1024401/x.htm", "Enron Corp. Form 10-K 2000", "U.S. SEC (EDGAR)", SourceKind.SEC_FILING, "2001-04-02", 0,
            "Enron reported total revenues of \$100.8 billion in 2000. The company was headquartered in Houston, Texas.", "h1", 0.98, 0.9, true)
        val s2 = Source("S2", "https://www.justice.gov/x", "Press release", "U.S. Department of Justice", SourceKind.GOVERNMENT, "2006-05-25", 0,
            "A Houston jury convicted former chief executives in 2006. Prosecutors alleged the company hid debt.", "h2", 0.93, 0.8, true)
        val claims = listOf(
            Claim("C1", "Enron reported total revenues of \$100.8 billion in 2000.", ClaimStatus.CONFIRMED, listOf("S1"), listOf("\$100.8 billion"), listOf("2000"), 0.9),
            Claim("C2", "The company was headquartered in Houston, Texas.", ClaimStatus.CONFIRMED, listOf("S1"), emptyList(), emptyList(), 0.9),
            Claim("C3", "A Houston jury convicted former chief executives in 2006.", ClaimStatus.CONFIRMED, listOf("S2"), emptyList(), listOf("2006"), 0.85),
            Claim("C4", "Prosecutors alleged the company hid debt.", ClaimStatus.ALLEGATION, listOf("S2"), emptyList(), emptyList(), 0.6),
            Claim("C5", "Enron filed for bankruptcy in December 2001.", ClaimStatus.CONFIRMED, listOf("S2"), emptyList(), listOf("2001"), 0.8),
        )
        return ResearchDossier("Enron", Language.EN, listOf(s1, s2), claims, emptyList(),
            listOf(TimelineEvent("2000", "Record revenue", "C1"), TimelineEvent("2001", "Bankruptcy", "C5"), TimelineEvent("2006", "Convictions", "C3")),
            listOf(DataSeries("rev", "Enron — Revenue", "USD", listOf(DataPoint("1998", 31.3e9), DataPoint("1999", 40.1e9), DataPoint("2000", 100.8e9)), "S1")),
            listOf("Enron", "Arthur Andersen", "SEC"), true, 0)
    }
}
