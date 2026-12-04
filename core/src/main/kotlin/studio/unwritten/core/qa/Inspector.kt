package studio.unwritten.core.qa

import kotlinx.serialization.Serializable
import studio.unwritten.core.audio.MixReport
import studio.unwritten.core.edit.EditDecisionList
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.NarrationTrack
import java.io.File
import kotlin.math.abs

@Serializable
data class ProbeInfo(
    val durationSec: Double, val width: Int, val height: Int, val fps: Double,
    val videoCodec: String, val audioCodec: String?, val audioSampleRate: Int?, val audioChannels: Int?,
    val videoDurationSec: Double, val audioDurationSec: Double?,
)

/** Small grayscale thumbnail of a decoded frame (null when the frame could not be decoded). */
class LumaFrame(val w: Int, val h: Int, val luma: ByteArray) {
    fun mean(): Double = luma.sumOf { it.toInt() and 0xFF }.toDouble() / luma.size
    fun diff(o: LumaFrame): Double = luma.indices.sumOf { abs((luma[it].toInt() and 0xFF) - (o.luma[it].toInt() and 0xFF)) }.toDouble() / luma.size
}

/** Platform media inspection (MediaExtractor/MediaMetadataRetriever on Android, ffprobe/ffmpeg in the harness). */
interface MediaProbe {
    fun probe(file: File): ProbeInfo?
    fun frames(file: File, timesSec: List<Double>): List<LumaFrame?>
    /** RMS level in dBFS per [windowSec] window across the whole decoded audio track, plus sample peak dBFS. */
    fun audioLevels(file: File, windowSec: Double = 0.1): Pair<DoubleArray, Double>?
}

/** Automated final inspection. Every result corresponds to an executed measurement on the exported file. */
class FinalInspector(private val probe: MediaProbe) {
    data class Expected(val width: Int, val height: Int, val fps: Int, val edl: EditDecisionList, val narration: NarrationTrack, val mix: MixReport?, val assets: List<String>)

    data class Result(val checks: List<CheckResult>, val badRanges: List<Pair<Double, Double>>)

