package studio.unwritten.core.llm

import studio.unwritten.core.model.ErrorCodes
import studio.unwritten.core.model.ProductionError
import studio.unwritten.core.model.ProductionException

data class LlmMessage(val role: Role, val content: String) {
    enum class Role { SYSTEM, USER, ASSISTANT }
}

/**
 * A single generation request. [task] is a stable identifier (e.g. "hooks", "chapter:3") used for
 * logging, caching and — in tests only — for fixture replay.
 */
data class LlmRequest(
    val task: String,
    val messages: List<LlmMessage>,
    val maxTokens: Int = 1024,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val stop: List<String> = emptyList(),
    val seed: Int = -1,
)

data class LlmResult(
    val text: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val millis: Long,
    val stoppedByLimit: Boolean,
) {
    val tokensPerSecond get() = if (millis > 0) completionTokens * 1000.0 / millis else 0.0
}

data class LlmInfo(val engine: String, val modelName: String, val contextTokens: Int, val isTestDouble: Boolean = false)

/** Local language-model engine (llama.cpp on Android). Implementations must be thread-confined. */
interface LlmEngine {
    val info: LlmInfo
    suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)? = null): LlmResult
    /** Rough token estimate for budgeting prompts against the context window. */
    fun countTokens(text: String): Int = (text.length / 3.6).toInt() + 8
}

/** Retries generation when the output cannot be parsed, with a stricter reminder appended. */
suspend fun <T> LlmEngine.generateParsed(
    request: LlmRequest,
    attempts: Int = 3,
    parse: (String) -> T?,
): T {
    var req = request
    var last = ""
    repeat(attempts) { attempt ->
        val res = generate(req.copy(seed = if (req.seed >= 0) req.seed + attempt else -1))
        last = res.text
        parse(res.text)?.let { return it }
        req = req.copy(
            temperature = (req.temperature - 0.15f).coerceAtLeast(0.2f),
            messages = request.messages + LlmMessage(LlmMessage.Role.ASSISTANT, res.text.take(2000)) +
                LlmMessage(LlmMessage.Role.USER, "Your answer did not follow the required format. Answer again using EXACTLY the format requested, with no extra commentary."),
        )
    }
    throw ProductionException(
        ProductionError(ErrorCodes.LLM_OUTPUT_UNPARSEABLE, null, "The language model returned output in an unusable format for '${request.task}'.", true, last.take(500)),
    )
}

/**
 * Tolerant parser for "KEY: value" blocks that small local models produce far more reliably than JSON.
 * Blocks are separated by lines starting with [blockMarker] (e.g. "HOOK", "CHAPTER", "ANGLE").
 */
object Tagged {
    fun blocks(text: String, blockMarker: String): List<Map<String, String>> {
        val lines = text.replace("\r", "").lines()
        val blocks = mutableListOf<MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null
        var lastKey: String? = null
        val markerRe = Regex("""^\s*[#*\s]*${Regex.escape(blockMarker)}(?![A-Za-z_])\s*#?\s*\d*\s*[:.)\-]*\**\s*(.*)$""", RegexOption.IGNORE_CASE)
        val kvRe = Regex("""^\s*[-*\s]*\**([A-Za-z_][A-Za-z0-9 _]{1,30})\**\s*:\s*(.*)$""")
        for (line in lines) {
            val mm = markerRe.find(line)
            if (mm != null) {
                current = mutableMapOf(); blocks += current; lastKey = null
                val rest = mm.groupValues[1].trim().trim('*').trim()
                if (rest.isNotEmpty()) { current["_header"] = rest; lastKey = "_header" }
                continue
            }
            val kv = kvRe.find(line)
            if (kv != null && current != null) {
                val key = kv.groupValues[1].trim().uppercase().replace(' ', '_')
                current[key] = kv.groupValues[2].trim().trim('*').trim()
                lastKey = key
            } else if (current != null && lastKey != null && line.isNotBlank()) {
                current[lastKey] = (current[lastKey] + " " + line.trim()).trim()
            }
        }
        return blocks
    }

    fun single(text: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        var lastKey: String? = null
        val kvRe = Regex("""^\s*[-*\s]*\**([A-Za-z_][A-Za-z0-9 _]{1,30})\**\s*:\s*(.*)$""")
        for (line in text.replace("\r", "").lines()) {
            val kv = kvRe.find(line)
            if (kv != null) {
                lastKey = kv.groupValues[1].trim().uppercase().replace(' ', '_')
                out[lastKey] = kv.groupValues[2].trim()
            } else if (lastKey != null && line.isNotBlank()) out[lastKey] = (out[lastKey] + " " + line.trim()).trim()
        }
        return out
    }

    fun score(v: String?): Double? = v?.let { Regex("""(\d+(?:\.\d+)?)""").find(it)?.value?.toDoubleOrNull() }?.coerceIn(0.0, 10.0)

    fun ids(v: String?, prefix: String = "C"): List<String> =
        v?.let { Regex("""\b$prefix\d+\b""").findAll(it).map { m -> m.value }.distinct().toList() } ?: emptyList()
}
