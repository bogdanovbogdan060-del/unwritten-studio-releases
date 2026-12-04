package studio.unwritten.core

import kotlinx.coroutines.*
import studio.unwritten.core.llm.LlmEngine
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.pipeline.*
import studio.unwritten.core.qa.LumaFrame
import studio.unwritten.core.qa.MediaProbe
import studio.unwritten.core.qa.ProbeInfo
import studio.unwritten.core.render.EncoderFactory
import studio.unwritten.core.render.FrameEncoder
import studio.unwritten.core.render.Muxer
import studio.unwritten.core.research.OfflineHttpClient
import studio.unwritten.core.research.ResearchConfig
import studio.unwritten.core.thumbnail.Rasterizer
import studio.unwritten.core.visual.Canvas2D
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** A user's cancel must stay CANCELLED; only an unrequested interruption becomes PAUSED (audit finding C). */
class CancellationTest {
    private val entered = CompletableDeferred<Unit>()
    private val blockingLlm = object : ModelSlot<LlmEngine> {
        override val name = "blocking"; override val loaded = false
        override suspend fun acquire(): LlmEngine { entered.complete(Unit); awaitCancellation() }
        override suspend fun release() {}
    }
    private val noTts = object : ModelSlot<TtsEngine> { override val name = "none"; override val loaded = false; override suspend fun acquire(): TtsEngine = error("unused"); override suspend fun release() {} }

    private fun services(store: ProjectStore) = ProductionServices(store, blockingLlm, noTts, OfflineHttpClient, ResearchConfig(),
        object : EncoderFactory { override val description = "none"; override fun create(out: File, width: Int, height: Int, fps: Int, bitrate: Int): FrameEncoder = error("unused") },
        object : Muxer { override fun concatAndMux(segments: List<File>, audioWav: File, out: File, fps: Int) = error("unused") },
        object : MediaProbe { override fun probe(file: File): ProbeInfo? = null; override fun frames(file: File, timesSec: List<Double>): List<LumaFrame?> = emptyList(); override fun audioLevels(file: File, windowSec: Double): Pair<DoubleArray, Double>? = null },
        object : Rasterizer { override fun render(width: Int, height: Int, draw: (Canvas2D) -> Unit) = IntArray(0); override fun savePng(argb: IntArray, width: Int, height: Int, out: File) {} })

    @Test fun userCancelStaysCancelled() = assertEquals(ProjectStatus.CANCELLED, run(true))

    @Test fun interruptionWithoutCancelBecomesPaused() = assertEquals(ProjectStatus.PAUSED, run(false))

    private fun run(userCancelled: Boolean): ProjectStatus = runBlocking {
        val store = ProjectStore(Files.createTempDirectory("cancel").toFile())
        val p = Project("p_cancel", "Topic", "u", 0L, ProductionSettings())
        store.saveProject(p)
        val job = launch(Dispatchers.Default) { PipelineOrchestrator(services(store)).run(p.id) }
        entered.await()
        if (userCancelled) store.saveProject(store.loadProject(p.id)!!.copy(status = ProjectStatus.CANCELLED))
        job.cancelAndJoin()
        store.loadProject(p.id)!!.status
    }
}
