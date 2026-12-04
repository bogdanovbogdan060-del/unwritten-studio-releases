package studio.unwritten.app.work

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import studio.unwritten.app.UnwrittenApp
import studio.unwritten.app.LiveProgress
import studio.unwritten.app.data.AppDatabase
import studio.unwritten.app.data.ErrorEntity
import studio.unwritten.app.data.JobEntity
import studio.unwritten.app.render.MediaCodecEncoderFactory
import studio.unwritten.core.channels.ProjectFactory
import studio.unwritten.core.model.*
import studio.unwritten.core.pipeline.PipelineEvent
import studio.unwritten.core.pipeline.PipelineOrchestrator
import java.util.UUID

enum class JobStatus { QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED }

/**
 * Persistent production queue. Jobs run strictly one at a time (a single WorkManager chain), which is the
 * safe choice for a phone: the language model, TTS and encoder each need most of the device's resources.
 */
class ProductionQueue(private val context: Context, private val db: AppDatabase) {
    private val wm get() = WorkManager.getInstance(context)
    private val chain = "production-chain"

    /**
     * Creates a production for one channel: that channel's voice, character, branding and instructions are
     * resolved and copied into the project (see ProjectFactory), and the project is tagged with the channel id.
     */
    suspend fun create(channelId: String, topic: String, userId: String, language: Language, base: ProductionSettings): Project {
        val app = context.applicationContext as UnwrittenApp
        val p = kotlinx.coroutines.withContext(Dispatchers.IO) { ProjectFactory.create(app.graph.store, app.graph.channels.store, channelId, topic, userId, language, base, library = app.graph.characters.library) }
        enqueue(p.id, userId, p.topic)
        return p
    }

    suspend fun enqueue(projectId: String, userId: String, topic: String) {
        val req = OneTimeWorkRequestBuilder<ProductionWorker>().setInputData(workDataOf("projectId" to projectId))
            .addTag("production").addTag(projectId).build()
        wm.enqueueUniqueWork(chain, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        val prev = db.jobs().get(projectId)
        db.jobs().upsert(JobEntity(projectId, userId, topic, JobStatus.QUEUED.name, prev?.position ?: (db.jobs().maxPosition() + 1),
            prev?.currentStage, null, null, null, System.currentTimeMillis(), req.id.toString()))
    }

    suspend fun pause(projectId: String) {
        db.jobs().get(projectId)?.let { j -> db.jobs().upsert(j.copy(status = JobStatus.PAUSED.name, updatedAt = System.currentTimeMillis())); j.workId?.let { cancelAndWait(it) } }
        reconcile()
    }

    /**
     * Cancelling one request of the WorkManager chain also cancels every request queued after it. Jobs the
     * user did not stop are put back into a fresh chain here, so the rest of the queue keeps running.
     */
    suspend fun reconcile() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        for (j in db.jobs().all().filter { it.status == JobStatus.QUEUED.name || it.status == JobStatus.RUNNING.name }.sortedBy { it.position }) {
            val info = j.workId?.let { runCatching { wm.getWorkInfoById(UUID.fromString(it)).get() }.getOrNull() }
            if (info == null || info.state.isFinished) enqueue(j.projectId, j.userId, j.topic)
        }
    }

    private suspend fun cancelAndWait(workId: String) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching { wm.cancelWorkById(UUID.fromString(workId)).result.get() }
    }

    suspend fun resume(projectId: String) { db.jobs().get(projectId)?.let { enqueue(it.projectId, it.userId, it.topic) } }

    /** Retry a failed job: failed stages are re-run, completed stages are kept. */
    suspend fun retry(projectId: String) {
        val app = context.applicationContext as UnwrittenApp
        app.graph.store.loadProject(projectId)?.let { p ->
            app.graph.store.saveProject(p.copy(status = ProjectStatus.QUEUED, stages = p.stages.map { if (it.status == StageStatus.FAILED) it.copy(status = StageStatus.PENDING, attempts = 0, error = null) else it }))
        }
        resume(projectId)
    }

    suspend fun cancel(projectId: String) {
        // Status first, so the worker's interruption handler sees CANCELLED and does not report PAUSED.
        val app = context.applicationContext as UnwrittenApp
        val j = db.jobs().get(projectId)
        j?.let { db.jobs().upsert(it.copy(status = JobStatus.CANCELLED.name, updatedAt = System.currentTimeMillis())) }
        kotlinx.coroutines.withContext(Dispatchers.IO) { app.graph.store.loadProject(projectId)?.let { app.graph.store.saveProject(it.copy(status = ProjectStatus.CANCELLED)) } }
        j?.workId?.let { cancelAndWait(it) }
        reconcile()
    }

    /** After a reboot or force-stop, re-queue jobs whose WorkManager request no longer exists. */
    fun resumeAfterRestart() {
        CoroutineScope(Dispatchers.IO).launch { runCatching { reconcile() } }
    }
}

class ProductionWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as UnwrittenApp).graph
        val id = inputData.getString("projectId") ?: return Result.failure()
        val job = graph.db.jobs().get(id)
        if (job?.status == JobStatus.CANCELLED.name || job?.status == JobStatus.PAUSED.name) return Result.success()
        var project = graph.store.loadProject(id) ?: return Result.success()
        // Android 12+ may refuse a foreground start from the background; the work then still runs as normal work.
        runCatching { setForeground(graph.notifications.foregroundInfo(graph.notifications.text(studio.unwritten.app.R.string.notif_preparing, project.topic))) }
            .onFailure { if (it is CancellationException) throw it; graph.store.appendLog(id, "NOTE foreground service not allowed now: ${it.javaClass.simpleName}") }

        // Resolution fallback when the hardware encoder cannot encode the requested size.
        val enc = MediaCodecEncoderFactory(graph.fonts)
        if (!runCatching { enc.supports(project.settings.resolution.width, project.settings.resolution.height) }.getOrDefault(true)) {
            val fb = graph.settings.fallbackResolution(project.settings.resolution)
            project = project.copy(settings = project.settings.copy(resolution = fb)); graph.store.saveProject(project)
            graph.store.appendLog(id, "NOTE encoder does not support requested size; using $fb")
        }

        suspend fun update(status: JobStatus, stage: Stage?, msg: String?, err: ProductionError? = null) {
            graph.db.jobs().get(id)?.let { graph.db.jobs().upsert(it.copy(status = status.name, currentStage = stage?.name ?: it.currentStage, message = msg, errorCode = err?.code, errorMessage = err?.message, updatedAt = System.currentTimeMillis())) }
        }
        update(JobStatus.RUNNING, null, null)
        var lastStage: Stage? = null
        val services = graph.services(project.settings.voiceId)
        val orchestrator = PipelineOrchestrator(services) { e ->
            when (e) {
                is PipelineEvent.StageStarted -> { lastStage = e.stage; graph.publish(LiveProgress(id, e.stage, "")) }
                is PipelineEvent.Progress -> graph.publish(LiveProgress(id, e.stage, e.message))
                is PipelineEvent.Paused -> graph.publish(LiveProgress(id, e.stage, e.reason, paused = e.code))
                is PipelineEvent.StageDone -> graph.publish(LiveProgress(id, e.stage, e.summary))
                is PipelineEvent.Failed, is PipelineEvent.Completed -> graph.publish(LiveProgress(null, null, ""))
            }
        }
        return try {
            var result = orchestrator.run(id)
            if (result.status == ProjectStatus.CANCELLED || graph.db.jobs().get(id)?.status == JobStatus.CANCELLED.name) return Result.success()
            // One automatic lower-resolution attempt if rendering failed at 1080p.
            if (result.status == ProjectStatus.FAILED && result.record(Stage.RENDER).error?.code in setOf(ErrorCodes.RENDER_ENCODER, ErrorCodes.RENDER_MUX) && result.settings.resolution != Resolution.HD) {
                graph.store.appendLog(id, "NOTE render failed at ${result.settings.resolution}; retrying once at 1280x720")
                graph.store.saveProject(result.copy(status = ProjectStatus.QUEUED, settings = result.settings.copy(resolution = Resolution.HD),
                    stages = result.stages.map { if (it.stage.ordinal >= Stage.RENDER.ordinal) StageRecord(it.stage) else it }))
                result = orchestrator.run(id)
            }
            when (result.status) {
                ProjectStatus.COMPLETED -> update(JobStatus.COMPLETED, Stage.EXPORT, result.outputPath)
                else -> {
                    val err = result.stages.mapNotNull { it.error }.maxByOrNull { it.at }
                    update(JobStatus.FAILED, lastStage, err?.message, err)
                    err?.let { graph.db.errors().insert(ErrorEntity(at = it.at, userId = project.ownerUserId, projectId = id, code = it.code, stage = it.stage?.name, message = it.message, technical = it.technical)) }
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            // A pause or cancel by the user already stored its status; only an unrequested stop becomes PAUSED.
            withContext(NonCancellable) { if (graph.db.jobs().get(id)?.status == JobStatus.RUNNING.name) update(JobStatus.PAUSED, lastStage, "stopped — will resume from the last completed stage") }
            throw e
        } catch (e: Exception) {
            // Never fail the WorkManager request: that would also fail every job queued after this one.
            val err = ProductionError(ErrorCodes.INTERNAL, lastStage, "Unexpected internal error: ${e.message}", true, e.stackTraceToString().take(2000))
            runCatching {
                update(JobStatus.FAILED, lastStage, err.message, err)
                graph.db.errors().insert(ErrorEntity(at = err.at, userId = project.ownerUserId, projectId = id, code = err.code, stage = lastStage?.name, message = err.message, technical = err.technical))
            }
            Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = (applicationContext as UnwrittenApp).graph.notifications.foregroundInfo("UNWRITTEN STUDIO")
}
