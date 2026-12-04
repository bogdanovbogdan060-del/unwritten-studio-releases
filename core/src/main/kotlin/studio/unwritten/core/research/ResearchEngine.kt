package studio.unwritten.core.research

import kotlinx.coroutines.CancellationException
import studio.unwritten.core.llm.*
import studio.unwritten.core.model.*
import studio.unwritten.core.util.StudioLog
import studio.unwritten.core.util.Text
import studio.unwritten.core.util.sha256Hex

data class TopicAnalysis(
    val subject: String, val companies: List<String>, val tickers: List<String>, val people: List<String>,
    val years: List<Int>, val queries: List<String>, val angleIdeas: List<String>,
) {
    fun toQuery(topic: String) = ResearchQuery(topic, (companies + people).distinct(), companies, tickers, queries, years)
}

class ResearchEngine(
    private val llm: LlmEngine,
    private val http: HttpClient,
    private val config: ResearchConfig,
    private val providers: List<SourceProvider> = defaultProviders(),
    private val log: StudioLog = StudioLog.Stdout,
) {
    companion object {
        fun defaultProviders() = listOf(SecEdgarProvider(), CourtListenerProvider(), FederalRegisterProvider(), GdeltProvider(), OpenAlexProvider())
    }

    suspend fun analyzeTopic(topic: String, researchInstructions: String = ""): TopicAnalysis {
        val req = LlmRequest("topic_analysis", listOf(LlmMessage(LlmMessage.Role.SYSTEM, Prompts.SYSTEM_RESEARCHER), LlmMessage(LlmMessage.Role.USER, Prompts.topicAnalysis(topic, researchInstructions))), maxTokens = 400, temperature = 0.3f)
        return llm.generateParsed(req) { text ->
            val m = Tagged.single(text)
            if (m["SUBJECT"].isNullOrBlank()) return@generateParsed null
            fun list(k: String, sep: Char = ',') = m[k].orEmpty().split(sep).map { it.trim().trim('"') }.filter { it.isNotBlank() && !it.equals("none", true) }
            TopicAnalysis(
                m["SUBJECT"]!!, list("COMPANIES"), list("TICKERS").map { it.uppercase() }, list("PEOPLE"),
                list("YEARS").mapNotNull { it.take(4).toIntOrNull() }, list("QUERIES", '|').ifEmpty { listOf(topic) }, list("ANGLES", '|'),
            )
        }
    }

    /**
     * Collects, ranks, reads and verifies sources. Works offline using [userNotes] (and any local material)
     * and records explicit warnings about the absence of live verification.
     */
    suspend fun research(topic: String, analysis: TopicAnalysis, language: Language, userNotes: String, allowNetwork: Boolean, progress: (String) -> Unit = {}): ResearchDossier {
        val warnings = mutableListOf<String>()
        val online = allowNetwork && http.isOnline()
        val candidates = mutableListOf<Candidate>()
        val seriesFound = mutableListOf<Pair<DataSeries, Candidate>>()
        if (online) {
            val q = analysis.toQuery(topic)
            for (p in providers) {
                progress("Searching ${p.name}")
                try {
                    val r = p.search(q, http, config, log)
                    candidates += r.candidates; seriesFound += r.series; warnings += r.notes
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    log.w("Research", "${p.name} failed", e); warnings += "${p.name} unavailable: ${e.message}"
                }
            }
        } else {
            warnings += if (!allowNetwork) "Network research disabled for this project — no current verification was performed." else
                "Device offline — research used only local material; facts were NOT verified against current sources."
        }

        // Normalise, filter, dedupe, rank
        val accepted = candidates.filterNot { SourcePolicy.isBlocked(it.url) }
            .distinctBy { SourcePolicy.canonicalUrl(it.url) }
            .sortedByDescending { rankScore(it) }
        val toRead = accepted.take(config.maxSourcesToRead)

        val sources = mutableListOf<Source>()
        val texts = mutableMapOf<String, String>()
        val seenHashes = mutableListOf<Long>()
        var n = 1
        for (c in toRead) {
            progress("Reading ${sources.size + 1}/${toRead.size}: ${c.publisher}")
            val text = c.preloadedText ?: fetchText(c.url) ?: c.snippet
            if (text.length < 120) continue
            val sh = Text.simHash(text)
            if (seenHashes.any { Text.hamming(it, sh) <= 3 }) continue // near-duplicate syndicated copy
            seenHashes += sh
            val (kind, rel) = SourcePolicy.classify(c.url, c.kindHint)
            val id = "S${n++}"
            sources += Source(id, c.url, c.title, c.publisher, kind, c.date, System.currentTimeMillis(), Text.truncateWords(text, 220), sha256Hex(text), rel, c.relevance, liveVerified = true)
            texts[id] = text
        }
        // User-provided material (always available, also offline)
        Text.paragraphs(userNotes).chunked(4).forEachIndexed { i, chunk ->
            val text = chunk.joinToString("\n\n")
            val id = "S${n++}"
            sources += Source(id, "local://user-notes/${i + 1}", "User research notes (part ${i + 1})", "Provided by user", SourceKind.USER_PROVIDED, null, System.currentTimeMillis(), Text.truncateWords(text, 220), sha256Hex(text), 0.6, 1.0, liveVerified = false)
            texts[id] = text
        }
        if (sources.isEmpty()) throw ProductionException(ProductionError(ErrorCodes.RESEARCH_NO_SOURCES, Stage.RESEARCH,
            if (online) "No acceptable sources were found for this topic. Try a more specific topic or add research notes." else "The device is offline and no local research notes were provided. Connect to the internet or paste source material in the project notes.", true))

        // User-provided data tables: "DATA: <title> | <unit> | <label>=<value>; <label>=<value>"
        for (src in sources.filter { it.kind == SourceKind.USER_PROVIDED }) {
            for (line in texts[src.id].orEmpty().lines().filter { it.trim().startsWith("DATA:", true) }) {
                val parts = line.substringAfter(':').split('|').map { it.trim() }
                if (parts.size < 3) continue
                val pts = parts[2].split(';').mapNotNull { kv -> val (k, v) = kv.split('=').map { it.trim() }.takeIf { it.size == 2 } ?: return@mapNotNull null; Text.numericValue(v, language)?.let { DataPoint(k, it) } }
                if (pts.size >= 3) seriesFound += DataSeries("user-${parts[0].hashCode()}", parts[0], parts[1], pts, src.id) to Candidate(src.url, src.title, src.publisher, SourceKind.USER_PROVIDED, null, "", 1.0)
            }
        }
        // Attach real data series to a source entry
        val series = seriesFound.distinctBy { it.first.id }.map { (s, cand) ->
            val existing = sources.firstOrNull { it.url == cand.url }
            val src = existing ?: Source("S${n++}", cand.url, cand.title, cand.publisher, SourceKind.SEC_FILING, null, System.currentTimeMillis(), cand.snippet, sha256Hex(cand.url), 0.98, 0.9, true).also { sources += it }
            s.copy(sourceId = src.id)
        }

        // Claim extraction
        val raw = mutableListOf<Claim>()
        var cn = 1
        for (src in sources.filter { texts.containsKey(it.id) }) {
            progress("Extracting claims from ${src.id}")
            val body = Text.truncateWords(texts.getValue(src.id), 900)
            val req = LlmRequest("claims:${src.id}", listOf(LlmMessage(LlmMessage.Role.SYSTEM, Prompts.SYSTEM_RESEARCHER), LlmMessage(LlmMessage.Role.USER, Prompts.claimExtraction(src.id, src.title, body, config.maxClaimsPerSource))), maxTokens = 700, temperature = 0.2f)
            val blocks = runCatching { llm.generateParsed(req, attempts = 2) { t -> Tagged.blocks(t, "CLAIM").takeIf { it.isNotEmpty() } } }.getOrElse { emptyList() }
            for (b in blocks) {
                val text = (b["_header"] ?: b["CLAIM"])?.trim().orEmpty()
                if (text.wordCount() < 4) continue
                val type = b["TYPE"].orEmpty().uppercase()
                val status = when {
                    type.startsWith("EST") -> ClaimStatus.ESTIMATE
                    type.startsWith("ALL") -> ClaimStatus.ALLEGATION
                    type.startsWith("INT") -> ClaimStatus.INTERPRETATION
                    else -> ClaimStatus.CONFIRMED
                }
                raw += Claim("C${cn++}", text, status, listOf(src.id), Text.numbers(text), Text.years(text))
            }
        }
        val verifier = ClaimVerifier(language)
        val verified = verifier.verify(raw, sources, texts)
        val contradictions = verifier.contradictions(verified)
        val timeline = TimelineBuilder.build(verified)
        if (!online) warnings += "All claims are marked as not live-verified."
        if (verified.none { it.status == ClaimStatus.CONFIRMED }) warnings += "No claim could be confirmed; the script will present the story with explicit uncertainty."
        if (contradictions.isNotEmpty()) warnings += "${contradictions.size} contradiction(s) found between sources — the script must present both or omit."

        return ResearchDossier(topic, language, sources, verified, contradictions, timeline, series,
            (analysis.companies + analysis.people).distinct(), online, System.currentTimeMillis(), warnings.distinct())
    }

    private fun rankScore(c: Candidate): Double {
        val (kind, rel) = SourcePolicy.classify(c.url, c.kindHint)
        val tierScore = (11 - kind.tier) / 10.0
        return tierScore * 0.45 + rel * 0.25 + c.relevance * 0.3
    }

    private suspend fun fetchText(url: String): String? = try {
        val headers = buildMap {
            put("Accept", "text/html,application/xhtml+xml,text/plain")
            if (SourcePolicy.host(url).endsWith("sec.gov") && config.secUserAgent.isNotBlank()) put("User-Agent", config.secUserAgent)
        }
        val r = http.get(url, headers, maxBytes = 3_000_000)
        if (r.status != 200) null else {
            val t = if (r.contentType.contains("html") || r.body.trimStart().startsWith("<")) Text.stripHtml(r.body) else r.body
            // keep the most information-dense part: paragraphs with digits or long sentences
            Text.paragraphs(t).filter { it.wordCount() >= 12 }.sortedByDescending { p -> p.count(Char::isDigit) * 2 + p.length / 80 }.take(25).joinToString("\n\n")
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { log.w("Research", "fetch failed $url", e); null }
}

/** Deterministic verification: numeric/date grounding, merge of duplicates, confidence and contradictions. */
class ClaimVerifier(private val language: Language) {
    private val hedges = Regex("""\b(allegedly|alleged|reportedly|accused|according to|claims?|lawsuit|complaint|presuntamente|supuestamente|denuncia|mutmaßlich|angeblich|vorgeworfen)\b""", RegexOption.IGNORE_CASE)
    private val estimates = Regex("""\b(about|around|approximately|roughly|estimated?|projected|nearly|almost|up to|more than|over|aproximadamente|alrededor|unos|cerca de|etwa|rund|circa|ungefähr|fast|mehr als)\b""", RegexOption.IGNORE_CASE)

    fun verify(raw: List<Claim>, sources: List<Source>, texts: Map<String, String>): List<Claim> {
        // 1. ground numbers & dates in the source text
        val grounded = raw.map { c ->
            val srcText = c.sourceIds.joinToString("\n") { texts[it].orEmpty() }
            val srcNumbers = Text.numbers(srcText).mapNotNull { Text.numericValue(it, language) }
            val missingNums = c.numbers.filter { n ->
                val v = Text.numericValue(n, language) ?: return@filter false
                srcNumbers.none { s -> s == v || (v != 0.0 && kotlin.math.abs(s - v) / kotlin.math.abs(v) < 0.005) }
            }
            val missingYears = c.dates.filter { it !in srcText }
            var status = c.status
            val notes = mutableListOf<String>()
            if (missingNums.isNotEmpty()) { status = ClaimStatus.UNVERIFIED; notes += "Number(s) ${missingNums.joinToString()} not found in source text" }
            if (missingYears.isNotEmpty()) { status = ClaimStatus.UNVERIFIED; notes += "Date(s) ${missingYears.joinToString()} not found in source text" }
            if (status == ClaimStatus.CONFIRMED && hedges.containsMatchIn(c.text)) status = ClaimStatus.ALLEGATION
            if (status == ClaimStatus.CONFIRMED && estimates.containsMatchIn(c.text) && c.numbers.isNotEmpty()) status = ClaimStatus.ESTIMATE
            c.copy(status = status, notes = notes.joinToString("; "))
        }
        // 2. merge near-duplicate claims across sources (independent corroboration)
        val merged = mutableListOf<Claim>()
        for (c in grounded) {
            val cw = Text.contentWords(c.text)
            val idx = merged.indexOfFirst { m ->
                val sim = Text.jaccard(Text.contentWords(m.text), cw)
                val bothNumeric = m.numbers.isNotEmpty() && c.numbers.isNotEmpty()
                numbersCompatible(m, c) && m.dates.toSet() == c.dates.toSet() && sim > (if (bothNumeric) 0.5 else 0.65)
            }
            if (idx >= 0) {
                val m = merged[idx]
                val better = if (m.status == ClaimStatus.UNVERIFIED && c.status != ClaimStatus.UNVERIFIED) c else m
                merged[idx] = better.copy(id = m.id, sourceIds = (m.sourceIds + c.sourceIds).distinct())
            } else merged += c
        }
        // 3. confidence from source tiers, independence, live verification
        val byId = sources.associateBy { it.id }
        return merged.map { c ->
            val srcs = c.sourceIds.mapNotNull { byId[it] }
            val best = srcs.maxOfOrNull { it.reliability } ?: 0.3
            val independent = srcs.map { SourcePolicy.host(it.url).ifEmpty { it.publisher } }.distinct().size
            var conf = best * 0.7 + minOf(independent - 1, 3) * 0.08
            if (srcs.none { it.liveVerified }) conf *= 0.75
            conf *= when (c.status) { ClaimStatus.CONFIRMED -> 1.0; ClaimStatus.ESTIMATE -> 0.85; ClaimStatus.INTERPRETATION -> 0.7; ClaimStatus.ALLEGATION -> 0.65; ClaimStatus.UNVERIFIED -> 0.35 }
            // CONFIRMED requires an authoritative tier or two independent sources
            val status = if (c.status == ClaimStatus.CONFIRMED && best < 0.8 && independent < 2) ClaimStatus.UNVERIFIED else c.status
            c.copy(confidence = (conf * 100).toInt() / 100.0, status = status,
                notes = if (status != c.status) (c.notes + "; single low-tier source").trim(';', ' ') else c.notes)
        }.renumber()
    }

    private fun List<Claim>.renumber() = mapIndexed { i, c -> c.copy(id = "C${i + 1}") }

    private fun numbersCompatible(a: Claim, b: Claim): Boolean {
        val av = a.numbers.mapNotNull { Text.numericValue(it, language) }; val bv = b.numbers.mapNotNull { Text.numericValue(it, language) }
        if (av.isEmpty() || bv.isEmpty()) return true
        return av.any { x -> bv.any { y -> x == y || (x != 0.0 && kotlin.math.abs(x - y) / kotlin.math.abs(x) < 0.01) } }
    }

    /** Claims about the same subject and year with materially different numbers. */
    fun contradictions(claims: List<Claim>): List<Contradiction> {
        val out = mutableListOf<Contradiction>()
        val numeric = claims.filter { it.numbers.isNotEmpty() && it.status != ClaimStatus.UNVERIFIED }
        for (i in numeric.indices) for (j in i + 1 until numeric.size) {
            val a = numeric[i]; val b = numeric[j]
            if (a.sourceIds.intersect(b.sourceIds.toSet()).isNotEmpty()) continue
            if (a.dates.isEmpty() || a.dates.toSet() != b.dates.toSet()) continue
            val sim = Text.jaccard(Text.shingles(a.text, 1), Text.shingles(b.text, 1))
            if (sim < 0.45) continue
            val av = a.numbers.mapNotNull { Text.numericValue(it, language) }.maxOrNull() ?: continue
            val bv = b.numbers.mapNotNull { Text.numericValue(it, language) }.maxOrNull() ?: continue
            if (av == 0.0 || bv == 0.0) continue
            val ratio = maxOf(av, bv) / minOf(av, bv)
            if (ratio in 1.05..20.0) out += Contradiction(a.id, b.id, "Sources disagree: \"${a.numbers.first()}\" vs \"${b.numbers.first()}\" (${a.dates.first()})")
        }
        return out
    }
}

/** Builds dated events ("Oct 2001") from claims, sorted chronologically, with short labels. */
object TimelineBuilder {
    private val months = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    private val dateRe = Regex("""(?i)\b(?:(?:on|in|by)\s+)?(?:(january|february|march|april|may|june|july|august|september|october|november|december)\s+(?:(\d{1,2}),\s+)?)?(1[89]\d{2}|20\d{2})\b""")

    fun build(claims: List<Claim>, max: Int = 14): List<TimelineEvent> {
        data class E(val key: String, val label: String, val ev: TimelineEvent)
        val out = ArrayList<E>()
        for (c in claims) {
            if (!c.displayable) continue
            val m = dateRe.find(c.text) ?: continue
            val month = m.groupValues[1].lowercase().takeIf { it.isNotEmpty() }?.let { months.indexOf(it) + 1 }
            val year = m.groupValues[3]
            val day = m.groupValues[2].toIntOrNull()
            val display = if (month != null) months[month - 1].take(3).replaceFirstChar(Char::uppercase) + " " + year else year
            var label = c.text.removeRange(m.range).replace(Regex("\\s+,"), ",")
                .replace(Regex("(?i)\\b(by|at) the end of\\s*,?\\s*"), "").replace(Regex("^[\\s,]+"), "").replace(Regex(",\\s*,"), ",").trim().trimEnd('.', ',')
            label = label.replaceFirstChar(Char::uppercase)
            out += E("%s-%02d-%02d".format(year, month ?: 0, day ?: 0), Text.truncateWords(label, 8), TimelineEvent(display, Text.truncateWords(label, 8), c.id))
        }
        val sorted = out.sortedBy { it.key }.distinctBy { it.key + it.label.take(12) }
        // keep the timeline readable: prefer events with month precision, at most [max]
        val picked = if (sorted.size <= max) sorted else sorted.sortedByDescending { if (it.key.substring(5, 7) != "00") 1 else 0 }.take(max).sortedBy { it.key }
        return picked.map { it.ev }
    }
}
