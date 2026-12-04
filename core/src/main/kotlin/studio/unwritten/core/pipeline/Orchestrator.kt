package studio.unwritten.core.pipeline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import studio.unwritten.core.audio.MixPlan
import studio.unwritten.core.audio.MixReport
import studio.unwritten.core.audio.Mixer
import studio.unwritten.core.character.CharacterRenderer
import studio.unwritten.core.character.CharacterSpec
import studio.unwritten.core.edit.EditDecisionList
import studio.unwritten.core.edit.EditDecisions
import studio.unwritten.core.edit.Subtitles
import studio.unwritten.core.llm.*
import studio.unwritten.core.metadata.PackagingDraft
import studio.unwritten.core.metadata.PackagingEngine
import studio.unwritten.core.metadata.VideoMetadata
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.NarrationBuilder
import studio.unwritten.core.narration.NarrationTrack
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.qa.FinalInspector
import studio.unwritten.core.qa.MediaProbe
import studio.unwritten.core.render.*
import studio.unwritten.core.research.*
import studio.unwritten.core.story.*
import studio.unwritten.core.thumbnail.Rasterizer
import studio.unwritten.core.thumbnail.ThumbnailEngine
import studio.unwritten.core.thumbnail.ThumbnailVariant
import studio.unwritten.core.users.QuotaDecision
import studio.unwritten.core.users.UserManager
import studio.unwritten.core.util.StudioJson
import studio.unwritten.core.util.StudioLog
import studio.unwritten.core.util.sha256Hex
import studio.unwritten.core.visual.Compositor
import studio.unwritten.core.visual.RenderContext
import studio.unwritten.core.visual.ScenePlanner
import java.io.File

/** Optional on-device image model (e.g. Stable Diffusion via ONNX Runtime). Produces still images only. */
interface ImageGenerator {
    val name: String
    suspend fun generate(prompt: String, width: Int, height: Int, seed: Long, out: File): File
}

/** Copies finished deliverables to a user-visible location (MediaStore on Android). */
interface Exporter { fun export(project: Project, files: List<File>): List<String> }

sealed class PipelineEvent {
    data class StageStarted(val projectId: String, val stage: Stage) : PipelineEvent()
    data class Progress(val projectId: String, val stage: Stage, val message: String) : PipelineEvent()
    data class StageDone(val projectId: String, val stage: Stage, val summary: String) : PipelineEvent()
    data class Paused(val projectId: String, val stage: Stage, val code: String, val reason: String) : PipelineEvent()
    data class Failed(val projectId: String, val error: ProductionError) : PipelineEvent()
    data class Completed(val projectId: String, val output: String, val report: QualityReport) : PipelineEvent()
}

class ProductionServices(
    val store: ProjectStore,
    val llm: ModelSlot<LlmEngine>,
    val tts: ModelSlot<TtsEngine>,
    val http: HttpClient,
    val researchConfig: ResearchConfig,
    val encoders: EncoderFactory,
    val muxer: Muxer,
    val probe: MediaProbe,
    val rasterizer: Rasterizer,
    val governor: ResourceGovernor = UnlimitedGovernor,
    val policy: ResourcePolicy = ResourcePolicy(),
    val characterSpec: () -> CharacterSpec = { CharacterSpec() },
    val pronunciation: (Language) -> Map<String, String> = { emptyMap() },
    val users: UserManager? = null,
    val imageGenerator: ImageGenerator? = null,
    val exporter: Exporter? = null,
    val providers: List<SourceProvider> = ResearchEngine.defaultProviders(),
    val log: StudioLog = StudioLog.Stdout,
    val pauseCheckIntervalMs: Long = 30_000,
    val maxPauseMs: Long = 4 * 3600_000L,
)

/**
 * Runs the full production pipeline for one project. Each stage reads its inputs from and writes its
 * outputs to the [ProjectStore]; completed stages are recorded, so a restarted process resumes at the
 * first unfinished stage. Heavy models are loaded sequentially and released between phases.
 */
