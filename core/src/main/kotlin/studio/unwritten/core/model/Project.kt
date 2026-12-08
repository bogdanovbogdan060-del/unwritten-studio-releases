package studio.unwritten.core.model

import kotlinx.serialization.Serializable
import studio.unwritten.core.channels.CharacterMode
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.channels.VideoPacing
import studio.unwritten.core.character.CharacterSpec

/** Every stage of the production pipeline, in execution order. */
@Serializable
enum class Stage(val heavy: Boolean, val needsNetwork: Boolean = false) {
    TOPIC_ANALYSIS(false),
    RESEARCH(false, needsNetwork = true),
    SOURCE_VERIFICATION(false),
    STORY_DEVELOPMENT(true),
    HOOK_GENERATION(true),
    SCRIPT_GENERATION(true),
    SCRIPT_QC(true),
    NARRATION(true),
    VISUAL_PLANNING(false),
    VISUAL_PRODUCTION(true),
    CHARACTER_ANIMATION(false),
    VIDEO_EDITING(false),
    SUBTITLES(false),
    SOUND_DESIGN(true),
    THUMBNAIL(false),
    METADATA(false),
    RENDER(true),
    FINAL_QC(true),
    EXPORT(false);
}

@Serializable
enum class StageStatus { PENDING, RUNNING, DONE, FAILED, SKIPPED }

@Serializable
enum class ProjectStatus { DRAFT, QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED }

@Serializable
data class Resolution(val width: Int, val height: Int) {
    companion object {
        val FHD = Resolution(1920, 1080)
        val HD = Resolution(1280, 720)
        val SD = Resolution(854, 480)
    }
    override fun toString() = "${width}x$height"
}

@Serializable
data class ProductionSettings(
    val language: Language = Language.EN,
    val targetMinutes: Double = 18.0,
    val resolution: Resolution = Resolution.FHD,
    val fps: Int = 30,
    val voiceId: String = "kokoro:am_michael",
    val voiceSpeed: Double = 0.95,
    val burnInSubtitles: Boolean = true,
    val reviewPasses: Int = 2,
    val musicEnabled: Boolean = true,
    val sfxEnabled: Boolean = true,
    val characterEnabled: Boolean = true,
    val allowNetworkResearch: Boolean = true,
    /** Optional user-provided notes/documents used as research material (works offline). */
    val userNotes: String = "",
    val videoBitrate: Int = 8_000_000,
    /** Channel this production belongs to (null only for projects created before channels existed). */
    val channelId: String? = null,
    val channelName: String = "",
    /** The channel's writing brief, added to every writer prompt. */
    val channelInstructions: String = "",
    /** The channel's guidance for the research step. */
    val researchInstructions: String = "",
    /** Library character (and approved version) used, for the project record. */
    val characterId: String? = null,
    val characterVersion: Int? = null,
    val presenter: PresenterSettings = PresenterSettings(),
    val branding: BrandingSettings = BrandingSettings(),
    val pacing: VideoPacing = VideoPacing.STANDARD,
)

/** A character reference image copied into the project, so the project keeps its character even if the channel changes. */
@Serializable
data class PresenterImage(val path: String, val view: ReferenceView, val hasAlpha: Boolean, val sha256: String)

@Serializable
data class PresenterSettings(
    val mode: CharacterMode = CharacterMode.BUILTIN,
    val images: List<PresenterImage> = emptyList(),
    val builtin: CharacterSpec? = null,
    /** Share of running time with the presenter on screen. */
    val share: Double = 0.12,
    /** The character's cut-out rig, when the user chose to use it in videos; part files are copied to [rigDir]. */
    val rig: studio.unwritten.core.character.CharacterRig? = null,
    val rigDir: String? = null,
)

@Serializable
data class BrandingSettings(
    val watermark: String = "UNWRITTEN",
    val kicker: String = "",
    val logoPath: String? = null,
    val accentColor: Int = studio.unwritten.core.channels.ChannelBranding.DEFAULT_ACCENT,
    val logoPosition: studio.unwritten.core.channels.LogoPosition = studio.unwritten.core.channels.LogoPosition.TOP_RIGHT,
    val subtitleSize: studio.unwritten.core.channels.SubtitleSize = studio.unwritten.core.channels.SubtitleSize.MEDIUM,
    val openingTitle: Boolean = true,
    val endCard: Boolean = true,
    val thumbnailDesign: String? = null,
)

@Serializable
data class StageRecord(
    val stage: Stage,
    val status: StageStatus = StageStatus.PENDING,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val attempts: Int = 0,
    val error: ProductionError? = null,
    val note: String = "",
)

@Serializable
data class Project(
    val id: String,
    val topic: String,
    val ownerUserId: String,
    val createdAt: Long,
    val settings: ProductionSettings,
    val status: ProjectStatus = ProjectStatus.DRAFT,
    val stages: List<StageRecord> = Stage.entries.map { StageRecord(it) },
    val title: String? = null,
    val outputPath: String? = null,
) {
    fun record(stage: Stage) = stages.first { it.stage == stage }
    fun withStage(rec: StageRecord) = copy(stages = stages.map { if (it.stage == rec.stage) rec else it })
}

/** Structured, user-explainable error. [code] is stable and documented in docs/ERROR_CODES.md. */
@Serializable
data class ProductionError(
    val code: String,
    val stage: Stage?,
    val message: String,
    val recoverable: Boolean,
    val technical: String = "",
    val at: Long = System.currentTimeMillis(),
)

class ProductionException(val error: ProductionError, cause: Throwable? = null) : Exception("${error.code}: ${error.message}", cause)

object ErrorCodes {
    const val LLM_NOT_INSTALLED = "E-LLM-001"
    const val LLM_LOAD_FAILED = "E-LLM-002"
    const val LLM_OUTPUT_UNPARSEABLE = "E-LLM-003"
    const val LLM_GENERATION_FAILED = "E-LLM-004"
    const val RESEARCH_OFFLINE = "W-RES-001"
    const val RESEARCH_NO_SOURCES = "E-RES-002"
    const val RESEARCH_HTTP = "E-RES-003"
    const val SCRIPT_TOO_SHORT = "E-SCR-001"
    const val SCRIPT_QC_FAILED = "E-SCR-002"
    const val TTS_NOT_INSTALLED = "E-TTS-001"
    const val TTS_FAILED = "E-TTS-002"
    const val TTS_UNSUPPORTED_VOICE = "E-TTS-003"
    const val VISUAL_FAILED = "E-VIS-001"
    const val RENDER_ENCODER = "E-REN-001"
    const val RENDER_MUX = "E-REN-002"
    const val RENDER_OUTPUT_INVALID = "E-REN-003"
    const val QA_CRITICAL = "E-QA-001"
    const val RESOURCE_THERMAL = "P-RES-001"
    const val RESOURCE_BATTERY = "P-RES-002"
    const val RESOURCE_MEMORY = "P-RES-003"
    const val RESOURCE_STORAGE = "E-RES-004"
    const val QUOTA_EXCEEDED = "E-USR-001"
    const val CANCELLED = "E-CAN-001"
    const val INTERNAL = "E-INT-001"
}
