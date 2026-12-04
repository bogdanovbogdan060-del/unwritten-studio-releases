package studio.unwritten.core.research

import kotlinx.serialization.json.*
import studio.unwritten.core.model.DataPoint
import studio.unwritten.core.model.DataSeries
import studio.unwritten.core.model.SourceKind
import studio.unwritten.core.util.StudioLog
import java.net.URLEncoder

/** A candidate source discovered by a provider before ranking/reading. */
data class Candidate(
    val url: String,
    val title: String,
    val publisher: String,
    val kindHint: SourceKind?,
    val date: String?,
    val snippet: String,
    val relevance: Double,
    /** Text already available (e.g. API abstract), so the page does not need to be fetched. */
    val preloadedText: String? = null,
)

data class ProviderResult(val candidates: List<Candidate>, val series: List<Pair<DataSeries, Candidate>> = emptyList(), val notes: List<String> = emptyList())

data class ResearchQuery(val topic: String, val entities: List<String>, val companies: List<String>, val tickers: List<String>, val searchPhrases: List<String>, val years: List<Int>)

interface SourceProvider {
    val name: String
    suspend fun search(q: ResearchQuery, http: HttpClient, cfg: ResearchConfig, log: StudioLog): ProviderResult
}

internal fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
internal val lenient = Json { ignoreUnknownKeys = true; isLenient = true }
internal fun JsonElement?.str(key: String): String? = (this as? JsonObject)?.get(key)?.let { (it as? JsonPrimitive)?.contentOrNull }

/** SEC EDGAR: company lookup, filings index, XBRL financial facts and full-text search. */
class SecEdgarProvider : SourceProvider {
    override val name = "SEC EDGAR"

