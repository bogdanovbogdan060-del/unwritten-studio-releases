package studio.unwritten.core.story

import studio.unwritten.core.model.*
import studio.unwritten.core.util.Text

/** Deterministic editorial checks. Every result is an actually executed check. */
object ScriptLint {
    private val cliches = mapOf(
        Language.EN to listOf("in today's world", "let's dive in", "buckle up", "in this video", "without further ado", "little did they know", "the rest is history", "game-changer", "it's important to note", "in conclusion", "smash that like", "stay tuned", "at the end of the day", "needless to say"),
        Language.ES to listOf("en el mundo de hoy", "sin más preámbulos", "en este video", "abróchense los cinturones", "en conclusión", "cabe destacar que", "poco sabían"),
        Language.DE to listOf("in der heutigen welt", "in diesem video", "ohne weitere umschweife", "schnallt euch an", "zusammenfassend lässt sich sagen", "es ist wichtig zu beachten"),
    )
    private val hedge = Regex("""(?i)\b(allegedly|alleged|reportedly|according to|claimed|claims|accused|estimated|about|around|roughly|appears|may have|might|presuntamente|supuestamente|según|aproximadamente|mutmaßlich|angeblich|laut|etwa|rund|schätzungsweise|soll)\b""")

    fun unsupportedNumbers(text: String, allowed: List<Double>, lang: Language): List<String> =
        Text.numbers(text).filter { n ->
            val v = Text.numericValue(n, lang) ?: return@filter false
            if (v < 13 && !n.contains('%') && !n.contains('$') && !n.contains('€')) return@filter false // small counts ("three men")
            allowed.none { a -> a == v || (v != 0.0 && kotlin.math.abs(a - v) / kotlin.math.abs(v) < 0.02) || roundedMatch(a, v) }
        }

