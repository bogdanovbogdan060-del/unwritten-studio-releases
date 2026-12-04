package studio.unwritten.app.models

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import studio.unwritten.app.data.AppDatabase
import studio.unwritten.app.data.ModelEntity
import studio.unwritten.core.model.Language
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class ModelRole { WRITER, WRITER_SMALL, TTS }

data class CatalogModel(
    val id: String, val name: String, val role: ModelRole, val description: String, val url: String, val approxBytes: Long,
    val license: String, val languages: List<Language>, val minRamMb: Long, val format: String,
    /** Hugging Face repo/file used to fetch the published SHA-256 at download time; null for archives (hash recorded on first install). */
    val hfRepo: String? = null, val hfFile: String? = null, val note: String = "",
    /**
     * False for models no feature of the app can use yet: they are not offered for download, so the user is never
     * asked to spend storage and data on something without effect. An earlier copy stays listed so it can be removed.
     */
    val offered: Boolean = true,
)

/**
 * Curated, licence-checked models from verified publishers only. URLs are fixed in code; no executable
 * content is ever downloaded. Sizes are approximate until the download reports the real length.
 */
object ModelCatalog {
    private fun hf(repo: String, file: String) = "https://huggingface.co/$repo/resolve/main/$file"
    val all = listOf(
        CatalogModel("qwen3-4b-instruct-2507-q4km", "Qwen3 4B Instruct 2507 (Q4_K_M)", ModelRole.WRITER,
            "Default writer: strong multilingual instruction following (EN/ES/DE), structured output and editorial revision within a phone's memory budget.",
            hf("unsloth/Qwen3-4B-Instruct-2507-GGUF", "Qwen3-4B-Instruct-2507-Q4_K_M.gguf"), 2_500_000_000, "Apache-2.0", Language.entries, 6_000, "gguf",
            "unsloth/Qwen3-4B-Instruct-2507-GGUF", "Qwen3-4B-Instruct-2507-Q4_K_M.gguf"),
        CatalogModel("llama-3.2-3b-instruct-q4km", "Llama 3.2 3B Instruct (Q4_K_M)", ModelRole.WRITER,
            "Alternative writer with official English, German and Spanish support.",
            hf("bartowski/Llama-3.2-3B-Instruct-GGUF", "Llama-3.2-3B-Instruct-Q4_K_M.gguf"), 2_020_000_000, "Llama 3.2 Community License", Language.entries, 5_000, "gguf",
            "bartowski/Llama-3.2-3B-Instruct-GGUF", "Llama-3.2-3B-Instruct-Q4_K_M.gguf", note = "Accept the Llama 3.2 licence before use."),
        CatalogModel("qwen3-1.7b-q4km", "Qwen3 1.7B (Q4_K_M)", ModelRole.WRITER_SMALL,
            "Small fallback for low-memory situations; lower writing quality.",
            hf("unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf"), 1_100_000_000, "Apache-2.0", Language.entries, 3_500, "gguf",
            "unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf", note = "Hybrid thinking model: the app disables thinking and strips <think> blocks."),
        CatalogModel("kokoro-multi-lang-v1_0", "Kokoro v1.0 (sherpa-onnx)", ModelRole.TTS,
            "Natural English narration; documented preference: voice am_michael at speed 0.95. Requires the sherpa-onnx build option.",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2", 350_000_000, "Apache-2.0", listOf(Language.EN), 1_500, "tar.bz2"),
        CatalogModel("vits-piper-de_DE-thorsten-high", "Piper Thorsten (German, high)", ModelRole.TTS,
            "German narration voice.", "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-de_DE-thorsten-high.tar.bz2",
            120_000_000, "See voice model card (Thorsten voice dataset: CC0)", listOf(Language.DE), 800, "tar.bz2", offered = false),
        CatalogModel("vits-piper-es_ES-davefx-medium", "Piper DaveFX (Spanish, medium)", ModelRole.TTS,
            "Spanish narration voice.", "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_ES-davefx-medium.tar.bz2",
            70_000_000, "See voice model card", listOf(Language.ES), 800, "tar.bz2", offered = false),
    )
    fun byId(id: String) = all.firstOrNull { it.id == id }
    private val allowedHosts = setOf("huggingface.co", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "cdn-lfs.huggingface.co", "cas-bridge.xethub.hf.co")
    fun hostAllowed(url: String) = runCatching { URL(url).let { it.protocol == "https" && (it.host in allowedHosts || it.host.endsWith(".hf.co") || it.host.endsWith(".huggingface.co")) } }.getOrDefault(false)
}

enum class ModelStatus { NOT_INSTALLED, QUEUED, DOWNLOADING, VERIFYING, INSTALLED, FAILED }

class ModelManager(private val context: Context, private val db: AppDatabase) {
    val dir: File = File(context.filesDir, "models").apply { mkdirs() }
    fun observe(): Flow<List<ModelEntity>> = db.models().observe()

