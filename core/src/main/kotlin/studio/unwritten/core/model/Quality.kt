package studio.unwritten.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Severity { INFO, WARNING, CRITICAL }

@Serializable
enum class QualityArea { RESEARCH, SCRIPT, NARRATION, VISUALS, EDITING, AUDIO, RENDER }

/** One real, executed check. Scores are derived only from these records. */
@Serializable
data class CheckResult(
    val area: QualityArea,
    val name: String,
    val passed: Boolean,
    val severity: Severity,
    val detail: String,
    val metric: Double? = null,
)

@Serializable
data class AreaScore(val area: QualityArea, val score: Int, val checksRun: Int, val checksPassed: Int, val critical: Int)

@Serializable
data class QualityReport(val checks: List<CheckResult>, val createdAt: Long) {
    val criticalFailures get() = checks.filter { !it.passed && it.severity == Severity.CRITICAL }
    val warnings get() = checks.filter { !it.passed && it.severity == Severity.WARNING }

    /** Score = weighted pass ratio of checks actually executed for the area (CRITICAL weight 3, WARNING 2, INFO 1). */
    fun areaScores(): List<AreaScore> = QualityArea.entries.mapNotNull { area ->
        val list = checks.filter { it.area == area }
        if (list.isEmpty()) return@mapNotNull null
        fun w(c: CheckResult) = when (c.severity) { Severity.CRITICAL -> 3.0; Severity.WARNING -> 2.0; Severity.INFO -> 1.0 }
        val total = list.sumOf { w(it) }
        val ok = list.filter { it.passed }.sumOf { w(it) }
        AreaScore(area, (100 * ok / total).toInt(), list.size, list.count { it.passed }, list.count { !it.passed && it.severity == Severity.CRITICAL })
    }

    operator fun plus(other: QualityReport) = QualityReport(checks + other.checks, maxOf(createdAt, other.createdAt))
}