class PipelineOrchestrator(private val svc: ProductionServices, private val emit: (PipelineEvent) -> Unit = {}) {
    private val store get() = svc.store

    suspend fun run(projectId: String): Project {
        var p = store.loadProject(projectId) ?: error("Unknown project $projectId")
        if (p.status == ProjectStatus.COMPLETED) return p
        if (p.stages.all { it.status == StageStatus.PENDING }) {
            svc.users?.let { um ->
                when (val q = um.check(p.ownerUserId)) {
                    is QuotaDecision.Denied -> return fail(p, ProductionError(ErrorCodes.QUOTA_EXCEEDED, null, "Monthly quota reached (${q.used}/${q.quota} videos). An administrator can raise it.", false))
                    is QuotaDecision.Allowed -> um.record(p.ownerUserId, p.id, UsageKind.VIDEO_STARTED)
                }
            }
        }
        p = p.copy(status = ProjectStatus.RUNNING); store.saveProject(p)
        val started = System.currentTimeMillis()
        try {
            for (stage in Stage.entries) {
                val rec = p.record(stage)
                if (rec.status == StageStatus.DONE || rec.status == StageStatus.SKIPPED) continue
                p = runStage(p, stage)
            }
            p = p.copy(status = ProjectStatus.COMPLETED); store.saveProject(p)
            svc.users?.record(p.ownerUserId, p.id, UsageKind.VIDEO_COMPLETED)
            svc.users?.record(p.ownerUserId, p.id, UsageKind.COMPUTE_SECONDS, (System.currentTimeMillis() - started) / 1000.0)
            val report = store.load(p.id, "quality.json", QualityReport.serializer()) ?: QualityReport(emptyList(), System.currentTimeMillis())
            emit(PipelineEvent.Completed(p.id, p.outputPath ?: "", report))
            return p
        } catch (e: CancellationException) {
            // A user cancel has already stored CANCELLED; only an interruption (pause, process stop) means PAUSED.
            val stored = runCatching { store.loadProject(p.id) }.getOrNull()
            if (stored?.status != ProjectStatus.CANCELLED) store.saveProject((stored ?: p).copy(status = ProjectStatus.PAUSED))
            releaseModels(); throw e
        } catch (e: ProductionException) {
            return fail(p, e.error)
        } catch (e: Exception) {
            return fail(p, ProductionError(ErrorCodes.INTERNAL, null, "Unexpected internal error: ${e.message}", true, e.stackTraceToString().take(2000)))
        } finally {
            releaseModels()
        }
    }

    private suspend fun releaseModels() { runCatching { svc.llm.release() }; runCatching { svc.tts.release() } }

    private suspend fun fail(p: Project, err: ProductionError): Project {
        val np = p.copy(status = ProjectStatus.FAILED); store.saveProject(np)
        store.appendLog(p.id, "FAILED ${err.code} ${err.message} ${err.technical.take(500)}")
        svc.users?.record(p.ownerUserId, p.id, UsageKind.VIDEO_FAILED, detail = err.code)
        emit(PipelineEvent.Failed(p.id, err))
        return np
    }

    private suspend fun runStage(project: Project, stage: Stage): Project {
        var p = project
        var attempt = p.record(stage).attempts
        while (true) {
            awaitResources(p, stage)
            attempt++
            p = p.withStage(StageRecord(stage, StageStatus.RUNNING, System.currentTimeMillis(), null, attempt)); store.saveProject(p)
            emit(PipelineEvent.StageStarted(p.id, stage)); store.appendLog(p.id, "START $stage (attempt $attempt)")
            try {
                val summary = execute(p, stage)
                p = store.loadProject(p.id)!!.withStage(StageRecord(stage, StageStatus.DONE, p.record(stage).startedAt, System.currentTimeMillis(), attempt, null, summary))
                store.saveProject(p)
                store.appendLog(p.id, "DONE $stage: $summary")
                emit(PipelineEvent.StageDone(p.id, stage, summary))
                return p
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val err = (e as? ProductionException)?.error?.copy(stage = stage)
                    ?: ProductionError(ErrorCodes.INTERNAL, stage, "Stage ${stage.name} failed: ${e.message}", true, e.stackTraceToString().take(2000))
                p = p.withStage(StageRecord(stage, StageStatus.FAILED, p.record(stage).startedAt, System.currentTimeMillis(), attempt, err)); store.saveProject(p)
                store.appendLog(p.id, "ERROR $stage ${err.code}: ${err.message} | ${err.technical.take(300)}")
                svc.log.e("Pipeline", "$stage failed: ${err.message}", e)
                if (!err.recoverable || attempt >= 3) throw ProductionException(err, e)
                releaseModels() // free memory before retrying
                delay(1500L * attempt)
            }
        }
    }

