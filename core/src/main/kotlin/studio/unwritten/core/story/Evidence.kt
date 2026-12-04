package studio.unwritten.core.story

import studio.unwritten.core.model.*
import studio.unwritten.core.util.Text

/** Formats dossier claims for prompts within a word budget, best evidence first. */
object Evidence {
    fun usable(d: ResearchDossier) = d.claims.filter { it.status != ClaimStatus.UNVERIFIED || it.sourceIds.any { s -> d.source(s)?.kind == SourceKind.USER_PROVIDED } }

    fun format(d: ResearchDossier, preferIds: Collection<String> = emptyList(), maxWords: Int = 900): String {
        val usable = usable(d)
        val ordered = usable.sortedWith(compareByDescending<Claim> { it.id in preferIds }.thenByDescending { it.confidence })
        val sb = StringBuilder()
        var words = 0
        for (c in ordered) {
            val label = when (c.status) {
                ClaimStatus.CONFIRMED -> "FACT"; ClaimStatus.ESTIMATE -> "ESTIMATE"; ClaimStatus.ALLEGATION -> "ALLEGATION (attribute it)"
                ClaimStatus.INTERPRETATION -> "INTERPRETATION (attribute it)"; ClaimStatus.UNVERIFIED -> "UNVERIFIED (hedge it)"
            }
            val src = c.sourceIds.firstOrNull()?.let { d.source(it) }
            val line = "${c.id} [$label] ${c.text}${src?.let { " — ${it.publisher}${it.publishedDate?.let { dt -> ", $dt" } ?: ""}" } ?: ""}"
            val w = line.wordCount()
            if (words + w > maxWords) break
            sb.appendLine(line); words += w
        }
        for (x in d.contradictions.take(3)) sb.appendLine("CONFLICT between ${x.claimA} and ${x.claimB}: ${x.description}")
        return sb.toString().trim()
    }

    /** All numeric values the script is allowed to state, from usable claims and data series. */
    fun allowedNumbers(d: ResearchDossier, lang: Language): List<Double> =
        usable(d).flatMap { it.numbers }.mapNotNull { Text.numericValue(it, lang) } +
            d.series.flatMap { s -> s.points.map { it.value } }
}
