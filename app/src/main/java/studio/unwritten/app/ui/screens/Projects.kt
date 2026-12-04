package studio.unwritten.app.ui.screens

import android.content.Intent
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.filled.Folder
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.app.work.JobStatus
import studio.unwritten.core.metadata.VideoMetadata
import studio.unwritten.core.model.*
import studio.unwritten.core.thumbnail.ThumbnailVariant
import java.io.File

/**
 * The active channel's projects, reloaded whenever the queue or the active channel changes (projects are files,
 * jobs are in Room). Channels are separate workspaces: no list ever mixes projects of different channels.
 */
@Composable
fun rememberProjects(graph: AppGraph, me: UserProfile, everyChannel: Boolean = false): List<Project> {
    val jobs by graph.db.jobs().observe().collectAsStateWithLifecycle(emptyList())
    val active by graph.channels.active.collectAsStateWithLifecycle()
    var list by remember { mutableStateOf(emptyList<Project>()) }
    LaunchedEffect(jobs, active?.id) {
        val channelId = active?.id
        list = if (channelId == null && !everyChannel) emptyList() else withContext(Dispatchers.IO) {
            graph.store.listProjects().filter { (me.role == Role.ADMIN || it.ownerUserId == me.id) && (everyChannel || it.settings.channelId == channelId) }
        }
    }
    return list
}

/** Projects of the active channel. Picking another channel here switches the active workspace. */
@Composable
fun ProjectsScreen(graph: AppGraph, me: UserProfile, open: (String) -> Unit) {
    val projects = rememberProjects(graph, me)
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val active by graph.channels.active.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val names = channels.associate { it.id to it.name }
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
    TabRow(selectedTabIndex = tab, containerColor = Charcoal, contentColor = Gold) {
        Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.nav_projects)) })
        Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.nav_queue)) })
    }
    if (tab == 1) { QueueScreen(graph, me, open); return@Column }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle(stringResource(R.string.nav_projects), (active?.name?.let { "$it · " } ?: "") + stringResource(R.string.projects_count, projects.size)) }
        if (channels.size > 1) item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                channels.forEach { ch -> FilterChip(active?.id == ch.id, { if (active?.id != ch.id) scope.launchUi { graph.channels.setActive(ch.id) } }, label = { Text(ch.name, maxLines = 1) }) }
            }
        }
        if (projects.isEmpty()) item { EmptyState(androidx.compose.material.icons.Icons.Filled.Folder, stringResource(R.string.no_videos_yet), stringResource(R.string.no_videos_hint)) }
        items(projects, key = { it.id }) { p ->
            val (label, color) = projectStatusLabel(p.status)
            SectionCard(modifier = Modifier.clickable { open(p.id) }) {
                Text(p.title ?: p.topic, style = MaterialTheme.typography.titleLarge)
                Text(channelLabel(p, names), color = GoldLight, style = MaterialTheme.typography.labelLarge)
                RowCenter { StatusChip(label, color); Text("${p.settings.language.nativeName} · ${p.settings.resolution.height}p", color = Muted) }
                val done = p.stages.count { it.status == StageStatus.DONE }
                LinearProgressIndicator(progress = { done.toFloat() / p.stages.size }, Modifier.fillMaxWidth(), color = Gold)
            }
        }
    }
}
}

/** A project's channel: its current name, or the name it had when the video was made if the channel was deleted. */
@Composable
fun channelLabel(p: Project, names: Map<String, String>): String = when (val id = p.settings.channelId) {
    null -> stringResource(R.string.no_channel_projects)
    else -> names[id] ?: (p.settings.channelName.ifBlank { "?" } + " · " + stringResource(R.string.channel_deleted))
}

