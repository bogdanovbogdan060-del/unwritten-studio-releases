package studio.unwritten.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.data.BenchmarkEntity
import studio.unwritten.app.device.BenchmarkResult
import studio.unwritten.app.device.Benchmarks
import studio.unwritten.app.llm.LlamaCppEngine
import studio.unwritten.app.models.ModelCatalog
import studio.unwritten.app.models.ModelRole
import studio.unwritten.app.models.ModelStatus
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.model.Role
import studio.unwritten.core.model.UsageKind
import studio.unwritten.core.model.UserProfile
import studio.unwritten.core.util.StudioJson
import studio.unwritten.app.device.DeviceProfiler

@Composable
fun ModelManagerScreen(graph: AppGraph, me: UserProfile) {
    val scope = rememberCoroutineScope()
    val models by graph.models.observe().collectAsStateWithLifecycle(emptyList())
    val benches by graph.db.benchmarks().observe().collectAsStateWithLifecycle(emptyList())
    val work by WorkManager.getInstance(graph.context).getWorkInfosByTagFlow("model").collectAsStateWithLifecycle(emptyList())
    var confirm by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var benchError by remember { mutableStateOf<String?>(null) }
    val benchFailed = stringResource(R.string.benchmark_failed).replace("%1\$s", "%s")
    fun renderBench(w: Int, h: Int) = scope.launchUi {
        busy = "render"; benchError = null
        try {
            val r = withContext(Dispatchers.Default) { Benchmarks(graph.context, graph.governor).render(w, h) }
            graph.db.benchmarks().insert(BenchmarkEntity(at = r.at, name = r.name, value = r.value, unit = r.unit, json = StudioJson.encodeToString(BenchmarkResult.serializer(), r)))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { benchError = benchFailed.format(userMessage(graph.context, e)) } finally { busy = null }
    }
    var active by remember { mutableStateOf(graph.settings.activeModelId) }
    val dev = graph.device
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle(stringResource(R.string.nav_models), stringResource(R.string.models_sub)) }
        item {
            SectionCard(stringResource(R.string.device_profile)) {
                KeyValue(stringResource(R.string.device_model), "${dev.manufacturer} ${dev.model}${if (dev.isGalaxyS24Fe) " (Galaxy S24 FE)" else ""}")
                KeyValue("SoC", "${dev.socManufacturer} ${dev.socModel}")
                KeyValue("Android", "${dev.androidVersion} (API ${dev.sdkInt})")
                KeyValue("RAM", "${dev.totalRamMb} MB"); KeyValue(stringResource(R.string.cpu_cores), "${dev.cpuCores} · max ${dev.cpuMaxFreqKHz.maxOrNull()?.div(1000) ?: 0} MHz")
                KeyValue("GPU", dev.gpuRenderer); KeyValue("Vulkan", stringResource(if (dev.vulkanSupported) R.string.yes else R.string.no))
                KeyValue(stringResource(R.string.h264_encoders), dev.avcEncoders.joinToString().ifBlank { "—" }); KeyValue(stringResource(R.string.encode_1080p), stringResource(if (dev.max1080pEncode) R.string.yes else R.string.no))
                KeyValue(stringResource(R.string.free_storage), "${dev.freeStorageMb / 1024} GB")
                val (ctx, threads) = DeviceProfiler.llmBudget(dev); KeyValue(stringResource(R.string.llm_context_threads), "$ctx / $threads")
            }
        }
        items(ModelCatalog.all.filter { m -> m.offered || models.any { it.id == m.id && it.status != ModelStatus.NOT_INSTALLED.name } }, key = { it.id }) { m ->
            val e = models.firstOrNull { it.id == m.id }
            val status = e?.status?.let { ModelStatus.valueOf(it) } ?: ModelStatus.NOT_INSTALLED
            val wi = work.firstOrNull { it.tags.contains("model-${m.id}") && it.state == WorkInfo.State.RUNNING }
            val compatible = dev.totalRamMb >= m.minRamMb
            SectionCard {
                Text(m.name, style = MaterialTheme.typography.titleMedium)
                Text(modelDescription(m.id, m.description), color = Muted, style = MaterialTheme.typography.bodyMedium)
                KeyValue(stringResource(R.string.size), "≈ %.2f GB".format(m.approxBytes / 1e9))
                KeyValue(stringResource(R.string.license), m.license)
                KeyValue(stringResource(R.string.languages), m.languages.joinToString { it.code })
                KeyValue(stringResource(R.string.compatibility), if (compatible) stringResource(R.string.compatible) else stringResource(R.string.incompatible), if (compatible) Ok else Danger)
                KeyValue(stringResource(R.string.status), modelStatusLabel(status) + (e?.message?.let { " · $it" } ?: ""), if (status == ModelStatus.INSTALLED) Ok else Muted)
                wi?.let { w -> val d = w.progress.getLong("done", 0); val t = w.progress.getLong("total", 0); if (t > 0) LinearProgressIndicator(progress = { d.toFloat() / t }, Modifier.fillMaxWidth(), color = Gold) }
                modelNote(m.id)?.let { Text(it, color = GoldLight, style = MaterialTheme.typography.bodyMedium) }
                RowCenter {
                    if (!m.offered) Text(stringResource(R.string.model_not_used_yet), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    if (m.offered && status != ModelStatus.INSTALLED && me.role == Role.ADMIN) TextButton({ confirm = m.id }) { Text(stringResource(R.string.download), color = Gold) }
                    if (status == ModelStatus.INSTALLED) {
                        if (m.role != ModelRole.TTS) TextButton({ graph.settings.activeModelId = m.id; active = m.id }) { Text(if (active == m.id) "✓ " + stringResource(R.string.active) else stringResource(R.string.make_active), color = Gold) }
                        TextButton({ scope.launchUi { busy = "verify"; try { graph.models.verify(m.id) } finally { busy = null } } }) { Text(stringResource(R.string.verify), color = Gold) }
                        if (me.role == Role.ADMIN) TextButton({ scope.launchUi { graph.models.remove(m.id) } }) { Text(stringResource(R.string.remove), color = Danger) }
                        if (m.role != ModelRole.TTS) TextButton({
                            scope.launchUi {
                                busy = m.id
                                try {
                                    val f = graph.models.installedFile(m.id)!!
                                    val (ctx, th) = DeviceProfiler.llmBudget(dev)
                                    val eng = LlamaCppEngine.load(f, ctx, th)
                                    val r = Benchmarks(graph.context, graph.governor).llm(eng); eng.close()
                                    graph.db.benchmarks().insert(BenchmarkEntity(at = r.at, name = r.name, value = r.value, unit = r.unit, json = StudioJson.encodeToString(BenchmarkResult.serializer(), r)))
                                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { benchError = benchFailed.format(userMessage(graph.context, e)) } finally { busy = null }
                            }
                        }) { Text(stringResource(R.string.run_benchmark), color = Gold) }
                    }
                }
            }
        }
        item {
            SectionCard(stringResource(R.string.benchmarks_title)) {
                RowCenter {
                    TextButton({ renderBench(1920, 1080) }, enabled = busy == null) { Text(stringResource(R.string.render_n, "1080p"), color = Gold) }
                    TextButton({ renderBench(1280, 720) }, enabled = busy == null) { Text(stringResource(R.string.render_n, "720p"), color = Gold) }
                }
                if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
                ErrorText(benchError)
                benches.forEach { b -> KeyValue(b.name, "%.2f %s".format(b.value, b.unit)) }
            }
        }
    }
    confirm?.let { id ->
        val m = ModelCatalog.byId(id)!!
        AlertDialog(onDismissRequest = { confirm = null },
            confirmButton = { TextButton({ graph.models.download(id); confirm = null }) { Text(stringResource(R.string.download), color = Gold) } },
            dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(m.name) }, text = { Text(stringResource(R.string.download_confirm, "≈ %.2f GB".format(m.approxBytes / 1e9)) + "\n\n${m.license}\n${m.url}") })
    }
}

