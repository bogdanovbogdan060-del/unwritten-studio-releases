package studio.unwritten.core.channels

import kotlinx.serialization.Serializable
import studio.unwritten.core.character.CharacterSpec
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.Resolution
import studio.unwritten.core.narration.ChannelVoice

/** How a channel's presenter is drawn. */
@Serializable
enum class CharacterMode {
    /** The built-in vector UNWRITTEN presenter. */
    BUILTIN,
    /** The channel's own uploaded reference image, shown unaltered with motion. */
    REFERENCE_IMAGE,
    /** No presenter in this channel's videos. */
    NONE,
}

/** How often the presenter appears (share of the film's running time). */
@Serializable
enum class CharacterPresence(val share: Double) { MINIMAL(0.06), BALANCED(0.12), FREQUENT(0.20) }

/**
 * Which view a reference image shows. PRIMARY (front), FULL_BODY and PORTRAIT (face close-up) are used for the
 * matching shot framings in videos; SIDE, BACK and DETAIL are kept as identity references for the character.
 */
@Serializable
enum class ReferenceView { PRIMARY, FULL_BODY, PORTRAIT, SIDE, BACK, DETAIL;
    val usedInVideo get() = this == PRIMARY || this == FULL_BODY || this == PORTRAIT
}

/**
 * One uploaded character reference. The original file is kept byte-for-byte; the working copy is an
 * orientation-corrected, size-limited PNG made from it (never the other way round).
 * Paths are relative to the channel directory.
 */
@Serializable
data class CharacterReference(
    val id: String,
    val view: ReferenceView,
    val originalFile: String,
    val workingFile: String,
    val sha256: String,
    val width: Int,
    val height: Int,
    val hasAlpha: Boolean,
    val addedAt: Long,
    val sourceName: String = "",
    /** A snapshot of the character's 3D model (derived material, not an original drawing). */
    val fromModel: Boolean = false,
) {
    /** Snapshots made before [fromModel] was recorded are recognised by the name the app gave them. */
    val isModelSnapshot get() = fromModel || sourceName == "3d-snapshot.png"
}

@Serializable
data class ChannelCharacter(
    val mode: CharacterMode = CharacterMode.BUILTIN,
    /** Character from the Character Library assigned to this channel (its approved version is used in videos). */
    val libraryId: String? = null,
    val name: String = "",
    val references: List<CharacterReference> = emptyList(),
    val presence: CharacterPresence = CharacterPresence.BALANCED,
    val builtin: CharacterSpec = CharacterSpec(approved = true),
) {
    val primary: CharacterReference? get() = references.firstOrNull { it.view == ReferenceView.PRIMARY } ?: references.firstOrNull()
}

/** Shot rhythm of a channel's films. */
@Serializable
enum class VideoPacing(val beatScale: Double) { CALM(1.3), STANDARD(1.0), FAST(0.75) }

@Serializable
enum class LogoPosition { TOP_RIGHT, TOP_LEFT, BOTTOM_RIGHT }

@Serializable
enum class SubtitleSize(val px: Float) { SMALL(32f), MEDIUM(38f), LARGE(46f) }

/** Preferred thumbnail concept; AUTO keeps the best-scoring design. Ids match ThumbnailEngine designs. */
@Serializable
enum class ThumbnailStyle(val designId: String?) { AUTO(null), PRESENTER("presenter"), FIGURE("figure"), DOCUMENT("document"), BOLD_TYPE("contrast") }

@Serializable
data class ChannelBranding(
    /** Corner watermark; empty = channel name. */
    val watermark: String = "",
    /** Line above the film title, e.g. "A History Files documentary"; empty = generated from the channel name. */
    val kicker: String = "",
    val showLogo: Boolean = true,
    /** Accent colour (ARGB) of watermark and subtitle highlight. */
    val accentColor: Int = DEFAULT_ACCENT,
    val logoPosition: LogoPosition = LogoPosition.TOP_RIGHT,
    val subtitleSize: SubtitleSize = SubtitleSize.MEDIUM,
    /** Film title card after the cold open. */
    val openingTitle: Boolean = true,
    /** Closing card at the end of the film. */
    val endCard: Boolean = true,
    val thumbnailStyle: ThumbnailStyle = ThumbnailStyle.AUTO,
) {
    companion object { const val DEFAULT_ACCENT = 0xFFD4AF37.toInt() }
}

/** What the channel makes and for whom; combined into the writer's brief for every video. */
@Serializable
data class ContentProfile(
    val subjects: String = "",
    val audience: String = "",
    val storytelling: String = "",
    val tone: String = "",
    /** Extra guidance for the research step (sources to prefer, scope). */
    val researchInstructions: String = "",
)

/** Production defaults for new videos of the channel (each video can still override them). */
@Serializable
data class ChannelProduction(
    val resolution: Resolution = Resolution.FHD,
    val burnSubtitles: Boolean = true,
    val music: Boolean = true,
    val sfx: Boolean = true,
    val reviewPasses: Int = 2,
)

/** An independent content operation: identity, voice, character, style and instructions. */
@Serializable
data class Channel(
    val id: String,
    val name: String,
    val description: String = "",
    /** Niche / category, e.g. "Business history". */
    val category: String = "",
    /** Optional link to the YouTube channel (not contacted by the app). */
    val youtubeUrl: String = "",
    /** Working copy of the banner (relative to the channel dir). */
    val bannerFile: String? = null,
    /** Working copy of the logo (relative to the channel dir); the original is kept beside it. */
    val logoFile: String? = null,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    val language: Language = Language.EN,
    val voice: ChannelVoice = ChannelVoice(),
    val character: ChannelCharacter = ChannelCharacter(),
    val branding: ChannelBranding = ChannelBranding(),
    val pacing: VideoPacing = VideoPacing.STANDARD,
    /** Free-text brief given to the writer for every film of this channel (topic focus, tone, audience). */
    val instructions: String = "",
    val targetMinutes: Double = 18.0,
    val content: ContentProfile = ContentProfile(),
    val production: ChannelProduction = ChannelProduction(),
) {
    fun watermarkText() = branding.watermark.ifBlank { name }

    /** The brief given to the writer for every film of this channel. Empty parts are left out. */
    fun writerBrief(): String = listOfNotNull(
        category.takeIf { it.isNotBlank() }?.let { "Channel niche: $it." },
        content.subjects.takeIf { it.isNotBlank() }?.let { "Preferred subjects: $it." },
        content.audience.takeIf { it.isNotBlank() }?.let { "Target audience: $it." },
        content.storytelling.takeIf { it.isNotBlank() }?.let { "Storytelling style: $it." },
        content.tone.takeIf { it.isNotBlank() }?.let { "Tone: $it." },
        instructions.takeIf { it.isNotBlank() },
    ).joinToString(" ")
}
