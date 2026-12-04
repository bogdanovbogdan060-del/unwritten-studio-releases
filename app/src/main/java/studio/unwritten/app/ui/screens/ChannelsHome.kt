package studio.unwritten.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.models.ModelCatalog
import studio.unwritten.app.models.ModelStatus
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.Channel
import studio.unwritten.core.channels.CharacterMode
import studio.unwritten.core.model.*

/** "My YouTube Channels": every channel as a card, plus what is being produced right now. */
@Composable
fun ChannelsHomeScreen(graph: AppGraph, me: UserProfile, openChannel: (String) -> Unit, createChannel: () -> Unit, newVideo: (String) -> Unit, openProject: (String) -> Unit) {
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val active by graph.channels.active.collectAsStateWithLifecycle()
    val library by graph.characters.items.collectAsStateWithLifecycle()
    val models by graph.models.observe().collectAsStateWithLifecycle(emptyList())
    val live by graph.progress.collectAsStateWithLifecycle()
    // Only for the per-channel counts on each channel card; projects themselves are listed per channel.
    val projects = rememberProjects(graph, me, everyChannel = true)
    val scope = rememberCoroutineScope()
    var menuFor by remember { mutableStateOf<Channel?>(null) }
    var duplicateOf by remember { mutableStateOf<Channel?>(null) }
    var deleteOf by remember { mutableStateOf<Channel?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val writerInstalled = models.any { m -> m.status == ModelStatus.INSTALLED.name && ModelCatalog.byId(m.id)?.role?.name?.startsWith("WRITER") == true }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle(stringResource(R.string.my_channels), stringResource(R.string.my_channels_sub)) }
        if (!writerInstalled) item { SectionCard { Text(stringResource(R.string.no_model_warning), color = GoldLight) } }
        if (live.projectId != null) item {
            SectionCard(stringResource(R.string.current_activity), Modifier.clickable { live.projectId?.let(openProject) }) {
                live.stage?.let { Text(stageLabel(it), style = MaterialTheme.typography.titleMedium) }
                if (live.message.isNotBlank()) Text(live.message, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                live.paused?.let { Text(errorExplanation(it), color = GoldLight) }
                // Stage-based progress (completed stages / total), never an invented percentage.
                live.stage?.let { LinearProgressIndicator(progress = { (it.ordinal + 0.5f) / Stage.entries.size }, Modifier.fillMaxWidth(), color = Gold) }
            }
        }
        item { GoldButton(stringResource(R.string.create_channel), Modifier.fillMaxWidth(), onClick = createChannel) }
        if (channels.isEmpty()) item {
            EmptyState(Icons.Filled.Tv, stringResource(R.string.no_channels_title), stringResource(R.string.no_channels), stringResource(R.string.create_channel), createChannel)
        }
        items(channels, key = { it.id }) { ch ->
            val mine = projects.filter { it.settings.channelId == ch.id }
            val last = (mine.maxOfOrNull { it.createdAt } ?: ch.updatedAt).coerceAtLeast(ch.updatedAt)
            ChannelCard(graph, ch, isActive = ch.id == active?.id, videos = mine.count { it.status == ProjectStatus.COMPLETED }, projects = mine.size,
                lastActivity = last, characterName = when (ch.character.mode) {
                    CharacterMode.REFERENCE_IMAGE -> library.firstOrNull { it.id == ch.character.libraryId }?.name ?: stringResource(R.string.no_character_assigned)
                    else -> characterModeLabel(ch.character.mode)
                },
                open = { scope.launchUi { graph.channels.setActive(ch.id); openChannel(ch.id) } },
                newVideo = { scope.launchUi { graph.channels.setActive(ch.id); newVideo(ch.id) } },
                menu = { menuFor = ch })
        }
        item { message?.let { SuccessText(it) } }
    }

    menuFor?.let { ch ->
        AlertDialog(onDismissRequest = { menuFor = null }, containerColor = Charcoal, title = { Text(ch.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    TextButton({ menuFor = null; scope.launchUi { graph.channels.setActive(ch.id); openChannel(ch.id) } }) { Icon(Icons.Filled.Edit, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.edit_channel)) }
                    TextButton({ menuFor = null; duplicateOf = ch }) { Icon(Icons.Filled.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.duplicate_channel)) }
                    TextButton({ menuFor = null; deleteOf = ch }) { Icon(Icons.Filled.Delete, null, tint = Danger); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.delete_channel), color = Danger) }
                }
            },
            confirmButton = { TextButton({ menuFor = null }) { Text(stringResource(R.string.close), color = Ivory) } })
    }
    duplicateOf?.let { ch ->
        val copyName = stringResource(R.string.copy_of, ch.name)
        var name by remember(ch.id) { mutableStateOf(copyName) }
        val done = stringResource(R.string.channel_duplicated)
        AlertDialog(onDismissRequest = { duplicateOf = null }, containerColor = Charcoal, title = { Text(stringResource(R.string.duplicate_channel)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text(stringResource(R.string.duplicate_explain), color = Muted)
                    OutlinedTextField(name, { name = it.take(80) }, label = { Text(stringResource(R.string.channel_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton({ duplicateOf = null; scope.launchUi { graph.channels.duplicate(ch.id, name); message = done } }, enabled = name.isNotBlank()) { Text(stringResource(R.string.duplicate), color = Gold) } },
            dismissButton = { TextButton({ duplicateOf = null }) { Text(stringResource(R.string.cancel), color = Ivory) } })
    }
    deleteOf?.let { ch ->
        val n = projects.count { it.settings.channelId == ch.id }
        ConfirmDialog(stringResource(R.string.delete_channel_q, ch.name), stringResource(R.string.delete_channel_explain, n), stringResource(R.string.delete),
            onDismiss = { deleteOf = null }) { deleteOf = null; scope.launchUi { graph.channels.delete(ch.id) } }
    }
}

@Composable
private fun ChannelCard(graph: AppGraph, ch: Channel, isActive: Boolean, videos: Int, projects: Int, lastActivity: Long, characterName: String,
                        open: () -> Unit, newVideo: () -> Unit, menu: () -> Unit) {
    val banner = rememberFileBitmap(graph.channels.bannerFile(ch), 900)
    Card(Modifier.fillMaxWidth().clickable(onClick = open), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Charcoal, contentColor = Ivory),
        border = androidx.compose.foundation.BorderStroke(if (isActive) 2.dp else 1.dp, if (isActive) Gold else Outline)) {
        if (banner != null) Image(banner.asImageBitmap(), null, Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)), contentScale = ContentScale.Crop)
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                ChannelAvatar(graph, ch, 52.dp)
                Column(Modifier.weight(1f)) {
                    Text(ch.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(ch.category.ifBlank { stringResource(R.string.no_category) }, color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (isActive) StatusChip(stringResource(R.string.active), Gold)
                IconButton(menu) { Icon(Icons.Filled.MoreVert, stringResource(R.string.channel_actions), tint = Muted) }
            }
            KeyValue(stringResource(R.string.content_language), ch.language.nativeName)
            KeyValue(stringResource(R.string.channel_character), characterName)
            KeyValue(stringResource(R.string.narration_voice), voiceSummary(ch))
            KeyValue(stringResource(R.string.videos_made), stringResource(R.string.videos_count, videos, projects))
            KeyValue(stringResource(R.string.last_activity), formatDate(lastActivity))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                GoldButton(stringResource(R.string.new_video), Modifier.weight(1f), onClick = newVideo)
                QuietButton(stringResource(R.string.open_channel), Modifier.weight(1f), onClick = open)
            }
        }
    }
}