    private suspend fun awaitResources(p: Project, stage: Stage) {
        val start = System.currentTimeMillis()
        while (true) {
            val v = svc.policy.evaluate(stage, svc.governor.snapshot())
            if (v.ok) return
            if (v.fatal) throw ProductionException(ProductionError(v.code ?: ErrorCodes.INTERNAL, stage, v.reason, true))
            emit(PipelineEvent.Paused(p.id, stage, v.code ?: "", v.reason)); store.appendLog(p.id, "PAUSED $stage ${v.code}: ${v.reason}")
            if (System.currentTimeMillis() - start > svc.maxPauseMs) throw ProductionException(ProductionError(v.code ?: ErrorCodes.INTERNAL, stage, "Paused too long: ${v.reason}", true))
            delay(svc.pauseCheckIntervalMs)
        }
    }

    private fun progress(p: Project, stage: Stage): (String) -> Unit = { m -> emit(PipelineEvent.Progress(p.id, stage, m)) }

    // ------------------------------------------------------------------------------------------------
    private suspend fun execute(p: Project, stage: Stage): String {
        val id = p.id; val st = p.settings; val lang = st.language
        val pr = progress(p, stage)
        return when (stage) {
            Stage.TOPIC_ANALYSIS -> {
                val llm = svc.llm.acquire()
                val a = ResearchEngine(llm, svc.http, svc.researchConfig, svc.providers, svc.log).analyzeTopic(p.topic, p.settings.researchInstructions)
                store.save(id, "analysis.json", TopicAnalysisSer.serializer(), TopicAnalysisSer.from(a))
                "Subject: ${a.subject}; ${a.companies.size} organisations, ${a.queries.size} queries"
            }
            Stage.RESEARCH -> {
                val llm = svc.llm.acquire()
                val a = store.require(id, "analysis.json", TopicAnalysisSer.serializer()).to()
                val d = ResearchEngine(llm, svc.http, svc.researchConfig, svc.providers, svc.log).research(p.topic, a, lang, st.userNotes, st.allowNetworkResearch, pr)
                store.save(id, "dossier.json", ResearchDossier.serializer(), d)
                "${d.sources.size} sources, ${d.claims.size} claims (${if (d.online) "online" else "OFFLINE — not live-verified"})"
            }
            Stage.SOURCE_VERIFICATION -> {
                val d = store.require(id, "dossier.json", ResearchDossier.serializer())
                store.writeText(id, "research_dossier.md", DossierReport.markdown(d))
                val byStatus = d.claims.groupingBy { it.status }.eachCount()
                if (Evidence.usable(d).size < 4) throw ProductionException(ProductionError(ErrorCodes.RESEARCH_NO_SOURCES, stage, "Not enough verifiable evidence (${Evidence.usable(d).size} usable claims) to write a credible documentary. Add research notes or choose a better-documented topic.", false))
                byStatus.entries.joinToString { "${it.key.name.lowercase()}: ${it.value}" } + "; ${d.contradictions.size} contradictions"
            }
            Stage.STORY_DEVELOPMENT -> {
                val d = store.require(id, "dossier.json", ResearchDossier.serializer())
                val (best, all) = story(p).selectAngle(d, lang)
                store.save(id, "angles.json", ListSerializer(StoryAngle.serializer()), all)
                "Angle: ${best.title} (score %.1f, ${best.evidenceClaimIds.size} supporting claims)".format(best.totalScore)
            }
            Stage.HOOK_GENERATION -> {
                val d = store.require(id, "dossier.json", ResearchDossier.serializer())
                val angle = store.require(id, "angles.json", ListSerializer(StoryAngle.serializer())).first()
                val hooks = story(p).generateHooks(d, angle, lang, 5)
                store.save(id, "hooks.json", ListSerializer(Hook.serializer()), hooks)
                val best = hooks.maxBy { it.total }
                "${hooks.size} hooks; selected ${best.technique.name.lowercase()} (%.1f)".format(best.total)
            }
            Stage.SCRIPT_GENERATION -> {
                val d = store.require(id, "dossier.json", ResearchDossier.serializer())
                val angle = store.require(id, "angles.json", ListSerializer(StoryAngle.serializer())).first()
                val hooks = store.require(id, "hooks.json", ListSerializer(Hook.serializer()))
                val draft = ScriptWriter(story(p)).write(d, st, angle, hooks, pr)
                store.save(id, "script_draft.json", Script.serializer(), draft.script)
                draft.notes.forEach { store.appendLog(id, "NOTE $it") }
                "${draft.script.chapters.size} chapters, ${draft.script.totalWords} words" + (draft.notes.firstOrNull()?.let { " — $it" } ?: "")
            }
            Stage.SCRIPT_QC -> {
                val d = store.require(id, "dossier.json", ResearchDossier.serializer())
                val draft = store.require(id, "script_draft.json", Script.serializer())
                val llm = svc.llm.acquire()
                val (script, checks) = story(p, llm).review(draft, d, st.reviewPasses, pr)
                if (script.totalWords < 300) throw ProductionException(ProductionError(ErrorCodes.SCRIPT_TOO_SHORT, stage, "The reviewed script is too short (${script.totalWords} words).", true))
                store.save(id, "script.json", Script.serializer(), script)
                store.save(id, "qc_script.json", ListSerializer(CheckResult.serializer()), checks)
                store.writeText(id, "script.md", ScriptReport.markdown(script, d))
                // While the language model is resident: packaging copy and visual ideas.
                pr("Drafting titles and description")
                val pack = PackagingEngine(llm, st.channelInstructions, st.channelName).draft(script, d)
                store.save(id, "packaging_draft.json", PackagingDraft.serializer(), pack)
                pr("Describing visuals")
                store.save(id, "visual_ideas.json", MapSerializer(String.serializer(), String.serializer()), visualIdeas(llm, script))
                svc.llm.release()
                store.saveProject(store.loadProject(id)!!.copy(title = pack.titles.firstOrNull() ?: script.title))
                val crit = checks.count { !it.passed && it.severity == Severity.CRITICAL }
                "${script.reviewLog.size} editorial actions; ${checks.count { it.passed }}/${checks.size} checks passed, $crit critical"
            }
            Stage.NARRATION -> {
                svc.llm.release()
                val script = store.require(id, "script.json", Script.serializer())
                val tts = svc.tts.acquire()
                val wav = store.file(id, "narration.wav")
                val track = NarrationBuilder(tts, store.file(id, "tts_cache/.keep").parentFile).build(script, st, svc.pronunciation(lang), wav, pr)
                store.save(id, "narration.json", NarrationTrack.serializer(), track)
                svc.tts.release()
                "%.1f min narration, %.0f wpm measured, %.1f LUFS".format(track.totalSec / 60, track.measuredWordsPerMinute, track.loudnessLufs)
            }
            Stage.VISUAL_PLANNING -> {
                val plan = ScenePlanner(store.require(id, "dossier.json", ResearchDossier.serializer()), store.require(id, "script.json", Script.serializer()),
                    store.require(id, "narration.json", NarrationTrack.serializer()), st,
                    store.load(id, "visual_ideas.json", MapSerializer(String.serializer(), String.serializer())) ?: emptyMap()).plan()
                store.save(id, "sceneplan.json", ScenePlan.serializer(), plan)
                val counts = plan.scenes.groupingBy { it.format }.eachCount()
                "${plan.scenes.size} scenes, ${counts.size} formats: " + counts.entries.sortedByDescending { it.value }.joinToString { "${it.key.name.lowercase()}×${it.value}" }
            }
            Stage.VISUAL_PRODUCTION -> {
                val gen = svc.imageGenerator
                if (gen == null) "No on-device image model installed — scenes use procedural motion graphics, charts, documents, maps and character animation (no still-image slideshow)."
                else {
                    val plan = store.require(id, "sceneplan.json", ScenePlan.serializer())
                    val ideas = store.load(id, "visual_ideas.json", MapSerializer(String.serializer(), String.serializer())) ?: emptyMap()
                    val targets = plan.scenes.filter { it.format == VisualFormat.BROLL && ideas.containsKey(it.segmentId) }.distinctBy { it.segmentId }.take(12)
                    val made = HashMap<String, String>()
                    for ((k, s) in targets.withIndex()) {
                        pr("Generating illustration ${k + 1}/${targets.size}")
                        val out = store.file(id, "assets/ill_${s.segmentId}.png")
                        runCatching { gen.generate("cinematic documentary still, dark moody lighting, gold accents, no text, no faces: " + ideas[s.segmentId], 768, 432, s.id.hashCode().toLong(), out) }
                            .onSuccess { made[s.segmentId] = it.absolutePath }.onFailure { svc.log.w("Visual", "image generation failed", it) }
                    }
                    val updated = plan.copy(scenes = plan.scenes.map { s -> made[s.segmentId]?.takeIf { s.format == VisualFormat.BROLL }?.let { path -> s.copy(format = VisualFormat.ILLUSTRATION, spec = SceneSpec.Illustration(path, ""), rationale = s.rationale + " → generated still with camera motion") } ?: s })
                    store.save(id, "sceneplan.json", ScenePlan.serializer(), updated)
                    "${made.size}/${targets.size} still illustrations generated with ${gen.name} (animated with camera moves; not AI video)"
                }
            }
            Stage.CHARACTER_ANIMATION -> {
                val plan = store.require(id, "sceneplan.json", ScenePlan.serializer())
                val spec = st.presenter.builtin ?: svc.characterSpec()
                if (st.presenter.mode == studio.unwritten.core.channels.CharacterMode.BUILTIN) store.save(id, "character_spec.json", CharacterSpec.serializer(), spec)
                // Reference images must still be the ones copied in at project creation.
                st.presenter.images.forEach { img ->
                    val f = File(img.path)
                    if (!f.isFile || f.length() == 0L) throw ProductionException(ProductionError(ErrorCodes.VISUAL_FAILED, stage, "The channel character image of this project is missing (${f.name}).", false))
                }
                val scenes = plan.scenes.filter { it.format == VisualFormat.CHARACTER }
                val preview = store.file(id, "character_preview.png")
                val renderer = presenter(p)
                val first = scenes.firstOrNull()?.spec as? SceneSpec.Character
                val px = svc.rasterizer.render(960, 540) { c ->
                    c.scale(c.width / 1920f, c.height / 1080f)
                    studio.unwritten.core.visual.SceneRenderer.studioBackground(c, 1.0, 3)
                    renderer.draw(c, first?.pose ?: CharacterPose.STANDING, first?.expression ?: CharacterExpression.NEUTRAL, first?.framing ?: CharacterFraming.FULL_BODY, 1.0, 0.8f, 1100f)
                }
                svc.rasterizer.savePng(px, 960, 540, preview)
                val who = when (st.presenter.mode) {
                    studio.unwritten.core.channels.CharacterMode.REFERENCE_IMAGE -> "channel character (${st.presenter.images.size} reference image(s), shown unaltered)"
                    studio.unwritten.core.channels.CharacterMode.NONE -> "no presenter (channel setting)"
                    else -> "built-in presenter v${spec.version}"
                }
                "${scenes.size} presenter scenes (%.0f s) — $who".format(scenes.sumOf { it.durationSec })
            }
            Stage.VIDEO_EDITING -> {
                val edl = EditDecisions.build(store.require(id, "script.json", Script.serializer()), store.require(id, "narration.json", NarrationTrack.serializer()),
                    store.require(id, "sceneplan.json", ScenePlan.serializer()), st)
                store.save(id, "edl.json", EditDecisionList.serializer(), edl)
                "%.1f min edit, ${edl.scenes.scenes.size} shots, ${edl.music.size} music cues, ${edl.sfx.size} sound effects".format(edl.durationSec / 60)
            }
            Stage.SUBTITLES -> {
                val edl = store.require(id, "edl.json", EditDecisionList.serializer())
                store.writeText(id, "subtitles.srt", Subtitles.toSrt(edl.subtitles))
                store.writeText(id, "subtitles.vtt", Subtitles.toVtt(edl.subtitles))
                "${edl.subtitles.size} subtitle cues (${if (st.burnInSubtitles) "burned in + " else ""}SRT/VTT)"
            }
            Stage.SOUND_DESIGN -> {
                val edl = store.require(id, "edl.json", EditDecisionList.serializer())
                val narr = store.require(id, "narration.json", NarrationTrack.serializer())
                val report = Mixer(48000).mix(MixPlan(edl.durationSec, File(narr.wavPath), edl.music, edl.sfx, st.musicEnabled, st.sfxEnabled, seed = id.hashCode().toLong()), store.file(id, "mix.wav"), pr)
                store.save(id, "mix.json", MixReport.serializer(), report)
                "Mix %.1f LUFS, peak %.1f dBFS, limiter max %.1f dB".format(report.integratedLufs, report.samplePeakDbfs, report.limiterMaxReductionDb)
            }
            Stage.THUMBNAIL -> {
                val script = store.require(id, "script.json", Script.serializer())
                val pack = store.require(id, "packaging_draft.json", PackagingDraft.serializer())
                val variants = ThumbnailEngine(svc.rasterizer, presenter(p)).produce(script, store.require(id, "dossier.json", ResearchDossier.serializer()), pack.thumbnailText, store.file(id, "thumbs/.keep").parentFile, p.settings.branding.thumbnailDesign)
                store.save(id, "thumbnails.json", ListSerializer(ThumbnailVariant.serializer()), variants)
                "${variants.size} variants; best '${variants.first().concept}' (small-size contrast %.1f:1)".format(variants.first().smallTextContrast)
            }
            Stage.METADATA -> {
                val script = store.require(id, "script.json", Script.serializer())
                val thumbs = store.load(id, "thumbnails.json", ListSerializer(ThumbnailVariant.serializer()))
                val md = PackagingEngine(NoLlm).finalize(store.require(id, "packaging_draft.json", PackagingDraft.serializer()), script, store.require(id, "dossier.json", ResearchDossier.serializer()),
                    store.require(id, "edl.json", EditDecisionList.serializer()), thumbs?.firstOrNull()?.path, store.file(id, "subtitles.srt").absolutePath, store.file(id, "subtitles.vtt").absolutePath)
                store.save(id, "metadata.json", VideoMetadata.serializer(), md)
                store.writeText(id, "youtube_description.txt", md.titles.joinToString("\n", "TITLE OPTIONS:\n", "\n\n") + md.fullDescription() + "\nKEYWORDS: " + md.keywords.joinToString(", "))
                "${md.titles.size} titles, ${md.sources.size} sources listed — awaiting user approval"
            }
            Stage.RENDER -> {
                val edl = store.require(id, "edl.json", EditDecisionList.serializer())
                renderVideo(p, edl, pr)
                "Rendered ${st.resolution} @ ${st.fps} fps with ${svc.encoders.description}"
            }
            Stage.FINAL_QC -> finalQc(p, pr)
            Stage.EXPORT -> {
                val files = listOfNotNull(store.file(id, "final.mp4"), store.file(id, "subtitles.srt"), store.file(id, "youtube_description.txt"),
                    store.load(id, "thumbnails.json", ListSerializer(ThumbnailVariant.serializer()))?.firstOrNull()?.let { File(it.path) }).filter { it.exists() }
                val paths = svc.exporter?.export(p, files) ?: files.map { it.absolutePath }
                store.saveProject(store.loadProject(id)!!.copy(outputPath = paths.firstOrNull { it.endsWith(".mp4") } ?: store.file(id, "final.mp4").absolutePath))
                "Exported ${paths.size} files"
            }
        }
    }

