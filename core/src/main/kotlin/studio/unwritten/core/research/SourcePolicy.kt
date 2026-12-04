package studio.unwritten.core.research

import studio.unwritten.core.model.SourceKind
import java.net.URI

/** Decides whether a URL is acceptable and how authoritative it is. Wikipedia and mirrors are always rejected. */
object SourcePolicy {
    private val blocked = listOf(
        "wikipedia.org", "wikimedia.org", "wikiwand.com", "wikiless", "fandom.com", "everipedia", "dbpedia.org",
        "reddit.com", "quora.com", "youtube.com", "tiktok.com", "facebook.com", "instagram.com", "x.com", "twitter.com",
        "pinterest.", "answers.com", "brainly", "chegg.com", "coursehero.com",
    )
    private val journalism = mapOf(
        "reuters.com" to 0.95, "apnews.com" to 0.95, "ft.com" to 0.93, "wsj.com" to 0.93, "bloomberg.com" to 0.93,
        "nytimes.com" to 0.9, "washingtonpost.com" to 0.88, "economist.com" to 0.9, "bbc.co.uk" to 0.88, "bbc.com" to 0.88,
        "cnbc.com" to 0.82, "theguardian.com" to 0.85, "fortune.com" to 0.82, "npr.org" to 0.86, "propublica.org" to 0.9,
        "axios.com" to 0.8, "theatlantic.com" to 0.82, "newyorker.com" to 0.84, "latimes.com" to 0.84, "marketwatch.com" to 0.78,
        "barrons.com" to 0.85, "handelsblatt.com" to 0.86, "spiegel.de" to 0.84, "faz.net" to 0.86, "sueddeutsche.de" to 0.84,
        "zeit.de" to 0.83, "elpais.com" to 0.84, "expansion.com" to 0.8, "elmundo.es" to 0.78, "lemonde.fr" to 0.85,
        "nikkei.com" to 0.86, "asia.nikkei.com" to 0.86, "scmp.com" to 0.78, "arstechnica.com" to 0.8, "wired.com" to 0.78,
        "techcrunch.com" to 0.74, "theverge.com" to 0.74, "forbes.com" to 0.7, "businessinsider.com" to 0.68, "cnn.com" to 0.78,
        "nbcnews.com" to 0.8, "cbsnews.com" to 0.8, "abcnews.go.com" to 0.8, "time.com" to 0.8, "politico.com" to 0.8,
    )
    private val courts = listOf("courtlistener.com", "supremecourt.gov", "uscourts.gov", "justia.com", "law.cornell.edu", "curia.europa.eu", "bailii.org", "casetext.com")
    private val regulators = listOf("federalregister.gov", "ftc.gov", "fca.org.uk", "esma.europa.eu", "bafin.de", "cnmv.es", "finra.org", "cftc.gov", "federalreserve.gov", "occ.gov", "fdic.gov", "consumerfinance.gov", "eur-lex.europa.eu")
    private val academic = listOf("doi.org", "openalex.org", "ssrn.com", "nber.org", "arxiv.org", "jstor.org", "sciencedirect.com", "springer.com", "wiley.com", "hbs.edu", "harvard.edu", "stanford.edu", "mit.edu", "ox.ac.uk", "cam.ac.uk")

    fun host(url: String): String = runCatching { URI(url.trim()).host?.lowercase()?.removePrefix("www.") }.getOrNull() ?: ""

    fun isBlocked(url: String): Boolean {
        val h = host(url)
        if (h.isEmpty()) return true
        return blocked.any { h == it || h.endsWith(".$it") || h.contains(it.trimEnd('.')) && it.endsWith(".") } ||
            h.contains("wikipedia") || h.contains("wiki.")
    }

    /** Classifies a URL. Returns kind and a base reliability in 0..1. */
    fun classify(url: String, hint: SourceKind? = null): Pair<SourceKind, Double> {
        val h = host(url)
        fun matches(list: Collection<String>) = list.any { h == it || h.endsWith(".$it") }
        return when {
            h == "sec.gov" || h.endsWith(".sec.gov") -> if (url.contains("/Archives/edgar")) SourceKind.SEC_FILING to 0.98 else SourceKind.REGULATORY to 0.95
            matches(courts) -> SourceKind.COURT to 0.95
            matches(regulators) -> SourceKind.REGULATORY to 0.93
            h.endsWith(".gov") || h.endsWith(".gov.uk") || h.endsWith(".europa.eu") || h.endsWith(".bund.de") || h.endsWith(".gob.es") || h.endsWith(".gc.ca") -> SourceKind.GOVERNMENT to 0.93
            matches(academic) || h.endsWith(".edu") || h.endsWith(".ac.uk") -> SourceKind.ACADEMIC to 0.85
            matches(journalism.keys) -> SourceKind.JOURNALISM to (journalism.entries.first { h == it.key || h.endsWith("." + it.key) }.value)
            hint != null -> hint to when (hint) { SourceKind.OFFICIAL_COMPANY -> 0.85; SourceKind.FINANCIAL_REPORT -> 0.85; SourceKind.USER_PROVIDED -> 0.6; else -> 0.5 }
            else -> SourceKind.OTHER to 0.4
        }
    }

    fun canonicalUrl(url: String): String = runCatching {
        val u = URI(url.trim())
        val q = u.rawQuery?.split('&')?.filterNot { it.startsWith("utm_") || it.startsWith("fbclid") || it.startsWith("gclid") }?.sorted()?.joinToString("&")
        "${u.scheme?.lowercase() ?: "https"}://${host(url)}${(u.rawPath ?: "").trimEnd('/')}${if (q.isNullOrEmpty()) "" else "?$q"}"
    }.getOrDefault(url.trim())
}
