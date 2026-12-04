package studio.unwritten.core.edit

import kotlinx.serialization.Serializable
import studio.unwritten.core.audio.MusicCue
import studio.unwritten.core.audio.SfxCue
import studio.unwritten.core.audio.SfxKind
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.NarrationTrack
import studio.unwritten.core.util.Text

@Serializable
data class SubtitleCue(val index: Int, val startSec: Double, val endSec: Double, val lines: List<String>)

@Serializable
data class EditDecisionList(
    val scenes: ScenePlan,
    val music: List<MusicCue>,
    val sfx: List<SfxCue>,
    val subtitles: List<SubtitleCue>,
    val durationSec: Double,
    val chapterMarks: List<Pair<Double, String>>,
)

object Subtitles {
    /** Splits each timed sentence into ≤2-line cues (≤42 chars/line) timed by character share. */
    fun build(track: NarrationTrack, maxLine: Int = 42): List<SubtitleCue> {
        val out = ArrayList<SubtitleCue>()
        var idx = 1
        for (seg in track.segments) for (s in seg.sentences) {
            val chunks = chunk(s.text, maxLine * 2)
            val total = chunks.sumOf { it.length }.toDouble().coerceAtLeast(1.0)
            var t = s.startSec
            for (ch in chunks) {
                val dur = (s.endSec - s.startSec) * ch.length / total
                val lines = twoLines(ch, maxLine)
                out += SubtitleCue(idx++, t, t + dur, lines)
                t += dur
            }
        }
        // ensure minimum display time without overlapping the next cue
        for (i in out.indices) {
            val c = out[i]
            val next = out.getOrNull(i + 1)?.startSec ?: (c.endSec + 2)
            val minEnd = c.startSec + 1.0
            out[i] = c.copy(endSec = minOf(maxOf(c.endSec, minEnd), next - 0.04).coerceAtLeast(c.startSec + 0.3))
        }
        return out
    }

    private fun chunk(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val parts = ArrayList<String>()
        var rest = text
        while (rest.length > max) {
            val window = rest.substring(0, max)
            val cut = listOf(window.lastIndexOf(", "), window.lastIndexOf("; "), window.lastIndexOf(": "), window.lastIndexOf(" — ")).maxOrNull()?.takeIf { it > max / 3 }?.plus(1)
                ?: window.lastIndexOf(' ').takeIf { it > 0 } ?: max
            parts += rest.substring(0, cut).trim(); rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) parts += rest
        return parts
    }

    private fun twoLines(s: String, max: Int): List<String> {
        if (s.length <= max) return listOf(s)
        val mid = s.length / 2
        var best = -1
        for (i in s.indices) if (s[i] == ' ' && (best < 0 || kotlin.math.abs(i - mid) < kotlin.math.abs(best - mid))) best = i
        return if (best < 0) listOf(s) else listOf(s.substring(0, best).trim(), s.substring(best + 1).trim())
    }

    private fun ts(sec: Double, sep: Char): String {
        val ms = (sec * 1000).toLong(); val h = ms / 3600000; val m = ms / 60000 % 60; val s = ms / 1000 % 60; val r = ms % 1000
        return "%02d:%02d:%02d%c%03d".format(h, m, s, sep, r)
    }

    fun toSrt(cues: List<SubtitleCue>) = cues.joinToString("\n") { "${it.index}\n${ts(it.startSec, ',')} --> ${ts(it.endSec, ',')}\n${it.lines.joinToString("\n")}\n" }
    fun toVtt(cues: List<SubtitleCue>) = "WEBVTT\n\n" + cues.joinToString("\n") { "${ts(it.startSec, '.')} --> ${ts(it.endSec, '.')}\n${it.lines.joinToString("\n")}\n" }
}

/** Music and SFX decisions derived from the story structure and the visual plan. */
object EditDecisions {
    fun build(script: Script, narration: NarrationTrack, plan: ScenePlan, settings: ProductionSettings): EditDecisionList {
        val music = ArrayList<MusicCue>()
        val hook = narration.segment("hook")
        if (hook != null) music += MusicCue(0.0, hook.endSec + 0.6, MusicMood.TENSION, 0.75)
        for (ch in script.chapters) {
            val segs = narration.segments.filter { it.chapterIndex == ch.index && it.segmentId != "hook" }
            if (segs.isEmpty()) continue
            val start = (music.lastOrNull()?.endSec ?: 0.0)
            val end = if (ch == script.chapters.last()) plan.totalSec else segs.last().endSec + 0.6
            val intensity = when (ch.mood) { MusicMood.REVEAL -> 0.9; MusicMood.TENSION -> 0.75; MusicMood.SOMBER -> 0.45; MusicMood.RESOLVE -> 0.6; else -> 0.55 }
            music += MusicCue(start, end, ch.mood, intensity)
        }
        val sfx = ArrayList<SfxCue>()
        var lastSfx = -100.0
        fun add(t: Double, k: SfxKind, g: Double, minGap: Double = 12.0) { if (t - lastSfx >= minGap) { sfx += SfxCue(t, k, g); lastSfx = t } }
        for (s in plan.scenes) {
            when {
                s.format == VisualFormat.TITLE_CARD -> add(s.startSec, SfxKind.WHOOSH, -14.0, 6.0)
                s.transitionIn == TransitionType.ZOOM_THROUGH -> add(s.startSec - 0.3, SfxKind.IMPACT, -13.0)
                s.format == VisualFormat.BIG_NUMBER -> add(s.startSec + 0.2, SfxKind.SHIMMER, -20.0)
                s.format == VisualFormat.DOCUMENT -> add(s.startSec + 0.1, SfxKind.PAPER, -18.0)
                s.transitionIn == TransitionType.GOLD_WIPE -> add(s.startSec, SfxKind.WHOOSH, -16.0)
            }
        }
        script.chapters.filter { it.mood == MusicMood.REVEAL }.forEach { ch ->
            narration.segments.firstOrNull { it.chapterIndex == ch.index }?.let { add(it.startSec - 2.2, SfxKind.RISER, -18.0, 4.0) }
        }
        val marks = buildList {
            add(0.0 to openingLabel(script.language))
            script.chapters.forEach { ch -> narration.segments.firstOrNull { it.chapterIndex == ch.index && it.segmentId != "hook" }?.let { add((it.startSec - 0.5).coerceAtLeast(0.0) to ch.title) } }
        }.distinctBy { it.first }
        return EditDecisionList(plan, if (settings.musicEnabled) music else emptyList(), if (settings.sfxEnabled) sfx.sortedBy { it.timeSec } else emptyList(),
            Subtitles.build(narration), plan.totalSec, marks)
    }

    private fun openingLabel(l: Language) = when (l) { Language.EN -> "Cold open"; Language.ES -> "Apertura"; Language.DE -> "Einstieg" }
}

/** Seconds → "m:ss" / "h:mm:ss" for YouTube chapters. */
fun chapterStamp(sec: Double): String { val s = sec.toLong(); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
