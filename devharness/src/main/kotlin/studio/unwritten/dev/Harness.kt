package studio.unwritten.dev

import kotlinx.coroutines.runBlocking
import studio.unwritten.core.model.*
import studio.unwritten.core.pipeline.*
import studio.unwritten.core.research.OfflineHttpClient
import studio.unwritten.core.research.ResearchConfig
import studio.unwritten.core.users.UserManager
import studio.unwritten.core.util.StudioLog
import studio.unwritten.core.util.newId
import java.io.File

/**
 * Desktop harness: runs the UNWRITTEN STUDIO production pipeline end to end on a Linux host.
 *
 *   run    --topic T --notes notes.txt --fixture fixture.json --out DIR [--minutes 18] [--res 1920x1080] [--fps 30] [--until STAGE]
 *   resume --out DIR --project ID --fixture fixture.json
 */
fun main(args: Array<String>) = runBlocking {
    val a = args.toList()
    if (a.firstOrNull() == "channels") { channelsDemo(a); return@runBlocking }
    fun opt(k: String) = a.indexOf(k).takeIf { it >= 0 }?.let { a.getOrNull(it + 1) }
    val out = File(opt("--out") ?: "run").absoluteFile
    val fixture = File(opt("--fixture") ?: error("--fixture required"))
    val store = ProjectStore(File(out, "projects"))
    val llm = FixtureLlm(fixture)
    val users = UserManager(JsonUserRepository(File(out, "users.json")))
    val admin = users.ensureAdmin("Admin")
    val svc = ProductionServices(
        store = store,
        llm = FixedSlot("fixture-llm", llm),
        tts = FixedSlot("espeak-ng", EspeakTts(File(out, "tmp"))),
        http = OfflineHttpClient,
        researchConfig = ResearchConfig(),
        encoders = FfmpegEncoderFactory(opt("--preset") ?: "veryfast"),
        muxer = FfmpegMuxer(),
        probe = FfmpegProbe(),
        rasterizer = AwtRasterizer(),
        users = users,
        log = StudioLog.Stdout,
    )
    if (a.firstOrNull() == "stills") {
        // Render individual frames of the planned film to PNG for visual inspection.
        val pid = opt("--project")!!
        val edl = store.require(pid, "edl.json", studio.unwritten.core.edit.EditDecisionList.serializer())
        val narr = store.require(pid, "narration.json", studio.unwritten.core.narration.NarrationTrack.serializer())
        val comp = studio.unwritten.core.visual.Compositor(edl.scenes, studio.unwritten.core.visual.RenderContext(studio.unwritten.core.character.CharacterRenderer(), PipelineOrchestrator.voiceEnergyFn(narr)), edl.subtitles, true)
        val times = opt("--times")?.split(',')?.map { it.toDouble() } ?: edl.scenes.scenes.distinctBy { it.format }.map { it.startSec + minOf(it.durationSec * 0.6, 3.5) }
        val dir = File(out, "stills").apply { mkdirs() }
        val r = AwtRasterizer()
        for (t in times) {
            val sc = edl.scenes.scenes.last { it.startSec <= t }
            val px = r.render(1280, 720) { c -> comp.drawFrame(c, t) }
            r.savePng(px, 1280, 720, File(dir, "t%07.2f_%s.png".format(t, sc.format.name.lowercase())))
            println("%.2f %s %s".format(t, sc.format, sc.rationale))
        }
        return@runBlocking
    }
    val projectId = when (a.firstOrNull()) {
        "resume" -> opt("--project") ?: error("--project required")
        else -> {
            val res = (opt("--res") ?: "1920x1080").split('x').map { it.toInt() }
            val p = Project(newId("p_"), opt("--topic") ?: error("--topic required"), admin.id, System.currentTimeMillis(),
                ProductionSettings(language = Language.fromCode(opt("--lang") ?: "en"), targetMinutes = (opt("--minutes") ?: "18").toDouble(),
                    resolution = Resolution(res[0], res[1]), fps = (opt("--fps") ?: "30").toInt(), voiceId = "espeak:en-us", voiceSpeed = 0.95,
                    userNotes = opt("--notes")?.let { File(it).readText() } ?: "", allowNetworkResearch = true))
            store.saveProject(p); p.id
        }
    }
    println("PROJECT $projectId  (LLM: ${llm.info.engine}${if (llm.info.isTestDouble) " — TEST DOUBLE" else ""})")
    val t0 = System.currentTimeMillis()
    val until = opt("--until")?.let { Stage.valueOf(it) }
    val orchestrator = PipelineOrchestrator(svc) { e ->
        val ts = "%6.0fs".format((System.currentTimeMillis() - t0) / 1000.0)
        when (e) {
            is PipelineEvent.StageStarted -> println("$ts ▶ ${e.stage}")
            is PipelineEvent.Progress -> if (!e.message.contains("frame") || e.message.endsWith("0/") || e.message.contains("committed")) println("$ts   · ${e.message}")
            is PipelineEvent.StageDone -> println("$ts ✔ ${e.stage}: ${e.summary}")
            is PipelineEvent.Paused -> println("$ts ⏸ ${e.stage}: ${e.reason}")
            is PipelineEvent.Failed -> println("$ts ✖ ${e.error.code} ${e.error.stage}: ${e.error.message}\n${e.error.technical.take(1500)}")
            is PipelineEvent.Completed -> println("$ts ★ COMPLETED ${e.output}")
        }
    }
    if (until != null) {
        // Mark stages after `until` as skipped for a partial run, then restore them.
        val p = store.loadProject(projectId)!!
        store.saveProject(p.copy(stages = p.stages.map { if (it.stage.ordinal > until.ordinal && it.status != StageStatus.DONE) it.copy(status = StageStatus.SKIPPED) else it }))
        orchestrator.run(projectId)
        val q = store.loadProject(projectId)!!
        store.saveProject(q.copy(status = ProjectStatus.PAUSED, stages = q.stages.map { if (it.status == StageStatus.SKIPPED) it.copy(status = StageStatus.PENDING) else it }))
    } else orchestrator.run(projectId)
    if (llm.missing.isNotEmpty()) println("Fixture missing tasks: ${llm.missing.distinct()}")
    println("Total wall time: %.1f min".format((System.currentTimeMillis() - t0) / 60000.0))
}