    fun fileFor(m: CatalogModel): File = if (m.format == "gguf") File(dir, "${m.id}.gguf") else File(dir, m.id)
    suspend fun installedFile(id: String): File? = db.models().get(id)?.takeIf { it.status == ModelStatus.INSTALLED.name }?.path?.let(::File)?.takeIf { it.exists() }

    /** Requires explicit user approval in the UI before being called. */
    fun download(id: String) {
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>().setInputData(workDataOf("id" to id)).addTag("model").addTag("model-$id")
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, java.time.Duration.ofSeconds(30)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("model-$id", ExistingWorkPolicy.KEEP, req)
    }

    suspend fun remove(id: String) {
        val m = ModelCatalog.byId(id) ?: return
        fileFor(m).deleteRecursively(); File(dir, "${m.id}.part").delete()
        db.models().upsert(ModelEntity(id, ModelStatus.NOT_INSTALLED.name, null, null, 0, null, null, "removed"))
    }

    /** Re-hashes an installed model and compares with the recorded/published hash. */
    suspend fun verify(id: String): Boolean {
        val e = db.models().get(id) ?: return false
        val f = e.path?.let(::File) ?: return false
        val ok = if (f.isFile) sha256(f) == e.sha256 else f.isDirectory && (f.listFiles()?.isNotEmpty() == true)
        db.models().upsert(e.copy(verifiedAt = System.currentTimeMillis(), status = if (ok) ModelStatus.INSTALLED.name else ModelStatus.FAILED.name, message = if (ok) "verified" else "verification failed — reinstall"))
        return ok
    }