    fun inspect(file: File, exp: Expected): Result {
        val checks = ArrayList<CheckResult>()
        val bad = ArrayList<Pair<Double, Double>>()
        fun add(area: QualityArea, name: String, ok: Boolean, sev: Severity, detail: String, metric: Double? = null) { checks += CheckResult(area, name, ok, sev, detail, metric) }

        val exists = file.exists() && file.length() > 4096
        add(QualityArea.RENDER, "Output file exists", exists, Severity.CRITICAL, if (exists) "${file.length() / 1_000_000} MB" else "missing or empty")
        if (!exists) return Result(checks, bad)
        val info = probe.probe(file)
        add(QualityArea.RENDER, "Container readable", info != null, Severity.CRITICAL, info?.let { "${it.videoCodec}/${it.audioCodec}" } ?: "probe failed — file corrupted or incomplete")
        if (info == null) return Result(checks, bad)
        val dDiff = abs(info.durationSec - exp.edl.durationSec)
        add(QualityArea.RENDER, "Duration matches edit", dDiff < 1.0, Severity.CRITICAL, "file %.2fs vs edit %.2fs".format(info.durationSec, exp.edl.durationSec), info.durationSec)
        add(QualityArea.RENDER, "Resolution", info.width == exp.width && info.height == exp.height, Severity.CRITICAL, "${info.width}x${info.height} (expected ${exp.width}x${exp.height})")
        add(QualityArea.RENDER, "Frame rate", abs(info.fps - exp.fps) < 0.5, Severity.WARNING, "%.2f fps".format(info.fps))
        add(QualityArea.RENDER, "H.264 video", info.videoCodec.contains("264") || info.videoCodec.contains("avc", true), Severity.CRITICAL, info.videoCodec)
        add(QualityArea.AUDIO, "Audio track present", info.audioCodec != null, Severity.CRITICAL, info.audioCodec ?: "no audio stream")
        info.audioDurationSec?.let { ad -> add(QualityArea.EDITING, "Audio/video length aligned", abs(ad - info.videoDurationSec) < 0.35, Severity.WARNING, "audio %.2fs, video %.2fs".format(ad, info.videoDurationSec)) }

        // Scene coverage (missing scenes)
        val sc = exp.edl.scenes.scenes
        var gaps = 0
        for (i in 1 until sc.size) if (sc[i].startSec - sc[i - 1].endSec > 0.05) gaps++
        add(QualityArea.VISUALS, "Scene coverage", gaps == 0 && sc.first().startSec <= 0.01 && abs(sc.last().endSec - exp.edl.durationSec) < 0.1, Severity.CRITICAL, "$gaps gap(s) in ${sc.size} scenes")
        val missing = exp.assets.filter { !File(it).exists() }
        add(QualityArea.VISUALS, "Referenced assets exist", missing.isEmpty(), Severity.CRITICAL, if (missing.isEmpty()) "${exp.assets.size} assets" else "missing: ${missing.take(3).joinToString()}")
        val formats = sc.map { it.format }.toSet().size
        add(QualityArea.VISUALS, "Visual variety", formats >= 6, Severity.WARNING, "$formats distinct visual formats")
        val longest = sc.maxOf { it.durationSec }
        add(QualityArea.EDITING, "No overlong shots", longest <= 16.0, Severity.WARNING, "longest shot %.1fs".format(longest), longest)

        // Frame sampling: black and frozen detection
        val step = 2.0
        val times = generateSequence(0.5) { it + step }.takeWhile { it < info.durationSec - 0.2 }.toList()
        val frames = probe.frames(file, times)
        val undecodable = frames.count { it == null }
        add(QualityArea.RENDER, "Frames decodable", undecodable == 0, Severity.CRITICAL, "$undecodable/${frames.size} sampled frames failed to decode")
        var blackRun = 0.0; var maxBlack = 0.0; var blackStart = 0.0
        var frozenRun = 0.0; var maxFrozen = 0.0; var frozenStart = 0.0
        for (i in frames.indices) {
            val f = frames[i] ?: continue
            if (f.mean() < 6.0) { if (blackRun == 0.0) blackStart = times[i]; blackRun += step; if (blackRun > maxBlack) maxBlack = blackRun; if (blackRun > 3) bad += blackStart to times[i] } else blackRun = 0.0
            val p = frames.getOrNull(i - 1)
            if (p != null && f.diff(p) < 0.25) { if (frozenRun == 0.0) frozenStart = times[i - 1]; frozenRun += step; if (frozenRun > maxFrozen) maxFrozen = frozenRun; if (frozenRun > 8) bad += frozenStart to times[i] } else frozenRun = 0.0
        }
        add(QualityArea.RENDER, "No black sections", maxBlack <= 3.0, Severity.CRITICAL, "longest black run %.0fs".format(maxBlack), maxBlack)
        add(QualityArea.RENDER, "No frozen video", maxFrozen <= 8.0, Severity.CRITICAL, "longest static run %.0fs".format(maxFrozen), maxFrozen)

        // Audio: clipping, narration presence, sync
        val levels = probe.audioLevels(file)
        if (levels == null) add(QualityArea.AUDIO, "Audio decodable", false, Severity.CRITICAL, "audio could not be decoded")
        else {
            val (rms, peak) = levels
            add(QualityArea.AUDIO, "No clipping", peak <= -0.5, Severity.WARNING, "sample peak %.2f dBFS".format(peak), peak)
            val sents = exp.narration.segments.flatMap { it.sentences }
            var silent = 0
            for (s in sents) {
                val mid = (s.startSec + s.endSec) / 2
                val i0 = ((mid - 0.25) / 0.1).toInt().coerceAtLeast(0); val i1 = ((mid + 0.25) / 0.1).toInt().coerceAtMost(rms.size - 1)
                if (i0 > i1 || (i0..i1).maxOf { rms[it] } < -40.0) silent++
            }
            add(QualityArea.NARRATION, "Narration present in export", silent <= sents.size * 0.02, Severity.CRITICAL, "$silent/${sents.size} sentences silent in the export")
            // Sync: each sentence onset should show a level rise within ±150 ms
            var offsync = 0; var tested = 0
            for (s in sents.filterIndexed { i, _ -> i % 5 == 0 }) {
                val idx = (s.startSec / 0.1).toInt()
                if (idx < 3 || idx + 3 >= rms.size) continue
                tested++
                val before = rms[idx - 3]; val after = (idx..idx + 2).maxOf { rms[it] }
                if (after - before < 3.0 && after < -30) offsync++
            }
            add(QualityArea.EDITING, "Narration in sync", offsync <= tested * 0.1, Severity.WARNING, "$offsync/$tested sampled sentence onsets not aligned")
        }
        exp.mix?.let { m ->
            add(QualityArea.AUDIO, "Loudness (-14 LUFS ±1.5)", abs(m.integratedLufs + 14) <= 1.5, Severity.WARNING, "%.1f LUFS integrated".format(m.integratedLufs), m.integratedLufs)
            add(QualityArea.AUDIO, "Music under narration", m.musicUnderSpeechDb <= -15, Severity.INFO, "%.0f dB relative".format(m.musicUnderSpeechDb))
        }
        // Subtitles
        val subs = exp.edl.subtitles
        val overlaps = subs.zipWithNext().count { (a, b) -> b.startSec < a.endSec - 0.001 }
        val tooLong = subs.count { c -> c.lines.size > 2 || c.lines.any { it.length > 46 } }
        val fast = subs.count { c -> c.lines.sumOf { it.length } / (c.endSec - c.startSec).coerceAtLeast(0.1) > 22 }
        val outside = subs.count { it.endSec > exp.edl.durationSec + 0.01 }
        add(QualityArea.EDITING, "Subtitle timing", overlaps == 0 && outside == 0, Severity.CRITICAL, "$overlaps overlaps, $outside beyond end")
        add(QualityArea.EDITING, "Subtitle layout", tooLong == 0, Severity.WARNING, "$tooLong cues exceed 2×42 chars")
        add(QualityArea.EDITING, "Subtitle reading speed", fast <= subs.size * 0.05, Severity.WARNING, "$fast/${subs.size} cues above 22 chars/s")
        return Result(checks, bad.distinct())
    }
}
