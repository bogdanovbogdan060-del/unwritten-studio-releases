package studio.unwritten.core.pipeline

import studio.unwritten.core.model.*

/** Human-readable research dossier (shown in Research Studio and exported with the project). */
object DossierReport {
    fun markdown(d: ResearchDossier) = buildString {
        appendLine("# Research dossier — ${d.topic}")
        appendLine()
        appendLine(if (d.online) "Live research performed ${java.time.Instant.ofEpochMilli(d.generatedAt)}." else "**OFFLINE: facts were not verified against current sources.**")
        d.warnings.forEach { appendLine("- ⚠ $it") }
        appendLine(); appendLine("## Sources (${d.sources.size})")
        d.sources.sortedBy { it.kind.tier }.forEach { s -> appendLine("- **${s.id}** [${s.kind.label}] ${s.title} — ${s.publisher}${s.publishedDate?.let { ", $it" } ?: ""} — ${s.url} (reliability ${"%.2f".format(s.reliability)}${if (s.liveVerified) ", retrieved live" else ""})") }
        for (status in ClaimStatus.entries) {
            val cs = d.claims.filter { it.status == status }
            if (cs.isEmpty()) continue
            appendLine(); appendLine("## ${status.name.lowercase().replaceFirstChar(Char::uppercase)} (${cs.size})")
            cs.forEach { c -> appendLine("- **${c.id}** ${c.text} — sources: ${c.sourceIds.joinToString()} · confidence ${"%.2f".format(c.confidence)}${if (c.notes.isNotBlank()) " · _${c.notes}_" else ""}") }
        }
        if (d.contradictions.isNotEmpty()) { appendLine(); appendLine("## Contradictions"); d.contradictions.forEach { appendLine("- ${it.claimA} vs ${it.claimB}: ${it.description}") } }
        if (d.series.isNotEmpty()) { appendLine(); appendLine("## Data series"); d.series.forEach { s -> appendLine("- ${s.title} (${s.sourceId}): " + s.points.joinToString { "${it.label}=${"%.3g".format(it.value)}" }) } }
    }
}

object ScriptReport {
    fun markdown(s: Script, d: ResearchDossier) = buildString {
        appendLine("# ${s.title}"); appendLine()
        appendLine("**Central question:** ${s.angle.centralQuestion}"); appendLine()
        appendLine("## Hooks (5 generated, best selected)")
        s.hooks.sortedByDescending { it.total }.forEach { h -> appendLine("- ${if (h == s.selectedHook) "✅" else "•"} [${h.technique.name.lowercase()} · %.1f] ${h.text}${if (h.penalties.isNotEmpty()) " _(${h.penalties.joinToString()})_" else ""}".format(h.total)) }
        appendLine(); appendLine("## Script"); appendLine(); appendLine("_Opening:_ ${s.selectedHook.text}")
        s.chapters.forEach { ch ->
            appendLine(); appendLine("### ${ch.index}. ${ch.title}  (${ch.wordCount} words · ${ch.mood.name.lowercase()})")
            ch.segments.forEach { seg -> appendLine(); appendLine(seg.narration + if (seg.claimIds.isNotEmpty()) "  `[${seg.claimIds.joinToString()}]`" else "") }
        }
        appendLine(); appendLine("## Editorial log"); s.reviewLog.forEach { appendLine("- pass ${it.pass}${it.chapterIndex?.let { c -> ", ch $c" } ?: ""}: ${it.issue} → ${it.action}") }
        appendLine(); appendLine("## Evidence used")
        s.allSegments().flatMap { it.claimIds }.distinct().mapNotNull { d.claim(it) }.forEach { c -> appendLine("- ${c.id} (${c.status.name.lowercase()}): ${c.text} [${c.sourceIds.joinToString()}]") }
    }
}