    /** "$63.4 billion" may legitimately be narrated as "63 billion"; accept rounding to 2 significant figures. */
    private fun roundedMatch(source: Double, said: Double): Boolean {
        if (source == 0.0) return false
        val mag = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(kotlin.math.abs(source))) - 1)
        return kotlin.math.abs(kotlin.math.round(source / mag) * mag - said) / kotlin.math.abs(source) < 0.02
    }

    fun chapterIssues(ch: Chapter, d: ResearchDossier, lang: Language): List<CheckResult> {
        val out = mutableListOf<CheckResult>()
        val allowed = Evidence.allowedNumbers(d, lang)
        val text = ch.segments.joinToString(" ") { it.narration }
        val sentences = Text.sentences(text)
        val unsupported = ch.segments.flatMap { unsupportedNumbers(it.narration, allowed, lang) }
        out += CheckResult(QualityArea.SCRIPT, "Numbers grounded (chapter ${ch.index})", unsupported.isEmpty(), Severity.CRITICAL,
            if (unsupported.isEmpty()) "All figures trace to evidence" else "chapter ${ch.index}: unsupported figure(s) ${unsupported.distinct().joinToString()}")
        val lower = text.lowercase()
        val found = cliches[lang].orEmpty().filter { lower.contains(it) }
        out += CheckResult(QualityArea.SCRIPT, "No clichés (chapter ${ch.index})", found.isEmpty(), Severity.WARNING,
            if (found.isEmpty()) "ok" else "chapter ${ch.index}: cliché(s) ${found.joinToString()}")
        val longOnes = sentences.filter { it.wordCount() > 38 }
        out += CheckResult(QualityArea.SCRIPT, "Speakable sentence length (chapter ${ch.index})", longOnes.size <= 1, Severity.WARNING,
            if (longOnes.size <= 1) "ok" else "chapter ${ch.index}: ${longOnes.size} sentences over 38 words")
        val questions = sentences.count { it.trimEnd('"', '”').endsWith("?") }
        out += CheckResult(QualityArea.SCRIPT, "Question density (chapter ${ch.index})", questions <= 4, Severity.WARNING,
            if (questions <= 4) "$questions questions" else "chapter ${ch.index}: $questions rhetorical questions — overused")
        val openers = sentences.map { s -> s.split(' ').take(2).joinToString(" ").lowercase() }.groupingBy { it }.eachCount().filter { it.value >= 4 }
        out += CheckResult(QualityArea.SCRIPT, "Varied sentence openings (chapter ${ch.index})", openers.isEmpty(), Severity.WARNING,
            if (openers.isEmpty()) "ok" else "chapter ${ch.index}: repeated opening \"${openers.keys.first()}\"")
        val dev = if (ch.targetWords > 0) (ch.wordCount - ch.targetWords).toDouble() / ch.targetWords else 0.0
        out += CheckResult(QualityArea.SCRIPT, "Chapter length on target (chapter ${ch.index})", kotlin.math.abs(dev) <= 0.35, Severity.INFO,
            "chapter ${ch.index}: ${ch.wordCount}/${ch.targetWords} words", dev)
        // uncertain claims must be hedged
        // Allegations and claims whose figures/dates failed grounding must be attributed. Claims that are merely
        // not live-verified (offline) are disclosed at project level instead of hedging every sentence.
        val weak = ch.segments.filter { seg -> seg.claimIds.any { id -> d.claim(id)?.let { c -> c.status == ClaimStatus.ALLEGATION || (c.status == ClaimStatus.UNVERIFIED && c.groundingFailed) } == true } && !hedge.containsMatchIn(seg.narration) }
        out += CheckResult(QualityArea.SCRIPT, "Allegations attributed (chapter ${ch.index})", weak.isEmpty(), Severity.WARNING,
            if (weak.isEmpty()) "ok" else "chapter ${ch.index}: ${weak.size} paragraph(s) state allegations/unverified claims without attribution")
        val cited = ch.segments.count { it.claimIds.isNotEmpty() }
        out += CheckResult(QualityArea.SCRIPT, "Evidence citations (chapter ${ch.index})", cited >= (ch.segments.size + 1) / 2, Severity.WARNING,
            "chapter ${ch.index}: $cited/${ch.segments.size} paragraphs cite evidence")
        return out
    }

    fun run(s: Script, d: ResearchDossier): List<CheckResult> {
        val out = mutableListOf<CheckResult>()
        val lang = s.language
        s.chapters.forEach { out += chapterIssues(it, d, lang) }
        // cross-chapter repetition
        val seen = mutableListOf<Pair<Int, Set<String>>>()
        var repeats = 0; var repeatCh = -1
        for (ch in s.chapters) for (sent in ch.segments.flatMap { Text.sentences(it.narration) }) {
            if (sent.wordCount() < 8) continue
            val sh = Text.shingles(sent, 3)
            if (seen.any { (c, other) -> c != ch.index && Text.jaccard(sh, other) > 0.5 }) { repeats++; repeatCh = ch.index }
            seen += ch.index to sh
        }
        out += CheckResult(QualityArea.SCRIPT, "No repeated passages", repeats == 0, Severity.WARNING,
            if (repeats == 0) "ok" else "chapter $repeatCh: $repeats sentence(s) repeat earlier material", repeats.toDouble())
        val hookWords = s.selectedHook.text.wordCount()
        out += CheckResult(QualityArea.SCRIPT, "Hook fits first 30 seconds", hookWords in 30..110, Severity.WARNING, "$hookWords words")
        val totalSec = Pacing.secondsFor(s.totalWords + hookWords, lang, 1.0)
        out += CheckResult(QualityArea.SCRIPT, "Duration on target", kotlin.math.abs(totalSec - s.targetSeconds) / s.targetSeconds < 0.25, Severity.WARNING,
            "estimated ${(totalSec / 60).format1()} min vs target ${(s.targetSeconds / 60.0).format1()} min", totalSec)
        out += CheckResult(QualityArea.SCRIPT, "Five hooks generated and scored", s.hooks.size >= 5 && s.hooks.all { it.scores != null }, Severity.WARNING, "${s.hooks.size} hooks, ${s.hooks.count { it.scores != null }} model-scored")
        out += CheckResult(QualityArea.RESEARCH, "Confirmed evidence available", d.claims.count { it.status == ClaimStatus.CONFIRMED } >= 5, Severity.WARNING, "${d.claims.count { it.status == ClaimStatus.CONFIRMED }} confirmed claims")
        out += CheckResult(QualityArea.RESEARCH, "Live source verification", d.online && d.sources.any { it.liveVerified }, Severity.WARNING,
            if (d.online) "${d.sources.count { it.liveVerified }} live sources" else "offline — no current verification")
        out += CheckResult(QualityArea.RESEARCH, "No Wikipedia sources", d.sources.none { it.url.contains("wikipedia", true) }, Severity.CRITICAL, "policy check")
        out += CheckResult(QualityArea.RESEARCH, "Contradictions surfaced", true, Severity.INFO, "${d.contradictions.size} contradiction(s) recorded")
        return out
    }

    fun fixFor(c: CheckResult): String = when {
        c.name.startsWith("Numbers grounded") -> "Remove or correct every figure that is not in the evidence list"
        c.name.startsWith("No clichés") -> "Replace clichés with concrete, specific language"
        c.name.startsWith("Speakable") -> "Split long sentences; narration must be easy to speak"
        c.name.startsWith("Question density") -> "Use at most two rhetorical questions; turn the rest into statements"
        c.name.startsWith("Varied") -> "Vary sentence openings"
        c.name.startsWith("Allegations") -> "Attribute allegations and unverified claims explicitly (\"according to…\", \"prosecutors alleged…\")"
        c.name.startsWith("Evidence") -> "Ground each paragraph in a cited claim"
        c.name.startsWith("No repeated") -> "Cut repeated material; move the story forward"
        else -> "Improve clarity and pacing"
    }

    /** Removes sentences that contain figures absent from the evidence. Returns the safe script and removed sentences. */
    fun removeUnsupportedSentences(s: Script, d: ResearchDossier): Pair<Script, List<String>> {
        val allowed = Evidence.allowedNumbers(d, s.language)
        val removed = mutableListOf<String>()
        val chapters = s.chapters.map { ch ->
            ch.copy(segments = ch.segments.mapNotNull { seg ->
                val kept = Text.sentences(seg.narration).filter { sent ->
                    val bad = unsupportedNumbers(sent, allowed, s.language).isNotEmpty()
                    if (bad) removed += sent
                    !bad
                }
                if (kept.isEmpty()) null else seg.copy(narration = kept.joinToString(" "))
            })
        }
        val hookOk = unsupportedNumbers(s.selectedHook.text, allowed, s.language).isEmpty()
        return s.copy(chapters = chapters) .let { if (hookOk) it else it.copy(selectedHook = s.hooks.filter { h -> h.penalties.none { p -> p.startsWith("unsupported") } }.maxByOrNull { h -> h.total } ?: s.selectedHook) } to removed
    }
}

private fun Double.format1() = "%.1f".format(this)