    override suspend fun search(q: ResearchQuery, http: HttpClient, cfg: ResearchConfig, log: StudioLog): ProviderResult {
        if (cfg.secUserAgent.isBlank()) return ProviderResult(emptyList(), notes = listOf("SEC EDGAR skipped: administrator has not configured the SEC contact User-Agent in Settings."))
        val headers = mapOf("User-Agent" to cfg.secUserAgent, "Accept" to "application/json")
        val out = mutableListOf<Candidate>()
        val series = mutableListOf<Pair<DataSeries, Candidate>>()
        val ciks = resolveCiks(q, http, headers)
        for ((cik, name) in ciks.take(2)) {
            val padded = cik.padStart(10, '0')
            val sub = http.get("https://data.sec.gov/submissions/CIK$padded.json", headers)
            if (sub.status == 200) out += parseFilings(sub.body, cik, name)
            val facts = http.get("https://data.sec.gov/api/xbrl/companyfacts/CIK$padded.json", headers, maxBytes = 30_000_000)
            if (facts.status == 200) {
                val factsCandidate = Candidate("https://data.sec.gov/api/xbrl/companyfacts/CIK$padded.json", "$name — XBRL company facts (SEC)", "U.S. Securities and Exchange Commission", SourceKind.SEC_FILING, null, "Structured financial data reported in $name filings.", 0.9)
                parseFacts(facts.body, name).forEach { series += it to factsCandidate }
            }
        }
        for (phrase in q.searchPhrases.take(2)) {
            val r = http.get("https://efts.sec.gov/LATEST/search-index?q=${enc("\"$phrase\"")}", headers)
            if (r.status == 200) out += parseFullText(r.body)
        }
        return ProviderResult(out, series)
    }

    private suspend fun resolveCiks(q: ResearchQuery, http: HttpClient, headers: Map<String, String>): List<Pair<String, String>> {
        val r = http.get("https://www.sec.gov/files/company_tickers.json", headers)
        val found = mutableListOf<Pair<String, String>>()
        if (r.status == 200) {
            val obj = lenient.parseToJsonElement(r.body).jsonObject
            val wanted = (q.companies + q.tickers).map { it.lowercase().trim() }.filter { it.length >= 2 }
            for (e in obj.values) {
                val t = e.str("ticker")?.lowercase() ?: continue
                val title = e.str("title") ?: continue
                val tl = title.lowercase()
                if (wanted.any { w -> t == w || tl == w || tl.startsWith("$w ") || tl.startsWith("$w,") || tl.startsWith("$w.") }) {
                    found += (e.str("cik_str") ?: continue) to title
                }
            }
        }
        if (found.isEmpty()) {
            // Historical / delisted companies: EDGAR entity autocomplete.
            for (c in q.companies.take(2)) {
                val s = http.get("https://efts.sec.gov/LATEST/search-index?keysTyped=${enc(c)}", headers)
                if (s.status != 200) continue
                val hits = runCatching { lenient.parseToJsonElement(s.body).jsonObject["hits"]?.jsonObject?.get("hits")?.jsonArray }.getOrNull() ?: continue
                hits.firstOrNull()?.let { h ->
                    val src = h.jsonObject["_source"]
                    val cik = h.jsonObject["_id"]?.jsonPrimitive?.contentOrNull ?: src.str("cik")
                    val name = src.str("entity") ?: c
                    if (cik != null) found += cik.trimStart('0') to name
                }
            }
        }
        return found.distinctBy { it.first }
    }

    internal fun parseFilings(body: String, cik: String, name: String): List<Candidate> {
        val recent = lenient.parseToJsonElement(body).jsonObject["filings"]?.jsonObject?.get("recent")?.jsonObject ?: return emptyList()
        fun arr(k: String) = recent[k]?.jsonArray?.map { it.jsonPrimitive.contentOrNull ?: "" } ?: emptyList()
        val acc = arr("accessionNumber"); val date = arr("filingDate"); val form = arr("form"); val doc = arr("primaryDocument"); val desc = arr("primaryDocDescription")
        val important = setOf("10-K", "10-K405", "10-Q", "8-K", "DEF 14A", "S-1", "20-F", "6-K", "SC 13D", "424B4")
        val out = mutableListOf<Candidate>()
        var tenKs = 0; var others = 0
        for (i in acc.indices) {
            val f = form.getOrNull(i) ?: continue
            if (f !in important) continue
            val isAnnual = f.startsWith("10-K") || f == "20-F"
            if (isAnnual && tenKs >= 3) continue
            if (!isAnnual && others >= 6) continue
            if (isAnnual) tenKs++ else others++
            val url = "https://www.sec.gov/Archives/edgar/data/$cik/${acc[i].replace("-", "")}/${doc.getOrNull(i) ?: ""}"
            out += Candidate(url, "$name — Form $f (${date.getOrNull(i)})", "U.S. Securities and Exchange Commission (EDGAR)", SourceKind.SEC_FILING, date.getOrNull(i), desc.getOrNull(i) ?: f, if (isAnnual) 0.9 else 0.7)
        }
        return out
    }

    internal fun parseFacts(body: String, name: String): List<DataSeries> {
        val gaap = lenient.parseToJsonElement(body).jsonObject["facts"]?.jsonObject?.get("us-gaap")?.jsonObject ?: return emptyList()
        val metrics = listOf(
            "Revenues" to "Revenue", "RevenueFromContractWithCustomerExcludingAssessedTax" to "Revenue",
            "NetIncomeLoss" to "Net income", "Assets" to "Total assets", "LongTermDebt" to "Long-term debt",
        )
        val out = mutableListOf<DataSeries>()
        val usedTitles = mutableSetOf<String>()
        for ((tag, title) in metrics) {
            if (title in usedTitles) continue
            val usd = gaap[tag]?.jsonObject?.get("units")?.jsonObject?.get("USD")?.jsonArray ?: continue
            val annual = usd.mapNotNull { it as? JsonObject }
                .filter { (it.str("form") ?: "").startsWith("10-K") && Regex("^CY\\d{4}$").matches(it.str("frame") ?: "") }
                .associateBy { it.str("frame")!!.removePrefix("CY") }
                .toSortedMap()
            if (annual.size < 3) continue
            val pts = annual.entries.toList().takeLast(10).map { (year, o) -> DataPoint(year, o["val"]!!.jsonPrimitive.double) }
            out += DataSeries("sec-$tag", "$name — $title", "USD", pts, sourceId = "")
            usedTitles += title
        }
        return out
    }

    internal fun parseFullText(body: String): List<Candidate> {
        val hits = runCatching { lenient.parseToJsonElement(body).jsonObject["hits"]!!.jsonObject["hits"]!!.jsonArray }.getOrNull() ?: return emptyList()
        return hits.take(6).mapNotNull { h ->
            val id = h.jsonObject["_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val src = h.jsonObject["_source"]?.jsonObject ?: return@mapNotNull null
            val adsh = id.substringBefore(':'); val file = id.substringAfter(':')
            val cik = src["ciks"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull?.trimStart('0') ?: return@mapNotNull null
            val names = src["display_names"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: "EDGAR filer"
            val form = src.str("form") ?: src.str("root_form") ?: "filing"
            Candidate("https://www.sec.gov/Archives/edgar/data/$cik/${adsh.replace("-", "")}/$file", "$names — $form (${src.str("file_date")})", "U.S. Securities and Exchange Commission (EDGAR)", SourceKind.SEC_FILING, src.str("file_date"), form, 0.75)
        }
    }
}

class CourtListenerProvider : SourceProvider {
    override val name = "CourtListener"
    override suspend fun search(q: ResearchQuery, http: HttpClient, cfg: ResearchConfig, log: StudioLog): ProviderResult {
        val headers = buildMap { if (cfg.courtListenerToken.isNotBlank()) put("Authorization", "Token ${cfg.courtListenerToken}") }
        val query = (q.companies.ifEmpty { q.entities }).take(2).joinToString(" OR ") { "\"$it\"" }.ifBlank { q.topic }
        val r = http.get("https://www.courtlistener.com/api/rest/v4/search/?type=o&order_by=score%20desc&q=${enc(query)}", headers)
        if (r.status != 200) return ProviderResult(emptyList(), notes = listOf("CourtListener HTTP ${r.status}"))
        return ProviderResult(parse(r.body))
    }

    internal fun parse(body: String): List<Candidate> {
        val results = lenient.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return emptyList()
        return results.take(6).mapNotNull { e ->
            val url = e.str("absolute_url") ?: return@mapNotNull null
            val snippet = (e as JsonObject)["opinions"]?.jsonArray?.firstOrNull()?.str("snippet") ?: e.str("snippet") ?: ""
            Candidate("https://www.courtlistener.com$url", e.str("caseName") ?: "Court opinion", e.str("court") ?: "U.S. court", SourceKind.COURT, e.str("dateFiled"), snippet, 0.7)
        }
    }
}

class FederalRegisterProvider : SourceProvider {
    override val name = "Federal Register"
    override suspend fun search(q: ResearchQuery, http: HttpClient, cfg: ResearchConfig, log: StudioLog): ProviderResult {
        val term = (q.companies.firstOrNull() ?: q.topic)
        val r = http.get("https://www.federalregister.gov/api/v1/documents.json?per_page=8&order=relevance&conditions%5Bterm%5D=${enc(term)}")
        if (r.status != 200) return ProviderResult(emptyList(), notes = listOf("Federal Register HTTP ${r.status}"))
        return ProviderResult(parse(r.body))
    }

    internal fun parse(body: String): List<Candidate> {
        val results = lenient.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return emptyList()
        return results.mapNotNull { e ->
            val url = e.str("html_url") ?: return@mapNotNull null
            val agency = (e as JsonObject)["agencies"]?.jsonArray?.firstOrNull()?.str("name") ?: "Federal Register"
            val abs = e.str("abstract") ?: ""
            Candidate(url, e.str("title") ?: "Federal Register document", agency, SourceKind.REGULATORY, e.str("publication_date"), abs, 0.6, preloadedText = abs.takeIf { it.length > 200 })
        }
    }
}

/** GDELT DOC 2.0 — discovers recent journalism; results are filtered by [SourcePolicy]. */
class GdeltProvider : SourceProvider {
    override val name = "GDELT news index"
    override suspend fun search(q: ResearchQuery, http: HttpClient, cfg: ResearchConfig, log: StudioLog): ProviderResult {
        val query = (q.companies.ifEmpty { q.entities }.take(1).map { "\"$it\"" } + q.searchPhrases.take(1)).joinToString(" ").ifBlank { q.topic }
        val r = http.get("https://api.gdeltproject.org/api/v2/doc/doc?mode=artlist&format=json&maxrecords=75&sort=hybridrel&query=${enc(query)}")
        if (r.status != 200) return ProviderResult(emptyList(), notes = listOf("GDELT HTTP ${r.status}"))
        return ProviderResult(parse(r.body))
    }

    internal fun parse(body: String): List<Candidate> {
        val arts = runCatching { lenient.parseToJsonElement(body).jsonObject["articles"]?.jsonArray }.getOrNull() ?: return emptyList()
        return arts.mapNotNull { a ->
            val url = a.str("url") ?: return@mapNotNull null
            if (SourcePolicy.isBlocked(url) || SourcePolicy.classify(url).first != SourceKind.JOURNALISM) return@mapNotNull null
            val d = a.str("seendate")?.take(8)?.let { "${it.take(4)}-${it.substring(4, 6)}-${it.substring(6, 8)}" }
            Candidate(url, a.str("title") ?: url, a.str("domain") ?: SourcePolicy.host(url), SourceKind.JOURNALISM, d, "", 0.6)
        }.distinctBy { it.title.lowercase() }.take(10)
    }
}

/** OpenAlex — academic literature with abstracts (reconstructed from the inverted index). */
class OpenAlexProvider : SourceProvider {
    override val name = "OpenAlex"
    override suspend fun search(q: ResearchQuery, http: HttpClient, cfg: ResearchConfig, log: StudioLog): ProviderResult {
        val r = http.get("https://api.openalex.org/works?per-page=6&search=${enc(q.companies.firstOrNull() ?: q.topic)}")
        if (r.status != 200) return ProviderResult(emptyList(), notes = listOf("OpenAlex HTTP ${r.status}"))
        return ProviderResult(parse(r.body))
    }

    internal fun parse(body: String): List<Candidate> {
        val results = lenient.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return emptyList()
        return results.mapNotNull { w ->
            val o = w as JsonObject
            val loc = o["primary_location"] as? JsonObject
            val url = loc.str("landing_page_url") ?: o.str("doi") ?: return@mapNotNull null
            val inv = o["abstract_inverted_index"] as? JsonObject
            val abstract = inv?.let { idx ->
                val words = sortedMapOf<Int, String>()
                idx.forEach { (word, positions) -> positions.jsonArray.forEach { p -> words[p.jsonPrimitive.int] = word } }
                words.values.joinToString(" ")
            } ?: ""
            Candidate(url, o.str("display_name") ?: "Academic work", (loc?.get("source") as? JsonObject).str("display_name") ?: "Academic publication", SourceKind.ACADEMIC, o.str("publication_year"), abstract.take(300), 0.5, preloadedText = abstract.takeIf { it.length > 200 })
        }
    }
}