@Composable
fun ProjectDetailScreen(graph: AppGraph, me: UserProfile, id: String, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val jobs by graph.db.jobs().observe().collectAsStateWithLifecycle(emptyList())
    val live by graph.progress.collectAsStateWithLifecycle()
    var project by remember { mutableStateOf<Project?>(null) }
    var report by remember { mutableStateOf<QualityReport?>(null) }
    var meta by remember { mutableStateOf<VideoMetadata?>(null) }
    var thumbs by remember { mutableStateOf<List<ThumbnailVariant>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(jobs, live) {
        withContext(Dispatchers.IO) {
            project = graph.store.loadProject(id)
            report = graph.store.load(id, "quality.json", QualityReport.serializer())
            meta = graph.store.load(id, "metadata.json", VideoMetadata.serializer())
            thumbs = graph.store.load(id, "thumbnails.json", ListSerializer(ThumbnailVariant.serializer())) ?: emptyList()
        }
    }
    val p = project ?: return
    val activeChannel by graph.channels.active.collectAsStateWithLifecycle()
    // A project is only opened and changed inside its own channel workspace.
    if (p.settings.channelId != activeChannel?.id) {
        val owner = graph.channels.channels.collectAsStateWithLifecycle().value.firstOrNull { it.id == p.settings.channelId }
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenTitle(p.title ?: p.topic)
            Text(stringResource(R.string.project_other_channel, owner?.name ?: p.settings.channelName), color = GoldLight, modifier = Modifier.testTag("other_channel_notice"))
            if (owner != null) GoldButton(stringResource(R.string.switch_to_channel, owner.name), Modifier.fillMaxWidth()) { scope.launchUi { graph.channels.setActive(owner.id) } }
            TextButton(back) { Text(stringResource(R.string.back), color = Muted) }
        }
        return
    }
    val job = jobs.firstOrNull { it.projectId == id }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle(p.title ?: p.topic, p.topic) }
        item {
            val channels by graph.channels.channels.collectAsStateWithLifecycle()
            val v = p.settings
            Text("${stringResource(R.string.channel)}: ${channelLabel(p, channels.associate { it.id to it.name })} · ${v.language.nativeName} · ${v.voiceId.substringAfter(':')} %.2f×".format(v.voiceSpeed), color = GoldLight)
        }
        item {
            RowCenter {
                val (l, c) = projectStatusLabel(p.status); StatusChip(l, c)
                when (job?.status) {
                    JobStatus.RUNNING.name, JobStatus.QUEUED.name -> TextButton({ scope.launchUi { graph.queue.pause(id) } }) { Text(stringResource(R.string.pause), color = Gold) }
                    JobStatus.PAUSED.name -> TextButton({ scope.launchUi { graph.queue.resume(id) } }) { Text(stringResource(R.string.resume), color = Gold) }
                    JobStatus.FAILED.name -> TextButton({ scope.launchUi { graph.queue.retry(id) } }) { Text(stringResource(R.string.retry), color = Gold) }
                    else -> {}
                }
                if (p.status != ProjectStatus.COMPLETED && job?.status != JobStatus.CANCELLED.name) TextButton({ scope.launchUi { graph.queue.cancel(id) } }) { Text(stringResource(R.string.cancel), color = Muted) }
                TextButton({ confirmDelete = true }) { Text(stringResource(R.string.delete), color = Danger) }
            }
        }
        item {
            SectionCard(stringResource(R.string.stages)) {
                p.stages.forEach { r ->
                    val color = when (r.status) { StageStatus.DONE -> Ok; StageStatus.RUNNING -> Gold; StageStatus.FAILED -> Danger; else -> Muted }
                    Column {
                        RowCenter { Text(if (r.status == StageStatus.DONE) "✓" else if (r.status == StageStatus.FAILED) "✕" else "•", color = color); Text(stageLabel(r.stage), color = color) }
                        if (r.note.isNotBlank()) Text(r.note, color = Muted, style = MaterialTheme.typography.bodyMedium)
                        if (r.status == StageStatus.RUNNING && live.projectId == id && live.stage == r.stage) Text(live.message, color = GoldLight, style = MaterialTheme.typography.bodyMedium)
                        r.error?.let { e ->
                            Text("${e.code}: ${errorExplanation(e.code)}", color = Danger)
                            Text(e.message, color = Muted, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        report?.let { rep ->
            item {
                SectionCard(stringResource(R.string.quality)) {
                    rep.areaScores().forEach { a -> KeyValue(a.area.name, "${a.score}/100 · ${a.checksPassed}/${a.checksRun}", if (a.critical > 0) Danger else if (a.score >= 80) Ok else GoldLight) }
                    if (rep.warnings.isNotEmpty()) Text(stringResource(R.string.warnings), color = GoldLight)
                    rep.warnings.take(12).forEach { w -> Text("• ${w.name}: ${w.detail}", color = Muted, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        if (thumbs.isNotEmpty()) item {
            SectionCard(stringResource(R.string.stage_THUMBNAIL)) {
                thumbs.forEach { t ->
                    val bmp = remember(t.path) { android.graphics.BitmapFactory.decodeFile(t.path) }
                    if (bmp != null) Image(bmp.asImageBitmap(), t.concept, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    Text(stringResource(R.string.thumb_stats, t.concept, "%.1f".format(t.smallTextContrast), "%.0f".format(t.score)), color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        meta?.let { m ->
            item {
                SectionCard(stringResource(R.string.stage_METADATA)) {
                    Text(stringResource(R.string.metadata_approval), color = GoldLight)
                    m.titles.forEach { Text("• $it") }
                    Text(m.description, color = Muted)
                    Text(m.chapters, color = Ivory)
                    if (!m.approvedByUser) GoldButton(stringResource(R.string.approve), Modifier.fillMaxWidth()) {
                        scope.launchUi { withContext(Dispatchers.IO) { graph.store.save(id, "metadata.json", VideoMetadata.serializer(), m.copy(approvedByUser = true)) }; meta = m.copy(approvedByUser = true) }
                    } else StatusChip(stringResource(R.string.approved), Ok)
                }
            }
        }
        item {
            SectionCard(stringResource(R.string.logs)) {
                val log = remember(jobs) { runCatching { graph.store.file(id, "production.log").readLines().takeLast(25) }.getOrDefault(emptyList()) }
                log.forEach { Text(it, color = Muted, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        confirmButton = { TextButton({
            confirmDelete = false
            // Runs on the application scope: leaving this screen must not cut a deletion off halfway.
            val work = graph.appScope.async { graph.queue.cancel(id); graph.db.jobs().delete(id); graph.store.deleteProject(id, confirmedByUser = true) }
            scope.launchUi { work.await(); back() }
        }) { Text(stringResource(R.string.delete), color = Danger) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        text = { Text(stringResource(R.string.confirm_delete)) })
}

@Composable
fun QueueScreen(graph: AppGraph, me: UserProfile, open: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val jobs by graph.db.jobs().observe().collectAsStateWithLifecycle(emptyList())
    val channelProjects = rememberProjects(graph, me).map { it.id }.toSet()
    val mine = jobs.filter { me.role == Role.ADMIN || it.userId == me.id }.filter { it.status != JobStatus.COMPLETED.name && it.projectId in channelProjects }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle(stringResource(R.string.nav_queue), stringResource(R.string.queue_sub)) }
        if (mine.isEmpty()) item { Text(stringResource(R.string.queue_empty), color = Muted) }
        items(mine, key = { it.projectId }) { j ->
            SectionCard(modifier = Modifier.clickable { open(j.projectId) }) {
                Text(j.topic, style = MaterialTheme.typography.titleMedium)
                RowCenter {
                    StatusChip(stringResource(when (j.status) {
                        JobStatus.QUEUED.name -> R.string.status_queued; JobStatus.RUNNING.name -> R.string.status_running; JobStatus.PAUSED.name -> R.string.status_paused
                        JobStatus.COMPLETED.name -> R.string.status_completed; JobStatus.FAILED.name -> R.string.status_failed; else -> R.string.status_cancelled
                    }), when (j.status) { JobStatus.RUNNING.name -> Gold; JobStatus.FAILED.name -> Danger; else -> Muted })
                    j.currentStage?.let { s -> runCatching { Stage.valueOf(s) }.getOrNull()?.let { Text(stageLabel(it), color = Muted) } }
                }
                j.errorCode?.let { Text("$it: ${errorExplanation(it)}", color = Danger, style = MaterialTheme.typography.bodyMedium) }
                RowCenter {
                    when (j.status) {
                        JobStatus.FAILED.name -> TextButton({ scope.launchUi { graph.queue.retry(j.projectId) } }) { Text(stringResource(R.string.retry), color = Gold) }
                        JobStatus.PAUSED.name, JobStatus.CANCELLED.name -> TextButton({ scope.launchUi { graph.queue.resume(j.projectId) } }) { Text(stringResource(R.string.resume), color = Gold) }
                        else -> TextButton({ scope.launchUi { graph.queue.pause(j.projectId) } }) { Text(stringResource(R.string.pause), color = Gold) }
                    }
                }
            }
        }
    }
}

@Composable
fun VideoLibraryScreen(graph: AppGraph, me: UserProfile) {
    val ctx = LocalContext.current
    val done = rememberProjects(graph, me).filter { it.status == ProjectStatus.COMPLETED }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle(stringResource(R.string.nav_videos)) }
        items(done, key = { it.id }) { p ->
            val mp4 = graph.store.file(p.id, "final.mp4")
            SectionCard {
                Text(p.title ?: p.topic, style = MaterialTheme.typography.titleLarge)
                Text("${"%.1f".format(mp4.length() / 1_048_576.0)} MB · ${p.settings.resolution}", color = Muted)
                RowCenter {
                    fun uri(f: File) = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                    TextButton({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(mp4), "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure(UiErrors::report) }) { Text(stringResource(R.string.open), color = Gold) }
                    TextButton({ runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri(mp4)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }.onFailure(UiErrors::report) }) { Text(stringResource(R.string.share), color = Gold) }
                }
            }
        }
    }
}