@Composable
fun UsageScreen(graph: AppGraph, me: UserProfile) {
    val usage by graph.db.usage().observeRecent().collectAsStateWithLifecycle(emptyList())
    val errors by graph.db.errors().observe().collectAsStateWithLifecycle(emptyList())
    val (from, to) = remember { graph.users.monthRange(System.currentTimeMillis()) }
    val mine = usage.filter { me.role == Role.ADMIN || it.userId == me.id }
    val month = mine.filter { it.at in from until to }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle(stringResource(R.string.nav_usage), stringResource(R.string.local_only_note)) }
        item {
            SectionCard(stringResource(R.string.this_month)) {
                KeyValue(stringResource(R.string.videos_started), month.count { it.kind == UsageKind.VIDEO_STARTED.name && it.userId == me.id }.toString())
                KeyValue(stringResource(R.string.monthly_quota), me.monthlyVideoQuota?.toString() ?: stringResource(R.string.unlimited))
                KeyValue(stringResource(R.string.status_completed), month.count { it.kind == UsageKind.VIDEO_COMPLETED.name }.toString(), Ok)
                KeyValue(stringResource(R.string.status_failed), month.count { it.kind == UsageKind.VIDEO_FAILED.name }.toString(), Danger)
                KeyValue(stringResource(R.string.compute_time), stringResource(R.string.hours_n, "%.1f".format(month.filter { it.kind == UsageKind.COMPUTE_SECONDS.name }.sumOf { it.amount } / 3600)))
                Text(stringResource(R.string.budget_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        item { Text(stringResource(R.string.errors), style = MaterialTheme.typography.titleLarge) }
        items(errors.filter { me.role == Role.ADMIN || it.userId == me.id }.take(50)) { e ->
            SectionCard {
                Text("${e.code} · ${e.stage ?: ""}", color = Danger)
                Text(errorExplanation(e.code))
                Text(e.message, color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun modelStatusLabel(s: ModelStatus) = stringResource(when (s) {
    ModelStatus.INSTALLED -> R.string.installed; ModelStatus.NOT_INSTALLED -> R.string.not_installed
    ModelStatus.DOWNLOADING -> R.string.downloading; else -> R.string.model_status_other
})

@Composable
private fun modelDescription(id: String, fallback: String): String = when (id) {
    "qwen3-4b-instruct-2507-q4km" -> stringResource(R.string.model_desc_qwen4b)
    "llama-3.2-3b-instruct-q4km" -> stringResource(R.string.model_desc_llama3b)
    "qwen3-1.7b-q4km" -> stringResource(R.string.model_desc_qwen17)
    "kokoro-multi-lang-v1_0" -> stringResource(R.string.model_desc_kokoro)
    "vits-piper-de_DE-thorsten-high" -> stringResource(R.string.model_desc_piper_de)
    "vits-piper-es_ES-davefx-medium" -> stringResource(R.string.model_desc_piper_es)
    else -> fallback
}

@Composable
private fun modelNote(id: String): String? = when (id) {
    "llama-3.2-3b-instruct-q4km" -> stringResource(R.string.model_note_llama)
    "qwen3-1.7b-q4km" -> stringResource(R.string.model_note_qwen17)
    else -> null
}
