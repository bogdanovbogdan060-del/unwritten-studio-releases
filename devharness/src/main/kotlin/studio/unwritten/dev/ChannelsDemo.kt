package studio.unwritten.dev

import kotlinx.coroutines.runBlocking
import studio.unwritten.core.channels.*
import studio.unwritten.core.edit.EditDecisionList
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.ChannelVoice
import studio.unwritten.core.narration.LanguageVoice
import studio.unwritten.core.narration.NarrationTrack
import studio.unwritten.core.pipeline.*
import studio.unwritten.core.research.OfflineHttpClient
import studio.unwritten.core.research.ResearchConfig
import studio.unwritten.core.users.UserManager
import studio.unwritten.core.util.StudioLog
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/** ImageIO-based image processing for the harness (the app uses Android Bitmap). */
class HarnessImages : ImageProcessor {
    override fun inspect(file: File) = runCatching { ImageIO.read(file) }.getOrNull()?.let { ImageInfo(it.width, it.height, transparent(it)) }
    override fun makeWorkingCopy(original: File, out: File, maxDim: Int): ImageInfo {
        val src = ImageIO.read(original) ?: throw ChannelException("not an image")
        val k = minOf(1.0, maxDim.toDouble() / maxOf(src.width, src.height))
        val w = (src.width * k).toInt().coerceAtLeast(1); val h = (src.height * k).toInt().coerceAtLeast(1)
        val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        dst.createGraphics().apply { setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC); drawImage(src, 0, 0, w, h, null); dispose() }
        out.parentFile.mkdirs(); ImageIO.write(dst, "png", out)
        return ImageInfo(w, h, transparent(dst))
    }
    private fun transparent(i: BufferedImage): Boolean {
        if (!i.colorModel.hasAlpha()) return false
        for (y in 0 until i.height step 4) for (x in 0 until i.width step 4) if ((i.getRGB(x, y) ushr 24) < 250) return true
        return false
    }
}

/**
 * Two-channel separation run: creates two channels with different voice, speed, character, logo,
 * branding, pacing and instructions, produces one real MP4 per channel through the normal pipeline,
 * then checks from the outputs (project files, narration, edit list and frames decoded from the MP4)
 * that each video used only its own channel's setup.
 *
 *   channels --out DIR --fixture fixture.json --notes notes.txt [--res 640x360] [--fps 24]
 *
 * The language model is the fixture test double (same story for both channels); everything after the
 * script (TTS, planning, rendering, encoding, QC) is real.
 */
