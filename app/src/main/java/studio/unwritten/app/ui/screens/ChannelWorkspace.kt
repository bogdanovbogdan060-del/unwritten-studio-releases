package studio.unwritten.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.Channel
import studio.unwritten.core.character.CharacterKind
import studio.unwritten.core.model.*

private enum class WsSection(val label: Int) {
    OVERVIEW(R.string.ws_overview), VIDEOS(R.string.ws_videos), CHARACTER(R.string.ws_character), VOICE(R.string.ws_voice),
    BRANDING(R.string.ws_branding), CONTENT(R.string.ws_content), PRODUCTION(R.string.ws_production), HISTORY(R.string.ws_history)
}

/**
 * One channel's workspace. Edits are made on a draft and saved explicitly (logo and banner uploads are saved
 * at once). Everything here belongs to this channel only.
 */
@Composable
fun ChannelWorkspaceScreen(graph: AppGraph, me: UserProfile, channelId: String, back: () -> Unit, newVideo: (String) -> Unit, openProject: (String) -> Unit,
                           openVoice: (String) -> Unit, openCharacter: (String) -> Unit, openCharacters: () -> Unit) {
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val active by graph.channels.active.collectAsStateWithLifecycle()
    val saved = channels.firstOrNull { it.id == channelId }
    if (saved == null) {
        Column(Modifier.padding(Space.l)) { EmptyState(Icons.Filled.Tv, stringResource(R.string.channel_not_found), "", stringResource(R.string.back), back) }
        return
    }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var section by rememberSaveable { mutableStateOf(WsSection.OVERVIEW) }
    // The draft survives logo/banner uploads (saved immediately); those fields always come from the stored channel.
    var draft by remember(saved.id) { mutableStateOf(saved) }
    val dirty = draft.copy(logoFile = saved.logoFile, bannerFile = saved.bannerFile, updatedAt = saved.updatedAt) != saved
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var duplicate by remember { mutableStateOf(false) }
    var newCharacter by remember { mutableStateOf(false) }
    val projects = rememberProjects(graph, me).filter { it.settings.channelId == saved.id }
    val savedMsg = stringResource(R.string.channel_saved)
    val dupMsg = stringResource(R.string.channel_duplicated)

    fun run(block: suspend () -> Unit) {
        busy = true; error = null; info = null
        scope.launchUi { try { block() } catch (e: Exception) { error = e.message ?: e.toString() } finally { busy = false } }
    }
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) run { graph.channels.setLogo(saved.id, uri) } }
    val pickBanner = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) run { graph.channels.setBanner(saved.id, uri) } }
    val imageOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    LaunchedEffect(saved.id) { if (active?.id != saved.id) graph.channels.setActive(saved.id) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = Space.s, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Filled.ArrowBack, stringResource(R.string.back), tint = Gold) }
            ChannelAvatar(graph, saved, 36.dp)
            Spacer(Modifier.width(Space.s))
            Text(saved.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            WsSection.entries.forEach { s -> FilterChip(section == s, { section = s }, label = { Text(stringResource(s.label)) }) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            ErrorText(error); SuccessText(info)
            when (section) {
                WsSection.OVERVIEW -> {
                    val banner = rememberFileBitmap(graph.channels.bannerFile(saved), 900)
                    if (banner != null) Image(banner.asImageBitmap(), stringResource(R.string.channel_banner), Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            ChannelAvatar(graph, saved, 64.dp)
                            Column(Modifier.weight(1f)) {
                                Text(saved.name, style = MaterialTheme.typography.headlineSmall)
                                Text(saved.category.ifBlank { stringResource(R.string.no_category) }, color = Muted)
                            }
                        }
                        if (saved.description.isNotBlank()) Text(saved.description, color = Muted)
                        KeyValue(stringResource(R.string.content_language), saved.language.nativeName)
                        KeyValue(stringResource(R.string.narration_voice), voiceSummary(saved))
                        KeyValue(stringResource(R.string.videos_made), stringResource(R.string.videos_count, projects.count { it.status == ProjectStatus.COMPLETED }, projects.size))
                        KeyValue(stringResource(R.string.last_activity), formatDate(maxOf(saved.updatedAt, projects.maxOfOrNull { it.createdAt } ?: 0L)))
                    }
                    GoldButton(stringResource(R.string.create_new_video), Modifier.fillMaxWidth()) { newVideo(saved.id) }
                    WsSection.entries.drop(1).forEach { s -> SettingsRow(null, stringResource(s.label)) { section = s } }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        QuietButton(stringResource(R.string.duplicate_channel), Modifier.weight(1f)) { duplicate = true }
                        OutlinedButton({ confirmDelete = true }, Modifier.weight(1f).heightIn(min = 48.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = Danger)) { Text(stringResource(R.string.delete_channel)) }
                    }
                }
                WsSection.VIDEOS -> {
                    GoldButton(stringResource(R.string.create_new_video), Modifier.fillMaxWidth()) { newVideo(saved.id) }
                    if (projects.isEmpty()) EmptyState(Icons.Filled.Movie, stringResource(R.string.no_videos_yet), stringResource(R.string.no_videos_hint))
                    projects.forEach { p ->
                        val (label, color) = projectStatusLabel(p.status)
                        SectionCard(modifier = Modifier.clickable { openProject(p.id) }) {
                            Text(p.title ?: p.topic, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            RowCenter { StatusChip(label, color); Text("${p.settings.language.nativeName} · ${formatDate(p.createdAt)}", color = Muted, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
                WsSection.CHARACTER -> SectionCard(stringResource(R.string.channel_character)) {
                    CharacterAssignment(graph, draft, { draft = it }, openCharacter, createCharacter = { newCharacter = true })
                    PresenterPreview(graph, draft)
                    TextButton(openCharacters) { Text(stringResource(R.string.open_character_library), color = Gold) }
                    Text(stringResource(R.string.character_privacy), color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
                WsSection.VOICE -> SectionCard(stringResource(R.string.voice_settings)) {
                    Language.entries.forEach { l -> KeyValue(l.nativeName, voiceSummary(saved, l)) }
                    GoldButton(stringResource(R.string.open_voice_settings), Modifier.fillMaxWidth()) { openVoice(saved.id) }
                }
                WsSection.BRANDING -> {
                    SectionCard(stringResource(R.string.logo_and_banner)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            ChannelAvatar(graph, saved, 64.dp)
                            Column {
                                TextButton({ pickLogo.launch(imageOnly) }) { Text(stringResource(if (saved.logoFile == null) R.string.upload_logo else R.string.replace_logo), color = Gold) }
                                if (saved.logoFile != null) TextButton({ run { graph.channels.removeLogo(saved.id) } }) { Text(stringResource(R.string.remove_logo), color = Danger) }
                            }
                        }
                        val banner = rememberFileBitmap(graph.channels.bannerFile(saved), 900)
                        if (banner != null) Image(banner.asImageBitmap(), stringResource(R.string.channel_banner), Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                        Row {
                            TextButton({ pickBanner.launch(imageOnly) }) { Text(stringResource(if (saved.bannerFile == null) R.string.upload_banner else R.string.replace_banner), color = Gold) }
                            if (saved.bannerFile != null) TextButton({ run { graph.channels.removeBanner(saved.id) } }) { Text(stringResource(R.string.remove_banner), color = Danger) }
                        }
                    }
                    SectionCard(stringResource(R.string.step_branding)) { BrandingFields(draft) { draft = it } }
                }
                WsSection.CONTENT -> {
                    SectionCard(stringResource(R.string.step_identity)) { IdentityFields(draft) { draft = it } }
                    SectionCard(stringResource(R.string.step_content)) { ContentFields(draft) { draft = it } }
                }
                WsSection.PRODUCTION -> SectionCard(stringResource(R.string.step_production)) { ProductionFields(draft) { draft = it } }
                WsSection.HISTORY -> SectionCard(stringResource(R.string.ws_history)) {
                    val events = buildList {
                        add(saved.createdAt to stringResource(R.string.hist_created))
                        if (saved.updatedAt > saved.createdAt + 1000) add(saved.updatedAt to stringResource(R.string.hist_updated))
                        projects.forEach { p -> add(p.createdAt to stringResource(R.string.hist_video, p.title ?: p.topic, projectStatusLabel(p.status).first)) }
                    }.sortedByDescending { it.first }
                    events.forEach { (t, text) ->
                        Column { Text(formatDate(t), color = Muted, style = MaterialTheme.typography.labelSmall); Text(text, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            Spacer(Modifier.height(72.dp))
        }
        if (dirty) Surface(color = Charcoal) {
            Row(Modifier.fillMaxWidth().padding(Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                Text(stringResource(R.string.unsaved_changes), color = GoldLight, modifier = Modifier.weight(1f))
                TextButton({ draft = saved }) { Text(stringResource(R.string.discard_changes), color = Muted) }
                GoldButton(stringResource(R.string.save), enabled = draft.name.isNotBlank() && !busy) {
                    run { draft = graph.channels.update(saved.id) { cur -> draft.copy(logoFile = cur.logoFile, bannerFile = cur.bannerFile) }; info = savedMsg }
                }
            }
        }
    }

    if (confirmDelete) ConfirmDialog(stringResource(R.string.delete_channel_q, saved.name), stringResource(R.string.delete_channel_explain, projects.size), stringResource(R.string.delete),
        onDismiss = { confirmDelete = false }) { confirmDelete = false; run { graph.channels.delete(saved.id); back() } }
    if (duplicate) {
        val copyName = stringResource(R.string.copy_of, saved.name)
        NameDialog(stringResource(R.string.duplicate_channel), stringResource(R.string.channel_name), copyName, onDismiss = { duplicate = false }) { name ->
            duplicate = false; run { graph.channels.duplicate(saved.id, name); info = dupMsg }
        }
    }
    if (newCharacter) NameDialog(stringResource(R.string.create_character), stringResource(R.string.character_name), onDismiss = { newCharacter = false }) { name ->
        newCharacter = false
        run {
            val c = graph.characters.create(name, CharacterKind.TWO_D, saved.id)
            val updated = graph.channels.assignCharacter(saved.id, c.id)
            draft = draft.copy(character = updated.character)
            openCharacter(c.id)
        }
    }
}