    /** Writer configured with the project's channel brief. */
    private suspend fun story(p: Project, llm: LlmEngine? = null) = StoryEngine(llm ?: svc.llm.acquire(), svc.log, p.settings.channelInstructions, p.settings.channelName)

    /** The project's own presenter (channel character copied into the project, or the built-in one). */
    private fun presenter(p: Project) = studio.unwritten.core.character.Presenters.of(p.settings, svc.characterSpec())

    private fun renderSpecHash(p: Project, edl: EditDecisionList) = sha256Hex(StudioJson.encodeToString(EditDecisionList.serializer(), edl) + p.settings.toString() + (p.settings.presenter.builtin ?: svc.characterSpec()).toString())

    private suspend fun renderVideo(p: Project, edl: EditDecisionList, pr: (String) -> Unit) {
        val st = p.settings
        val narr = store.require(p.id, "narration.json", NarrationTrack.serializer())
        val ctx = RenderContext(presenter(p), voiceEnergyFn(narr))
        val comp = Compositor(edl.scenes, ctx, edl.subtitles, st.burnInSubtitles, st.branding)
        val renderer = SegmentedRenderer(svc.encoders, svc.muxer) { i, n -> awaitResources(p, Stage.RENDER); if (i % 4 == 0) pr("Resource check before segment ${i + 1}/$n") }
        renderer.render(RenderJob(store.file(p.id, "render/.keep").parentFile, store.file(p.id, "final.mp4"), st.resolution.width, st.resolution.height, st.fps, st.videoBitrate,
            edl.durationSec, store.file(p.id, "mix.wav"), renderSpecHash(p, edl)), { c, t -> comp.drawFrame(c, t) }, pr)
    }