fun channelsDemo(a: List<String>) = runBlocking {
    fun opt(k: String) = a.indexOf(k).takeIf { it >= 0 }?.let { a.getOrNull(it + 1) }
    val out = File(opt("--out") ?: "channels-run").absoluteFile.apply { mkdirs() }
    val fixture = File(opt("--fixture") ?: error("--fixture required"))
    val notes = opt("--notes")?.let { File(it).readText() } ?: ""
    val res = (opt("--res") ?: "640x360").split('x').map { it.toInt() }
    val fps = (opt("--fps") ?: "24").toInt()
    val store = ProjectStore(File(out, "projects"))
    val channels = ChannelStore(File(out, "channels"), HarnessImages())
    val users = UserManager(JsonUserRepository(File(out, "users.json")))
    val admin = users.ensureAdmin("Admin")
    val assets = File(out, "inputs").apply { mkdirs() }

    // ---- Channel A: built-in presenter, calm pacing, male US voice at 0.95, no logo
    val a1 = channels.create("History Files") {
        it.copy(description = "Long-form corporate history", language = Language.EN, pacing = VideoPacing.CALM,
            instructions = "CHANNEL-A-BRIEF: slow, archival storytelling for history enthusiasts.",
            voice = ChannelVoice().with(Language.EN, LanguageVoice("espeak:en-us+m3", 0.95)),
            branding = ChannelBranding(watermark = "HISTORY FILES", kicker = "A History Files documentary"),
            character = ChannelCharacter(mode = CharacterMode.BUILTIN, presence = CharacterPresence.BALANCED))
    }
    // ---- Channel B: uploaded character + logo, fast pacing, female UK voice at 1.25
    val b1 = channels.create("Tech Explained") {
        it.copy(description = "Fast explainers", language = Language.EN, pacing = VideoPacing.FAST,
            instructions = "CHANNEL-B-BRIEF: punchy explainers for a young tech audience.",
            voice = ChannelVoice().with(Language.EN, LanguageVoice("espeak:en-gb+f3", 1.25)),
            branding = ChannelBranding(watermark = "TECH EXPLAINED", kicker = "", showLogo = true),
            character = ChannelCharacter(mode = CharacterMode.REFERENCE_IMAGE, name = "Byte", presence = CharacterPresence.FREQUENT))
    }
    val charPng = File(assets, "byte_character.png").also { ImageIO.write(characterImage(), "png", it) }
    val logoPng = File(assets, "tech_logo.png").also { ImageIO.write(logoImage(), "png", it) }
    charPng.inputStream().use { channels.addCharacterReference(b1.id, it, charPng.name, ReferenceView.PRIMARY) }
    logoPng.inputStream().use { channels.setLogo(b1.id, it, logoPng.name) }
    channels.update(b1.id) { it.copy(character = it.character.copy(mode = CharacterMode.REFERENCE_IMAGE)) }

    val results = LinkedHashMap<String, Pair<Project, FixtureLlm>>()
    for (ch in listOf(channels.require(a1.id), channels.require(b1.id))) {
        val llm = FixtureLlm(fixture)
        val svc = ProductionServices(
            store = store, llm = FixedSlot("fixture-llm", llm), tts = FixedSlot("espeak-ng", EspeakTts(File(out, "tmp"))),
            http = OfflineHttpClient, researchConfig = ResearchConfig(), encoders = FfmpegEncoderFactory(opt("--preset") ?: "ultrafast"),
            muxer = FfmpegMuxer(), probe = FfmpegProbe(), rasterizer = AwtRasterizer(), users = users, log = StudioLog.Stdout,
        )
        // The script word budget is minutes × words-per-minute at the channel's speed. The fixture model returns
        // fixed-length chapters, so each channel's length is set to ask for the same number of words.
        val speed = ch.voice.forLanguage(Language.EN).speed
        val base = ProductionSettings(resolution = Resolution(res[0], res[1]), fps = fps, userNotes = notes, allowNetworkResearch = true, targetMinutes = 18.0 * 0.95 / speed)
        val p = ProjectFactory.create(store, channels, ch.id, "Enron: the smartest guys in the room", admin.id, Language.EN, base)
        println("CHANNEL ${ch.name} -> PROJECT ${p.id}")
        val t0 = System.currentTimeMillis()
        val done = PipelineOrchestrator(svc) { e ->
            when (e) {
                is PipelineEvent.StageDone -> println("  [%s] %5.0fs ✔ %s: %s".format(ch.name, (System.currentTimeMillis() - t0) / 1000.0, e.stage, e.summary.take(160)))
                is PipelineEvent.Failed -> println("  [${ch.name}] ✖ ${e.error.code} ${e.error.stage}: ${e.error.message}")
                else -> {}
            }
        }.run(p.id)
        results[ch.id] = done to llm
    }

    // ---- Verification from the produced files
    val report = StringBuilder("# Two-channel separation report\n\n")
    var failures = 0
    fun check(ok: Boolean, what: String) { report.append(if (ok) "- PASS " else "- FAIL ").append(what).append('\n'); if (!ok) failures++ }
    val chA = channels.require(a1.id); val chB = channels.require(b1.id)
    val rows = ArrayList<String>()
    for ((cid, pair) in results) {
        val (p, llm) = pair
        val ch = channels.require(cid); val other = if (cid == chA.id) chB else chA
        report.append("\n## ${ch.name} (${p.id})\n")
        check(p.status == ProjectStatus.COMPLETED, "production completed (status ${p.status})")
        val mp4 = store.file(p.id, "final.mp4")
        check(mp4.isFile && mp4.length() > 100_000, "final.mp4 exists (${mp4.length() / 1024} KB)")
        check(p.settings.channelId == ch.id && p.settings.channelName == ch.name, "project tagged with its own channel id")
        val nar = store.load(p.id, "narration.json", NarrationTrack.serializer())
        val voice = ch.voice.forLanguage(Language.EN)
        check(nar?.voiceId == voice.voiceId && p.settings.voiceSpeed == voice.speed, "narrated with ${voice.voiceId} at ${voice.speed}× (narration.json: ${nar?.voiceId}, ${"%.0f".format(nar?.measuredWordsPerMinute ?: 0.0)} wpm)")
        // Research prompts are channel-neutral by design (facts must not depend on a channel's tone);
        // every writing prompt (story, hooks, outline, chapters, review, packaging) must carry the channel brief.
        val writer = llm.systemPrompts.filter { it.second.contains("head writer of") }
        val research = llm.systemPrompts.filterNot { it.second.contains("head writer of") }
        check(writer.size >= 10 && writer.all { it.second.contains(ch.instructions) } && writer.none { it.second.contains(other.instructions) },
            "all ${writer.size} writer prompts carry this channel's brief and none carry the other's")
        check(writer.all { it.second.contains("head writer of ${ch.name}") }, "writer prompts name this channel")
        check(research.none { it.second.contains(ch.instructions) || it.second.contains(other.instructions) }, "${research.size} research prompts stay channel-neutral")
        val edl = store.load(p.id, "edl.json", EditDecisionList.serializer())
        if (edl == null) { check(false, "edit decision list exists"); continue }
        val scenes = edl.scenes.scenes
        val presenter = scenes.filter { it.format == VisualFormat.CHARACTER }
        val avg = scenes.sumOf { it.durationSec } / scenes.size
        val presenterShare = presenter.sumOf { it.durationSec } / scenes.sumOf { it.durationSec }
        rows += "${ch.name}: ${scenes.size} scenes, mean %.2f s, presenter %d scenes (%.1f%% of time), wpm %.0f".format(avg, presenter.size, presenterShare * 100, nar?.measuredWordsPerMinute ?: 0.0)
        check(presenter.isNotEmpty(), "has presenter scenes (${presenter.size})")
        // Frames decoded from the real MP4 at presenter moments and at plain moments
        val frames = File(out, "frames/${ch.name.replace(' ', '_')}").apply { mkdirs() }
        val magentaHits = presenter.take(4).mapIndexed { i, sc ->
            val f = File(frames, "presenter_$i.png"); ffmpegFrame(mp4, sc.startSec + minOf(1.5, sc.durationSec / 2), f)
            countHue(ImageIO.read(f), magenta = true)
        }
        // The logo sits in the top-right corner at reduced opacity; look for its hue there.
        val plainHits = scenes.filter { it.format != VisualFormat.CHARACTER }.take(4).mapIndexed { i, sc ->
            val f = File(frames, "scene_$i.png"); ffmpegFrame(mp4, sc.startSec + minOf(1.5, sc.durationSec / 2), f)
            val img = ImageIO.read(f)
            countHue(img.getSubimage(img.width / 2, 0, img.width / 2, img.height / 4), magenta = false)
        }
        // Short excerpt for viewing (the full film is far too large to keep as a CI artifact).
        File(out, "excerpts").mkdirs()
        ffmpegExcerpt(mp4, presenter.first().startSec, File(out, "excerpts/${ch.name.replace(' ', '_')}.mp4"))
        if (cid == chB.id) {
            check(magentaHits.all { it > 400 }, "uploaded character visible in every sampled presenter frame (pixels of its colour: $magentaHits)")
            check(plainHits.all { it > 20 }, "channel logo visible in sampled frames (logo-colour pixels: $plainHits)")
        } else {
            check(magentaHits.all { it < 20 }, "other channel's character absent from presenter frames (pixels: $magentaHits)")
            check(plainHits.all { it < 20 }, "other channel's logo absent (pixels: $plainHits)")
        }
        val snap = store.file(p.id, "channel_snapshot.json")
        check(snap.isFile && snap.readText().contains(ch.id), "channel snapshot stored with the project")
    }
    // Cross-channel differences that must exist
    val pa = results.getValue(chA.id).first; val pb = results.getValue(chB.id).first
    val na = store.load(pa.id, "narration.json", NarrationTrack.serializer()); val nb = store.load(pb.id, "narration.json", NarrationTrack.serializer())
    report.append("\n## Cross-channel\n")
    check(na != null && nb != null && nb.measuredWordsPerMinute > na.measuredWordsPerMinute * 1.15, "faster channel speed gives measurably faster speech (${"%.0f".format(na?.measuredWordsPerMinute ?: 0.0)} vs ${"%.0f".format(nb?.measuredWordsPerMinute ?: 0.0)} wpm)")
    // Deleting channel A leaves both projects intact
    channels.delete(chA.id, confirmedByUser = true)
    check(store.loadProject(pa.id) != null && store.file(pa.id, "final.mp4").isFile && channels.get(chB.id) != null, "deleting channel A keeps its project/video and channel B")
    report.append("\n## Summary\n").append(rows.joinToString("\n") { "- $it" }).append("\n\nLanguage model: fixture test double (identical story for both channels).\n")
    File(out, "channels_report.md").writeText(report.toString())
    println(report)
    println(if (failures == 0) "ALL CHANNEL CHECKS PASSED" else "$failures CHANNEL CHECK(S) FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

private const val CHAR_COLOR = 0xD81B8C
private const val LOGO_COLOR = 0x00C8D7

private fun characterImage(): BufferedImage {
    val img = BufferedImage(600, 900, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.color = Color(CHAR_COLOR); g.fillRoundRect(150, 330, 300, 540, 120, 120)       // body
    g.fillOval(190, 60, 220, 240)                                                       // head
    g.color = Color.WHITE; g.fillOval(240, 140, 40, 40); g.fillOval(320, 140, 40, 40)    // eyes
    g.color = Color(0x2A0A1E); g.stroke = BasicStroke(10f); g.drawArc(250, 190, 100, 60, 200, 140)
    g.dispose(); return img
}

private fun logoImage(): BufferedImage {
    val img = BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.color = Color(LOGO_COLOR); g.fillOval(8, 8, 240, 240)
    g.color = Color.WHITE; g.font = g.font.deriveFont(java.awt.Font.BOLD, 120f); g.drawString("T", 92, 170)
    g.dispose(); return img
}

private fun ffmpegFrame(mp4: File, t: Double, out: File) {
    val p = ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-ss", "%.3f".format(t), "-i", mp4.absolutePath, "-frames:v", "1", out.absolutePath).redirectErrorStream(true).start()
    val log = p.inputStream.bufferedReader().readText()
    check(p.waitFor() == 0 && out.isFile) { "ffmpeg frame extraction failed: $log" }
}

/**
 * Pixels of a clearly magenta (uploaded character) or cyan (logo) hue. The film's own palette (ink, gold,
 * ivory, muted blues of charts) contains neither, and blending/compression keeps the hue.
 */
private fun countHue(img: BufferedImage, magenta: Boolean): Int {
    var n = 0
    for (y in 0 until img.height) for (x in 0 until img.width) {
        val c = img.getRGB(x, y); val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
        if (magenta) { if (r > g + 70 && b > g + 30 && r > 90) n++ }
        else if (g > r + 45 && b > r + 45 && abs(g - b) < 45) n++
    }
    return n
}

private fun ffmpegExcerpt(mp4: File, from: Double, out: File) {
    val p = ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-ss", "%.3f".format(maxOf(0.0, from - 5)), "-i", mp4.absolutePath, "-t", "40",
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-c:a", "aac", "-b:a", "128k", out.absolutePath).redirectErrorStream(true).start()
    val log = p.inputStream.bufferedReader().readText()
    check(p.waitFor() == 0) { "ffmpeg excerpt failed: $log" }
}
