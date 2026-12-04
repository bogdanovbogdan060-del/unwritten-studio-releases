package studio.unwritten.dev

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import studio.unwritten.core.audio.PcmClip
import studio.unwritten.core.audio.WavReader
import studio.unwritten.core.llm.*
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.TtsEngine
import studio.unwritten.core.narration.TtsInfo
import studio.unwritten.core.narration.VoiceInfo
import studio.unwritten.core.pipeline.ModelSlot
import studio.unwritten.core.users.UserRepository
import studio.unwritten.core.util.StudioJson
import java.io.File

/**
 * espeak-ng speech synthesis — a real, local, offline TTS available on this Linux build host.
 * It is used ONLY by the harness to exercise the narration pipeline; the Android app uses
 * sherpa-onnx (Kokoro / Piper) or the device's system TTS, which sound far more natural.
 */
class EspeakTts(private val workDir: File) : TtsEngine {
    override val info = TtsInfo("espeak-ng", "espeak-ng 1.51 (harness only)", 22050, supportsSpeed = true)
    override fun voices() = listOf(VoiceInfo("espeak:en-us", "espeak en-US", Language.EN, "espeak-ng"), VoiceInfo("espeak:es", "espeak es", Language.ES, "espeak-ng"), VoiceInfo("espeak:de", "espeak de", Language.DE, "espeak-ng"))
    override suspend fun synthesize(text: String, voiceId: String, speed: Double, language: Language): PcmClip {
        workDir.mkdirs()
        // "espeak:<voice>" selects an espeak-ng voice/variant (e.g. espeak:en-gb+f3); bare ids use the language default.
        val voice = voiceId.removePrefix("espeak:").takeIf { voiceId.startsWith("espeak:") && it.contains('+') }
            ?: when (language) { Language.EN -> "en-us+m3"; Language.ES -> "es+m3"; Language.DE -> "de+m3" }
        val out = File.createTempFile("tts", ".wav", workDir)
        try {
            val p = ProcessBuilder("espeak-ng", "-v", voice, "-s", "${(158 * speed).toInt()}", "-p", "38", "-g", "1", "-w", out.absolutePath, text).redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "espeak-ng failed: $log" }
            return WavReader(out).use { it.readAllMono() }
        } finally { out.delete() }
    }
}

/**
 * TEST DOUBLE. Replays model responses recorded in a fixture file, keyed by request task.
 * Exists because this build host has no network access to download a GGUF model; it exercises
 * every parser, scorer and stage of the real pipeline. It is never part of the Android app.
 */
class FixtureLlm(fixture: File) : LlmEngine {
    private val responses: Map<String, String> = Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), fixture.readText())
    val served = ArrayList<String>(); val missing = ArrayList<String>()
    /** System prompt of every served request (task to prompt), so a run can prove what the writer was told. */
    val systemPrompts = ArrayList<Pair<String, String>>()
    override val info = LlmInfo("fixture-replay", fixture.name, 32768, isTestDouble = true)
    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult {
        val key = request.task
        val text = responses[key] ?: responses.entries.firstOrNull { it.key.endsWith("*") && key.startsWith(it.key.dropLast(1)) }?.value
            ?: synthesize(request) ?: run { missing += key; throw IllegalStateException("fixture has no response for task '$key'") }
        served += key
        request.messages.firstOrNull { it.role == LlmMessage.Role.SYSTEM }?.let { systemPrompts += key to it.content }
        return LlmResult(text, request.messages.sumOf { countTokens(it.content) }, countTokens(text), 1, false)
    }

    /** Deterministic stand-ins for purely extractive tasks (copying sentences from the given document). */
    private fun synthesize(r: LlmRequest): String? {
        val prompt = r.messages.last().content
        if (r.task.startsWith("claims:")) {
            val doc = prompt.substringAfter("\nDOCUMENT [").substringAfter("\n").substringBefore("\n\nFormat, one block per claim:")
            return studio.unwritten.core.util.Text.paragraphs(doc).flatMap { studio.unwritten.core.util.Text.sentences(it) }.map { it.trim() }
                .filter { it.split(' ').size in 5..60 && !it.startsWith("DATA:") && !it.startsWith("SOURCE NOTE") }
                .joinToString("\n\n") { s ->
                    val type = when {
                        Regex("(?i)\\b(alleged|accused|prosecutors said|according to)\\b").containsMatchIn(s) -> "ALLEGATION"
                        Regex("(?i)\\b(about|approximately|roughly|estimated)\\b").containsMatchIn(s) -> "ESTIMATE"
                        else -> "FACT"
                    }
                    "CLAIM: $s\nTYPE: $type"
                }
        }
        return null
    }
}

class FixedSlot<T>(override val name: String, private val value: T) : ModelSlot<T> {
    override var loaded = false; private set
    override suspend fun acquire(): T { loaded = true; return value }
    override suspend fun release() { loaded = false }
}

class JsonUserRepository(private val file: File) : UserRepository {
    @kotlinx.serialization.Serializable private data class Db(val profiles: List<UserProfile> = emptyList(), val usage: List<UsageRecord> = emptyList())
    private fun load() = if (file.exists()) StudioJson.decodeFromString(Db.serializer(), file.readText()) else Db()
    private fun store(db: Db) { file.parentFile.mkdirs(); file.writeText(StudioJson.encodeToString(Db.serializer(), db)) }
    override suspend fun profiles() = load().profiles
    override suspend fun save(p: UserProfile) { val db = load(); store(db.copy(profiles = db.profiles.filter { it.id != p.id } + p)) }
    override suspend fun delete(id: String) { val db = load(); store(db.copy(profiles = db.profiles.filter { it.id != id })) }
    override suspend fun addUsage(r: UsageRecord) { val db = load(); store(db.copy(usage = db.usage + r)) }
    override suspend fun usage(userId: String?, fromMillis: Long, toMillis: Long) = load().usage.filter { (userId == null || it.userId == userId) && it.at in fromMillis until toMillis }
}