    private suspend fun finalQc(p: Project, pr: (String) -> Unit): String {
        val id = p.id; val st = p.settings
        val edl = store.require(id, "edl.json", EditDecisionList.serializer())
        val narr = store.require(id, "narration.json", NarrationTrack.serializer())
        val mix = store.load(id, "mix.json", MixReport.serializer())
        val assets = edl.scenes.scenes.mapNotNull { (it.spec as? SceneSpec.Illustration)?.assetPath }
        val exp = FinalInspector.Expected(st.resolution.width, st.resolution.height, st.fps, edl, narr, mix, assets)
        val inspector = FinalInspector(svc.probe)
        val out = store.file(id, "final.mp4")
        pr("Inspecting exported video")
        var result = inspector.inspect(out, exp)
        var repaired = false
        if (result.checks.any { !it.passed && it.severity == Severity.CRITICAL && it.area == QualityArea.RENDER }) {
            pr("Critical render defect found — attempting automatic repair")
            store.appendLog(id, "REPAIR: ${result.checks.filter { !it.passed && it.severity == Severity.CRITICAL }.joinToString { it.name + ": " + it.detail }}")
            val workDir = store.file(id, "render/.keep").parentFile
            val r = SegmentedRenderer(svc.encoders, svc.muxer)
            if (result.badRanges.isEmpty()) File(workDir, "render_checkpoint.json").delete() else result.badRanges.forEach { (a, b) -> r.invalidate(workDir, a, b) }
            renderVideo(p, edl, pr)
            result = inspector.inspect(out, exp)
            repaired = true
        }
        val scriptChecks = store.load(id, "qc_script.json", ListSerializer(CheckResult.serializer())) ?: emptyList()
        val narrationChecks = listOf(
            CheckResult(QualityArea.NARRATION, "Narration loudness measured", narr.loudnessLufs > -30, Severity.WARNING, "%.1f LUFS before mix".format(narr.loudnessLufs)),
            CheckResult(QualityArea.NARRATION, "Speaking rate natural", narr.measuredWordsPerMinute in 110.0..185.0, Severity.WARNING, "%.0f words/min measured".format(narr.measuredWordsPerMinute)),
        )
        val report = QualityReport(scriptChecks + narrationChecks + result.checks, System.currentTimeMillis())
        store.save(id, "quality.json", QualityReport.serializer(), report)
        val crit = report.criticalFailures
        if (crit.isNotEmpty()) throw ProductionException(ProductionError(ErrorCodes.QA_CRITICAL, Stage.FINAL_QC,
            "Final inspection found ${crit.size} critical problem(s)${if (repaired) " after an automatic repair attempt" else ""}: " + crit.joinToString("; ") { "${it.name} (${it.detail})" } + ". The project is preserved for recovery.", false))
        return "${report.checks.count { it.passed }}/${report.checks.size} checks passed, ${report.warnings.size} warnings" + if (repaired) " (after automatic repair)" else ""
    }