    companion object {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(f).use { ins -> val buf = ByteArray(1 shl 20); while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** Resumable, verified model download. Runs as a foreground job so large downloads survive backgrounding. */
class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as studio.unwritten.app.UnwrittenApp
        val db = app.graph.db
        val id = inputData.getString("id") ?: return Result.failure()
        val m = ModelCatalog.byId(id) ?: return Result.failure()
        val mm = app.graph.models
        suspend fun status(s: ModelStatus, msg: String, bytes: Long = 0, path: String? = null, sha: String? = null) =
            db.models().upsert(ModelEntity(id, s.name, path, sha, bytes, if (s == ModelStatus.INSTALLED) System.currentTimeMillis() else null, null, msg))
        if (!ModelCatalog.hostAllowed(m.url)) { status(ModelStatus.FAILED, "untrusted host"); return Result.failure() }
        runCatching { setForeground(app.graph.notifications.foregroundInfo(app.graph.notifications.text(studio.unwritten.app.R.string.notif_downloading, m.name))) }
        return try {
            val expectedSha = m.hfRepo?.let { publishedSha(it, m.hfFile!!) }
            val part = File(mm.dir, "$id.part")
            status(ModelStatus.DOWNLOADING, "starting", part.length())
            val total = download(m.url, part) { done, len -> setProgress(workDataOf("done" to done, "total" to len)) }
            status(ModelStatus.VERIFYING, "verifying", total)
            val sha = ModelManager.sha256(part)
            if (expectedSha != null && !sha.equals(expectedSha, true)) { part.delete(); status(ModelStatus.FAILED, "SHA-256 mismatch: file rejected"); return Result.failure() }
            val target = mm.fileFor(m)
            if (m.format == "gguf") {
                val magic = ByteArray(4).also { b -> RandomAccessFile(part, "r").use { it.readFully(b) } }
                if (String(magic) != "GGUF") { part.delete(); status(ModelStatus.FAILED, "not a GGUF file"); return Result.failure() }
                target.delete(); check(part.renameTo(target))
            } else {
                extractTarBz2(part, target); part.delete()
            }
            status(ModelStatus.INSTALLED, if (expectedSha != null) "SHA-256 matches publisher" else "SHA-256 recorded on install ($sha)", total, target.absolutePath, sha)
            if (m.role != ModelRole.TTS && app.graph.settings.activeModelId == null) app.graph.settings.activeModelId = id
            Result.success()
        } catch (e: Exception) {
            status(ModelStatus.FAILED, e.message ?: e.toString())
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    /** Hugging Face publishes the LFS SHA-256 of each file in the repository tree API. */
    private fun publishedSha(repo: String, file: String): String? = runCatching {
        val c = URL("https://huggingface.co/api/models/$repo/tree/main").openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        val arr = Json.parseToJsonElement(c.inputStream.bufferedReader().readText()).jsonArray
        arr.map { it.jsonObject }.first { it["path"]?.jsonPrimitive?.content == file }["lfs"]!!.jsonObject["oid"]!!.jsonPrimitive.content
    }.getOrNull()

    private suspend fun download(url: String, part: File, progress: suspend (Long, Long) -> Unit): Long {
        var current = url
        var c: HttpURLConnection
        var redirects = 0
        while (true) {
            require(ModelCatalog.hostAllowed(current)) { "redirect to untrusted host: $current" }
            c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 30_000; c.readTimeout = 60_000
            if (part.length() > 0) c.setRequestProperty("Range", "bytes=${part.length()}-")
            val code = c.responseCode
            if (code in 300..399 && redirects++ < 8) { current = URL(URL(current), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
            if (code == 416) return part.length()
            require(code == 200 || code == 206) { "HTTP $code" }
            break
        }
        val append = c.responseCode == 206
        if (!append) part.delete()
        val total = (if (append) part.length() else 0L) + c.contentLengthLong.coerceAtLeast(0)
        RandomAccessFile(part, "rw").use { raf ->
            raf.seek(if (append) raf.length() else 0)
            c.inputStream.use { ins ->
                val buf = ByteArray(1 shl 20); var done = raf.filePointer; var last = 0L
                while (true) {
                    if (isStopped) throw IllegalStateException("cancelled")
                    val n = ins.read(buf); if (n < 0) break
                    raf.write(buf, 0, n); done += n
                    if (done - last > 16 shl 20) { progress(done, total); last = done }
                }
            }
        }
        if (total > 0) require(part.length() == total) { "incomplete download (${part.length()}/$total)" }
        return part.length()
    }

    private fun extractTarBz2(archive: File, targetDir: File) {
        val tmp = File(targetDir.parentFile, targetDir.name + ".extract").apply { deleteRecursively(); mkdirs() }
        TarArchiveInputStream(BZip2CompressorInputStream(FileInputStream(archive).buffered())).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                // strip the top-level folder and refuse path traversal or links
                val rel = e.name.substringAfter('/', e.name)
                if (rel.isEmpty() || e.isSymbolicLink || e.isLink) continue
                val out = File(tmp, rel).canonicalFile
                require(out.path.startsWith(tmp.canonicalPath)) { "unsafe archive entry ${e.name}" }
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); out.outputStream().use { tar.copyTo(it) } }
            }
        }
        targetDir.deleteRecursively(); check(tmp.renameTo(targetDir))
    }
}
