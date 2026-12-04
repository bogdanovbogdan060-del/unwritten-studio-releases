package studio.unwritten.core.metadata

import kotlinx.serialization.Serializable
import studio.unwritten.core.edit.EditDecisionList
import studio.unwritten.core.edit.chapterStamp
import studio.unwritten.core.llm.*
import studio.unwritten.core.model.*
import studio.unwritten.core.story.Evidence
import studio.unwritten.core.story.ScriptLint

@Serializable
data class PackagingDraft(val titles: List<String>, val thumbnailText: String, val description: String, val keywords: List<String>)

@Serializable
data class VideoMetadata(
    val titles: List<String>, val description: String, val chapters: String, val keywords: List<String>,
    val sources: List<String>, val thumbnailPath: String?, val srtPath: String, val vttPath: String, val approvedByUser: Boolean = false,
) {
    fun fullDescription() = buildString {
        appendLine(description); appendLine()
        appendLine(chapters); appendLine()
        appendLine("Sources:"); sources.forEach { appendLine(it) }
    }
}

class PackagingEngine(private val llm: LlmEngine, private val channelBrief: String = "", private val channelName: String = "") {
    suspend fun draft(script: Script, d: ResearchDossier): PackagingDraft {
        val summary = script.chapters.joinToString(" ") { it.purpose }.take(900)
        val req = LlmRequest("packaging", listOf(LlmMessage(LlmMessage.Role.SYSTEM, Prompts.systemWriter(script.language, channelBrief, channelName)), LlmMessage(LlmMessage.Role.USER, Prompts.packaging(script.angle, summary, script.language))), maxTokens = 600, temperature = 0.7f)
        val allowed = Evidence.allowedNumbers(d, script.language)
        return llm.generateParsed(req) { t ->
            val m = Tagged.single(t)
            val titles = (1..5).mapNotNull { m["TITLE$it"]?.trim()?.trim('"') }
                .filter { it.length in 10..100 && ScriptLint.unsupportedNumbers(it, allowed, script.language).isEmpty() }
                .map { if (it.length > 70) it.take(69).trimEnd() + "…" else it }
            if (titles.isEmpty()) null else PackagingDraft(titles, m["THUMBNAIL_TEXT"].orEmpty().trim('"').split(' ').take(4).joinToString(" "),
                m["DESCRIPTION"].orEmpty(), m["KEYWORDS"].orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }.take(15))
        }
    }

    fun finalize(draft: PackagingDraft, script: Script, d: ResearchDossier, edl: EditDecisionList, thumb: String?, srt: String, vtt: String): VideoMetadata {
        val citedSources = script.allSegments().flatMap { it.claimIds }.mapNotNull { d.claim(it) }.flatMap { it.sourceIds }.distinct().mapNotNull { d.source(it) }
        val sources = citedSources.filterNot { it.url.startsWith("local://") }.map { "• ${it.title} — ${it.publisher}${it.publishedDate?.let { dt -> " ($dt)" } ?: ""}: ${it.url}" } +
            (if (citedSources.any { it.url.startsWith("local://") }) listOf("• Research notes provided by the production team") else emptyList())
        val chapters = edl.chapterMarks.joinToString("\n") { (t, label) -> "${chapterStamp(t)} $label" }
        val disclosure = when (script.language) {
            Language.EN -> "Narration is a synthetic voice generated on-device. Visuals are motion graphics and illustrations created on-device; no archival footage is used."
            Language.ES -> "La narración es una voz sintética generada en el dispositivo. Los gráficos se crearon en el dispositivo; no se usa material de archivo."
            Language.DE -> "Die Erzählstimme ist synthetisch und auf dem Gerät erzeugt. Die Grafiken wurden auf dem Gerät erstellt; es wird kein Archivmaterial verwendet."
        }
        val uncertainty = if (!d.online) "\nNote: research for this film could not be verified against live sources at production time." else ""
        return VideoMetadata(draft.titles, draft.description + "\n\n" + disclosure + uncertainty, chapters, draft.keywords, sources, thumb, srt, vtt)
    }
}