    private suspend fun visualIdeas(llm: LlmEngine, script: Script): Map<String, String> {
        val segs = script.allSegments().map { it.id to it.narration }
        val out = HashMap<String, String>()
        for (chunk in segs.chunked(8)) {
            val req = LlmRequest("visual_ideas:${chunk.first().first}", listOf(LlmMessage(LlmMessage.Role.USER, Prompts.visualIdeas(chunk))), maxTokens = 500, temperature = 0.5f)
            runCatching { llm.generateParsed(req, attempts = 2) { t -> Tagged.blocks(t, "SEGMENT").mapNotNull { b -> val sid = b["_header"] ?: b["SEGMENT"]; val v = b["VISUAL"]; if (sid != null && v != null) sid.trim() to v else null }.takeIf { it.isNotEmpty() } } }
                .onSuccess { out.putAll(it) }
        }
        return out
    }

    companion object {
        /** Presenter eye-glow follows the narration: high while a sentence is spoken, with a gentle flutter. */
        fun voiceEnergyFn(n: NarrationTrack): (Double) -> Float {
            val sents = n.segments.flatMap { it.sentences }
            val starts = sents.map { it.startSec }.toDoubleArray()
            return { t ->
                var lo = 0; var hi = starts.size - 1
                while (lo < hi) { val mid = (lo + hi + 1) / 2; if (starts[mid] <= t) lo = mid else hi = mid - 1 }
                val s = sents.getOrNull(lo)
                if (s != null && t >= s.startSec && t <= s.endSec) (0.65 + 0.35 * kotlin.math.abs(kotlin.math.sin(t * 9.0))).toFloat() else 0.1f
            }
        }
    }
}

/** Metadata finalisation needs no model; this guard makes accidental use an explicit error. */
private object NoLlm : LlmEngine {
    override val info = LlmInfo("none", "none", 0)
    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult = error("No model in this stage")
}

@kotlinx.serialization.Serializable
data class TopicAnalysisSer(val subject: String, val companies: List<String>, val tickers: List<String>, val people: List<String>, val years: List<Int>, val queries: List<String>, val angleIdeas: List<String>) {
    fun to() = TopicAnalysis(subject, companies, tickers, people, years, queries, angleIdeas)
    companion object { fun from(a: TopicAnalysis) = TopicAnalysisSer(a.subject, a.companies, a.tickers, a.people, a.years, a.queries, a.angleIdeas) }
}
