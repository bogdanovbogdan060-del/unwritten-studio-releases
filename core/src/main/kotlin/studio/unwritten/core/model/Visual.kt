package studio.unwritten.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class VisualFormat {
    TITLE_CARD, KINETIC_TEXT, BIG_NUMBER, BAR_CHART, LINE_CHART, TIMELINE, MAP, DOCUMENT,
    QUOTE, NETWORK, COMPARISON, CHARACTER, ILLUSTRATION, BROLL, BULLETS,
}

@Serializable
enum class CameraMove { STATIC, PUSH_IN, PULL_OUT, PAN_LEFT, PAN_RIGHT, DRIFT_UP, DRIFT_DOWN }

@Serializable
enum class TransitionType { CUT, CROSSFADE, DIP_TO_BLACK, GOLD_WIPE, PUSH_LEFT, ZOOM_THROUGH }

@Serializable
enum class CharacterPose { STANDING, POINTING, ARMS_CROSSED, PRESENTING, THINKING }

@Serializable
enum class CharacterExpression { NEUTRAL, SKEPTICAL, SERIOUS, SURPRISED, KNOWING }

@Serializable
enum class CharacterFraming { FULL_BODY, MEDIUM, CLOSE }

@Serializable
enum class BrollKind { SKYLINE_NIGHT, TICKER_TAPE, DATA_GRID, TRADING_FLOOR_LIGHTS, PAPER_STORM, BOARDROOM }

/** The content a scene shows. Each variant only carries data the renderer actually needs. */
@Serializable
sealed class SceneSpec {
    @Serializable @SerialName("title")
    data class Title(val kicker: String, val title: String) : SceneSpec()

    @Serializable @SerialName("kinetic")
    data class Kinetic(val text: String, val emphasis: List<String> = emptyList()) : SceneSpec()

    @Serializable @SerialName("number")
    data class BigNumber(val value: Double, val prefix: String, val suffix: String, val decimals: Int, val label: String, val sourceLabel: String) : SceneSpec()

    @Serializable @SerialName("bars")
    data class Bars(val title: String, val unit: String, val points: List<DataPoint>, val highlightIndex: Int = -1, val sourceLabel: String) : SceneSpec()

    @Serializable @SerialName("line")
    data class Line(val title: String, val unit: String, val points: List<DataPoint>, val sourceLabel: String) : SceneSpec()

    @Serializable @SerialName("timeline")
    data class Timeline(val events: List<TimelineEvent>, val focusIndex: Int) : SceneSpec()

    @Serializable @SerialName("map")
    data class MapScene(val places: List<String>, val title: String) : SceneSpec()

    @Serializable @SerialName("document")
    data class Document(val header: String, val lines: List<String>, val highlight: String, val stamp: String, val sourceLabel: String) : SceneSpec()

    @Serializable @SerialName("quote")
    data class Quote(val text: String, val attribution: String) : SceneSpec()

    @Serializable @SerialName("network")
    data class Network(val center: String, val nodes: List<String>, val title: String) : SceneSpec()

    @Serializable @SerialName("compare")
    data class Comparison(val leftTitle: String, val leftValue: String, val rightTitle: String, val rightValue: String, val caption: String) : SceneSpec()

    @Serializable @SerialName("character")
    data class Character(
        val pose: CharacterPose, val expression: CharacterExpression, val framing: CharacterFraming,
        val caption: String, val sidePanel: String = "",
    ) : SceneSpec()

    /** A raster asset (AI-generated still or user-licensed image). Rendered with motion; never labeled as video. */
    @Serializable @SerialName("image")
    data class Illustration(val assetPath: String, val caption: String, val isGeneratedVideo: Boolean = false) : SceneSpec()

    @Serializable @SerialName("broll")
    data class Broll(val kind: BrollKind, val caption: String) : SceneSpec()

    @Serializable @SerialName("bullets")
    data class Bullets(val title: String, val items: List<String>) : SceneSpec()
}

@Serializable
data class Scene(
    val id: String,
    val segmentId: String,
    val chapterIndex: Int,
    val startSec: Double,
    val durationSec: Double,
    val format: VisualFormat,
    val spec: SceneSpec,
    val camera: CameraMove,
    val transitionIn: TransitionType,
    val rationale: String,
) {
    val endSec get() = startSec + durationSec
}

@Serializable
data class ScenePlan(val scenes: List<Scene>, val totalSec: Double)
