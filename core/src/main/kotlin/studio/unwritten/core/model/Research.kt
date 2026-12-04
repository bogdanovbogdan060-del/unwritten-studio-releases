package studio.unwritten.core.model

import kotlinx.serialization.Serializable

/** Source categories in priority order (lower [tier] = more authoritative). Wikipedia is never accepted. */
@Serializable
enum class SourceKind(val tier: Int, val label: String) {
    OFFICIAL_COMPANY(1, "Official company document"),
    GOVERNMENT(2, "Government record"),
    SEC_FILING(3, "SEC filing"),
    FINANCIAL_REPORT(4, "Financial report"),
    COURT(5, "Court document"),
    REGULATORY(6, "Regulatory publication"),
    JOURNALISM(7, "Reputable journalism"),
    ACADEMIC(8, "Academic research"),
    USER_PROVIDED(9, "User-provided material"),
    OTHER(10, "Other verifiable source");
}

@Serializable
data class Source(
    val id: String,
    val url: String,
    val title: String,
    val publisher: String,
    val kind: SourceKind,
    val publishedDate: String? = null,
    val retrievedAt: Long = 0,
    val excerpt: String = "",
    val contentHash: String = "",
    val reliability: Double = 0.0,
    val relevance: Double = 0.0,
    /** True when retrieved live during this production; false for offline/local/fixture material. */
    val liveVerified: Boolean = false,
)

@Serializable
enum class ClaimStatus { CONFIRMED, ESTIMATE, ALLEGATION, INTERPRETATION, UNVERIFIED }

@Serializable
data class Claim(
    val id: String,
    val text: String,
    val status: ClaimStatus,
    val sourceIds: List<String>,
    val numbers: List<String> = emptyList(),
    val dates: List<String> = emptyList(),
    val confidence: Double = 0.0,
    val notes: String = "",
) {
    /** True when a figure or date in the claim could not be found in its source text. */
    val groundingFailed: Boolean get() = notes.contains("not found")
    /** Usable as on-screen evidence: not contradicted by its own source. */
    val displayable: Boolean get() = !groundingFailed && status != ClaimStatus.INTERPRETATION
}

@Serializable
data class Contradiction(val claimA: String, val claimB: String, val description: String)

@Serializable
data class TimelineEvent(val date: String, val label: String, val claimId: String? = null)

/** A real numeric series (e.g. from SEC XBRL company facts) usable for charts. */
@Serializable
data class DataSeries(
    val id: String,
    val title: String,
    val unit: String,
    val points: List<DataPoint>,
    val sourceId: String,
)

@Serializable
data class DataPoint(val label: String, val value: Double)

@Serializable
data class ResearchDossier(
    val topic: String,
    val language: Language,
    val sources: List<Source>,
    val claims: List<Claim>,
    val contradictions: List<Contradiction> = emptyList(),
    val timeline: List<TimelineEvent> = emptyList(),
    val series: List<DataSeries> = emptyList(),
    val keyEntities: List<String> = emptyList(),
    val online: Boolean,
    val generatedAt: Long,
    val warnings: List<String> = emptyList(),
) {
    fun claim(id: String) = claims.firstOrNull { it.id == id }
    fun source(id: String) = sources.firstOrNull { it.id == id }
}
