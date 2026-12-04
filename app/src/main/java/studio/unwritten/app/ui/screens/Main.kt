package studio.unwritten.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.tts.VoiceCatalog
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.Channel
import studio.unwritten.core.channels.CharacterMode
import studio.unwritten.core.model.*
import studio.unwritten.core.users.QuotaDecision

/** Production defaults for a new video of [ch] (the channel's saved production settings). */
fun channelBase(graph: AppGraph, ch: Channel?): ProductionSettings {
    val d = graph.settings.defaults
    val p = ch?.production ?: return d
    return d.copy(targetMinutes = ch.targetMinutes, resolution = p.resolution, burnInSubtitles = p.burnSubtitles, musicEnabled = p.music, sfxEnabled = p.sfx, reviewPasses = p.reviewPasses)
}

/**
 * New Video: channel → topic → language → confirm voice → generate. Voice, speed, character, branding,
 * instructions, pacing, length and production defaults all come from the channel; the optional advanced
 * settings only change this one video.
 */
@Composable
fun NewVideoScreen(graph: AppGraph, me: UserProfile, preselected: String?, openVoiceSettings: (String) -> Unit, openChannels: () -> Unit,
                   openCharacter: (String) -> Unit, onCreated: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val active by graph.channels.active.collectAsStateWithLifecycle()
    val library by graph.characters.items.collectAsStateWithLifecycle()
    var channelId by remember { mutableStateOf(preselected ?: active?.id) }
    LaunchedEffect(active?.id, channels) { if (channelId == null || channels.none { it.id == channelId }) channelId = active?.id }
    val channel = channels.firstOrNull { it.id == channelId }
    var topic by remember { mutableStateOf("") }
    var lang by remember(channel?.id) { mutableStateOf(channel?.language ?: Language.EN) }
    var s by remember(channel?.id) { mutableStateOf(channelBase(graph, channel)) }
    var catalog by remember { mutableStateOf<VoiceCatalog.Snapshot?>(null) }
    LaunchedEffect(Unit) { catalog = withContext(Dispatchers.IO) { VoiceCatalog.load(ctx, graph.models.dir) } }
    val voice = channel?.voice?.forLanguage(lang)
    val voiceProblem = voice?.let { voiceProblemText(it.voiceId, lang, it.speed, catalog) }
    val assigned = library.firstOrNull { it.id == channel?.character?.libraryId }
    val characterProblem = when {
        channel == null || channel.character.mode != CharacterMode.REFERENCE_IMAGE -> null
        channel.character.libraryId == null && channel.character.references.isEmpty() -> stringResource(R.string.no_character_assigned)
        channel.character.libraryId != null && assigned == null -> stringResource(R.string.character_deleted_assign_other)
        assigned != null && assigned.approved == null -> stringResource(R.string.character_needs_approval)
        else -> null
    }
    var advanced by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        ScreenTitle(stringResource(R.string.new_video), stringResource(R.string.new_video_sub))
        if (channels.isEmpty()) {
            EmptyState(Icons.Filled.Tv, stringResource(R.string.no_channels_title), stringResource(R.string.no_channels), stringResource(R.string.create_channel), openChannels)
            return@Column
        }
        SectionCard("1 · " + stringResource(R.string.channel)) {
            ChannelChooser(graph, channelId) { ch -> channelId = ch.id; scope.launchUi { graph.channels.setActive(ch.id) } }
            channel?.let { ch ->
                Text(stringResource(R.string.video_will_be_made_for, ch.name), style = MaterialTheme.typography.titleMedium)
                KeyValue(stringResource(R.string.channel_character), when (ch.character.mode) { CharacterMode.REFERENCE_IMAGE -> assigned?.name ?: "—"; else -> characterModeLabel(ch.character.mode) })
                KeyValue(stringResource(R.string.target_minutes), "%.0f".format(s.targetMinutes))
            }
        }
        SectionCard("2 · " + stringResource(R.string.topic_label)) {
            OutlinedTextField(topic, { topic = it.take(300) }, placeholder = { Text(stringResource(R.string.topic_hint)) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        }
        SectionCard("3 · " + stringResource(R.string.video_language)) {
            ChoiceChips(Language.entries, lang, { it.nativeName }) { lang = it }
        }
        SectionCard("4 · " + stringResource(R.string.confirm_voice)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(voice?.let { friendlyVoiceName(it.voiceId) } ?: "—", style = MaterialTheme.typography.titleMedium)
                    channel?.let { Text(voiceSummary(it, lang), color = Muted, style = MaterialTheme.typography.bodyMedium) }
                }
                TextButton({ channel?.let { openVoiceSettings(it.id) } }) { Text(stringResource(R.string.change), color = Gold) }
            }
            if (catalog == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
            voiceProblem?.let { ErrorText(stringResource(R.string.generate_blocked_voice, it)) }
        }
        characterProblem?.let { p ->
            SectionCard {
                ErrorText(p)
                assigned?.let { a -> TextButton({ openCharacter(a.id) }) { Text(stringResource(R.string.open_in_studio), color = Gold) } }
            }
        }
        TextButton({ advanced = !advanced }) { Text(stringResource(R.string.advanced) + if (advanced) " ▲" else " ▼", color = Gold) }
        if (advanced) SectionCard {
            Text(stringResource(R.string.advanced_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
            Text("${stringResource(R.string.target_minutes)}: ${"%.0f".format(s.targetMinutes)}")
            Slider(s.targetMinutes.toFloat(), { s = s.copy(targetMinutes = Math.round(it).toDouble()) }, valueRange = 3f..25f, steps = 21, colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
            Text(stringResource(R.string.resolution), color = Muted)
            ChoiceChips(listOf(Resolution.FHD, Resolution.HD, Resolution.SD), s.resolution, { "${it.height}p" }) { s = s.copy(resolution = it) }
            Toggle(stringResource(R.string.allow_network), s.allowNetworkResearch) { s = s.copy(allowNetworkResearch = it) }
            Toggle(stringResource(R.string.burn_subs), s.burnInSubtitles) { s = s.copy(burnInSubtitles = it) }
            Toggle(stringResource(R.string.music), s.musicEnabled) { s = s.copy(musicEnabled = it) }
            Toggle(stringResource(R.string.sfx), s.sfxEnabled) { s = s.copy(sfxEnabled = it) }
            Text("${stringResource(R.string.review_passes)}: ${s.reviewPasses}")
            Slider(s.reviewPasses.toFloat(), { s = s.copy(reviewPasses = Math.round(it)) }, valueRange = 1f..3f, steps = 1, colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
            OutlinedTextField(s.userNotes, { s = s.copy(userNotes = it.take(60_000)) }, label = { Text(stringResource(R.string.notes_label)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp))
        }
        ErrorText(message)
        GoldButton(stringResource(R.string.generate), Modifier.fillMaxWidth(),
            enabled = channel != null && topic.trim().length >= 3 && catalog != null && voiceProblem == null && characterProblem == null && !creating) {
            val ch = channel ?: return@GoldButton
            creating = true; message = null
            scope.launchUi {
                try {
                    when (val q = graph.users.check(me.id)) {
                        is QuotaDecision.Denied -> message = errorExplanation(ctx, "E-USR-001") + " (${q.used}/${q.quota})"
                        is QuotaDecision.Allowed -> { val p = graph.queue.create(ch.id, topic, me.id, lang, s); onCreated(p.id) }
                    }
                } catch (e: Exception) { message = e.message ?: e.toString() } finally { creating = false }
            }
        }
        if (topic.trim().length < 3) Text(stringResource(R.string.topic_needed), color = Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(Space.xl))
    }
}
