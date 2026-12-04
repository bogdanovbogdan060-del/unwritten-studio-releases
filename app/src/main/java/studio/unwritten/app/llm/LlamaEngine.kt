package studio.unwritten.app.llm

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import studio.unwritten.core.llm.*
import studio.unwritten.core.model.ErrorCodes
import studio.unwritten.core.model.ProductionError
import studio.unwritten.core.model.ProductionException
import studio.unwritten.core.pipeline.ModelSlot
import java.io.File
import java.util.concurrent.Executors

/** JNI surface of app/src/main/cpp/llama_jni.cpp. Text crosses the boundary as UTF-8 byte arrays. */
object LlamaNative {
    init { System.loadLibrary("unwritten_llm") }
    fun interface TokenCallback { fun onToken(chunk: ByteArray): Boolean }
    external fun load(path: String, nCtx: Int, nThreads: Int, useMmap: Boolean): Long
    external fun free(handle: Long)
    external fun contextSize(handle: Long): Int
    external fun countTokens(handle: Long, text: ByteArray): Int
    external fun applyTemplate(handle: Long, roles: Array<String>, contents: Array<ByteArray>): ByteArray?
    external fun cancel(handle: Long)
    external fun generate(handle: Long, prompt: ByteArray, maxTokens: Int, temperature: Float, topP: Float, seed: Int, stops: Array<ByteArray>?, callback: TokenCallback?): ByteArray?
    external fun lastStats(handle: Long): LongArray
    external fun systemInfo(): String
}

/** llama.cpp-backed local language model. All native calls run on one dedicated thread. */
class LlamaCppEngine private constructor(private val handle: Long, private val file: File, private val nCtx: Int) : LlmEngine {
    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "llama").apply { priority = Thread.NORM_PRIORITY } }.asCoroutineDispatcher()

        suspend fun load(file: File, nCtx: Int, threads: Int): LlamaCppEngine = withContext(thread) {
            if (!file.exists()) throw ProductionException(ProductionError(ErrorCodes.LLM_NOT_INSTALLED, null, "The language model file is missing. Install a model in AI Model Manager.", false))
            val h = LlamaNative.load(file.absolutePath, nCtx, threads, true)
            if (h == 0L) throw ProductionException(ProductionError(ErrorCodes.LLM_LOAD_FAILED, null, "The language model could not be loaded (file damaged or not enough memory).", true, file.name))
            LlamaCppEngine(h, file, LlamaNative.contextSize(h))
        }
    }

    override val info = LlmInfo("llama.cpp", file.nameWithoutExtension, nCtx)
    @Volatile private var closed = false

    override fun countTokens(text: String): Int = if (closed) super.countTokens(text) else LlamaNative.countTokens(handle, text.toByteArray())

    private fun format(input: List<LlmMessage>): ByteArray {
        // Qwen3 hybrid models honour "/no_think" in the system prompt; harmless for other models.
        val messages = if (file.name.contains("qwen3", true) && !file.name.contains("instruct-2507", true))
            input.map { if (it.role == LlmMessage.Role.SYSTEM) it.copy(content = it.content + "\n/no_think") else it } else input
        val roles = messages.map { when (it.role) { LlmMessage.Role.SYSTEM -> "system"; LlmMessage.Role.USER -> "user"; LlmMessage.Role.ASSISTANT -> "assistant" } }.toTypedArray()
        val contents = messages.map { it.content.toByteArray() }.toTypedArray()
        return LlamaNative.applyTemplate(handle, roles, contents)
            ?: // models without a recognised template: plain instruction format
            (messages.joinToString("\n\n") { "${it.role.name}: ${it.content}" } + "\n\nASSISTANT:").toByteArray()
    }

    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult = withContext(thread) {
        check(!closed) { "engine closed" }
        val prompt = format(request.messages)
        val cb = onToken?.let { f -> LlamaNative.TokenCallback { bytes -> f(String(bytes)); true } }
        val out = LlamaNative.generate(handle, prompt, request.maxTokens, request.temperature, request.topP, request.seed,
            request.stop.map { it.toByteArray() }.toTypedArray().takeIf { it.isNotEmpty() }, cb)
        val st = LlamaNative.lastStats(handle)
        if (out == null) throw ProductionException(ProductionError(ErrorCodes.LLM_GENERATION_FAILED, null,
            if (st[4] == 1L) "The prompt for '${request.task}' does not fit in the model's context window." else "The language model failed while generating '${request.task}'.", true, "native error ${st[4]}"))
        // Hybrid "thinking" models (e.g. Qwen3) may emit reasoning blocks; only the answer is used.
        val text = String(out).replace(Regex("(?s)<think>.*?</think>"), "").replace("<think>", "").trim()
        LlmResult(text, st[0].toInt(), st[1].toInt(), st[2], st[3] == 1L)
    }

    suspend fun close() = withContext(thread) { if (!closed) { closed = true; LlamaNative.free(handle) } }
}

/** Loads the active model on first use and frees it when the pipeline moves to another heavy stage. */
class LlamaSlot(private val modelFile: () -> File?, private val nCtx: Int, private val threads: Int) : ModelSlot<LlmEngine> {
    override val name = "llama.cpp"
    private var engine: LlamaCppEngine? = null
    override val loaded get() = engine != null
    override suspend fun acquire(): LlmEngine {
        engine?.let { return it }
        val f = modelFile() ?: throw ProductionException(ProductionError(ErrorCodes.LLM_NOT_INSTALLED, null, "No language model is installed. Open AI Model Manager and install one.", false))
        return LlamaCppEngine.load(f, nCtx, threads).also { engine = it }
    }
    override suspend fun release() { engine?.close(); engine = null; System.gc() }
}
