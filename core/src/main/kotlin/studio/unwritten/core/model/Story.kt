package studio.unwritten.core.model

import kotlinx.serialization.Serializable

@Serializable
data class StoryAngle(
    val title: String,
    val centralQuestion: String,
    val conflict: String,
    val stakes: String,
    val surprise: String,
    val finalRevelation: String,
    val evidenceClaimIds: List<String>,
    val modelScore: Double = 0.0,
    val evidenceScore: Double = 0.0,
    val totalScore: Double = 0.0,
)

@Serializable
enum class HookTechnique(val description: String) {
    UNEXPECTED_REVELATION("Open on a fact the viewer does not expect"),
    CONTRADICTION("Two true things that seem impossible together"),
    MYSTERY("A concrete unanswered question the film will resolve"),
    FINANCIAL_SHOCK("A precise, sourced number with stakes"),
    HISTORICAL_IRONY("A past moment that reads differently in hindsight"),
    HIGH_STAKES_CONFLICT("Who stood to win and lose, right now"),
    UNANSWERED_QUESTION("A question the audience cannot answer yet"),
    UNEXPECTED_CONSEQUENCE("A small decision that caused a huge result"),
}

@Serializable
data class HookScores(
    val curiosity: Double, val clarity: Double, val originality: Double,
    val emotionalImpact: Double, val relevance: Double, val storyConnection: Double,
) {
    val mean get() = (curiosity + clarity + originality + emotionalImpact + relevance + storyConnection) / 6.0
}

@Serializable
data class Hook(
    val technique: HookTechnique,
    val text: String,
    val scores: HookScores? = null,
    val penalties: List<String> = emptyList(),
    val total: Double = 0.0,
)

@Serializable
data class ScriptSegment(
    val id: String,
    val narration: String,
    val claimIds: List<String> = emptyList(),
    val visualNote: String = "",
    val musicMood: MusicMood = MusicMood.NEUTRAL,
)

@Serializable
data class Chapter(
    val index: Int,
    val title: String,
    val purpose: String,
    val targetWords: Int,
    val segments: List<ScriptSegment>,
    val mood: MusicMood = MusicMood.NEUTRAL,
) {
    val wordCount get() = segments.sumOf { it.narration.wordCount() }
}

@Serializable
data class ReviewNote(val pass: Int, val chapterIndex: Int?, val issue: String, val action: String)

@Serializable
data class Script(
    val title: String,
    val language: Language,
    val angle: StoryAngle,
    val hooks: List<Hook>,
    val selectedHook: Hook,
    val chapters: List<Chapter>,
    val targetSeconds: Int,
    val reviewLog: List<ReviewNote> = emptyList(),
) {
    val totalWords get() = chapters.sumOf { it.wordCount }
    fun allSegments() = chapters.flatMap { it.segments }
}

@Serializable
enum class MusicMood { NEUTRAL, TENSION, DISCOVERY, REVEAL, SOMBER, RESOLVE }

fun String.wordCount(): Int = trim().split(Regex("\\s+")).count { it.any(Char::isLetterOrDigit) }
