package studio.unwritten.app.ui.screens

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.render.AndroidRasterizer
import studio.unwritten.app.tts.TtsSlot
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.character.CharacterRenderer
import studio.unwritten.core.character.CharacterSpec
import studio.unwritten.core.edit.EditDecisionList
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.NarrationTrack
import studio.unwritten.core.pipeline.PipelineOrchestrator
import studio.unwritten.core.visual.Compositor
import studio.unwritten.core.visual.RenderContext
import studio.unwritten.core.visual.SceneRenderer
import java.io.File

@Composable
private fun ProjectPicker(graph: AppGraph, me: UserProfile, selected: String?, onSelect: (String?) -> Unit) {
    val projects = rememberProjects(graph, me)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        projects.forEach { p -> FilterChip(selected == p.id, { onSelect(p.id) }, label = { Text((p.title ?: p.topic).take(28)) }) }
    }
    // Only the active channel's projects; after a channel switch the previous channel's project is never kept open.
    LaunchedEffect(projects) { if (selected == null || projects.none { it.id == selected }) onSelect(projects.firstOrNull()?.id) }
}

@Composable
private fun MarkdownFileView(graph: AppGraph, me: UserProfile, title: String, file: String) {
    var pid by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(pid) { text = pid?.let { id -> withContext(Dispatchers.IO) { graph.store.file(id, file).takeIf { it.exists() }?.readText() } } ?: "—" }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle(title) }
        item { ProjectPicker(graph, me, pid) { pid = it } }
        // Render the markdown line by line with simple heading styles.
        items(text.lines()) { l ->
            when {
                l.startsWith("# ") -> Text(l.removePrefix("# "), style = MaterialTheme.typography.headlineSmall, color = Gold)
                l.startsWith("## ") -> Text(l.removePrefix("## "), style = MaterialTheme.typography.titleLarge, color = GoldLight)
                l.startsWith("### ") -> Text(l.removePrefix("### "), style = MaterialTheme.typography.titleMedium)
                l.isBlank() -> Spacer(Modifier.height(4.dp))
                else -> Text(l.replace("**", ""), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable fun ScriptStudioScreen(graph: AppGraph, me: UserProfile) = MarkdownFileView(graph, me, stringResource(R.string.nav_script), "script.md")
@Composable fun ResearchStudioScreen(graph: AppGraph, me: UserProfile) = MarkdownFileView(graph, me, stringResource(R.string.nav_research), "research_dossier.md")

@Composable
fun VisualStudioScreen(graph: AppGraph, me: UserProfile) {
    var pid by remember { mutableStateOf<String?>(null) }
    var edl by remember { mutableStateOf<EditDecisionList?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var at by remember { mutableStateOf<Scene?>(null) }
    LaunchedEffect(pid) { edl = pid?.let { withContext(Dispatchers.IO) { graph.store.load(it, "edl.json", EditDecisionList.serializer()) } }; preview = null }
    LaunchedEffect(at) {
        val e = edl ?: return@LaunchedEffect; val s = at ?: return@LaunchedEffect; val id = pid ?: return@LaunchedEffect
        preview = withContext(Dispatchers.Default) {
            val narr = graph.store.load(id, "narration.json", NarrationTrack.serializer()) ?: return@withContext null
            // The project's own presenter (its channel character copied in at creation), exactly as rendered in the video.
            val project = graph.store.loadProject(id) ?: return@withContext null
            val presenter = studio.unwritten.core.character.Presenters.of(project.settings, graph.settings.approvedCharacter())
            val comp = Compositor(e.scenes, RenderContext(presenter, PipelineOrchestrator.voiceEnergyFn(narr)), e.subtitles, project.settings.burnInSubtitles, project.settings.branding)
            val px = AndroidRasterizer(graph.fonts).render(960, 540) { c -> comp.drawFrame(c, s.startSec + minOf(2.5, s.durationSec * 0.6)) }
            Bitmap.createBitmap(px, 960, 540, Bitmap.Config.ARGB_8888)
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { ScreenTitle(stringResource(R.string.nav_visual)) }
        item { ProjectPicker(graph, me, pid) { pid = it } }
        item { preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(16f / 9f)) } }
        val scenes = edl?.scenes?.scenes ?: emptyList()
        item { if (scenes.isNotEmpty()) Text(stringResource(R.string.scenes_formats, scenes.size, scenes.map { it.format }.toSet().size), color = Muted) }
        items(scenes, key = { it.id }) { s ->
            Column(Modifier.fillMaxWidth().clickable { at = s }.padding(vertical = 4.dp)) {
                RowCenter { Text("%d:%02d".format(s.startSec.toInt() / 60, s.startSec.toInt() % 60), color = Gold); Text(s.format.name.lowercase().replace('_', ' ')); Text("%.1fs".format(s.durationSec), color = Muted) }
                Text(s.rationale, color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
