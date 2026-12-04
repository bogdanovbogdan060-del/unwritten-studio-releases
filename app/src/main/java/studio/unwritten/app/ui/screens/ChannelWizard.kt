package studio.unwritten.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.Channel
import studio.unwritten.core.channels.CharacterMode
import studio.unwritten.core.character.CharacterKind
import studio.unwritten.core.util.StudioJson

private val ChannelSaver = Saver<MutableState<Channel>, String>(
    save = { StudioJson.encodeToString(Channel.serializer(), it.value) },
    restore = { mutableStateOf(StudioJson.decodeFromString(Channel.serializer(), it)) },
)

/**
 * Seven-step channel creation: identity, branding, character, voice, content, production, review.
 * Every option shown here is used by the production pipeline. Nothing is created until the last step.
 */
@Composable
fun ChannelWizardScreen(graph: AppGraph, done: (String?) -> Unit, openCharacter: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val draftState = rememberSaveable(saver = ChannelSaver) { mutableStateOf(Channel(id = "ch_draft000000", name = "", createdAt = 0L)) }
    var draft by draftState
    var step by rememberSaveable { mutableStateOf(0) }
    var logoUri by rememberSaveable { mutableStateOf<String?>(null) }
    var bannerUri by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var newCharacter by remember { mutableStateOf(false) }
    var createdId by rememberSaveable { mutableStateOf<String?>(null) }
    var imagesFailed by rememberSaveable { mutableStateOf<String?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val imagesFailedMsg = stringResource(R.string.wizard_images_failed).replace("%1\$s", "%s")
    val steps = listOf(R.string.step_identity, R.string.step_branding, R.string.step_character, R.string.step_voice, R.string.step_content, R.string.step_production, R.string.step_review)
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { u -> logoUri = u.toString() } }
    val pickBanner = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { u -> bannerUri = u.toString() } }
    val imageOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val canContinue = when (step) { 0 -> draft.name.isNotBlank(); else -> true }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = Space.l, vertical = Space.s)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ done(null) }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel), tint = Muted) }
                Text(stringResource(R.string.create_channel), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            }
            Text(stringResource(R.string.step_of, step + 1, steps.size, stringResource(steps[step])), color = Gold, style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(progress = { (step + 1f) / steps.size }, Modifier.fillMaxWidth().padding(top = Space.xs), color = Gold)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            when (step) {
                0 -> {
                    Text(stringResource(R.string.channel_is_workspace), color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("channel_is_workspace"))
                    SectionCard(stringResource(R.string.step_identity)) {
                        IdentityFields(draft) { draft = it }
                    }
                    SectionCard(stringResource(R.string.logo_and_banner)) {
                        val logo = rememberUriBitmap(logoUri?.let(Uri::parse), 256)
                        val banner = rememberUriBitmap(bannerUri?.let(Uri::parse), 900)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            Avatar(logo, draft.name, 64.dp, stringResource(R.string.channel_logo))
                            Column {
                                TextButton({ pickLogo.launch(imageOnly) }) { Text(stringResource(if (logoUri == null) R.string.upload_logo else R.string.replace_logo), color = Gold) }
                                if (logoUri != null) TextButton({ logoUri = null }) { Text(stringResource(R.string.remove_logo), color = Danger) }
                            }
                        }
                        if (banner != null) Image(banner.asImageBitmap(), stringResource(R.string.channel_banner), Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                        Row {
                            TextButton({ pickBanner.launch(imageOnly) }) { Text(stringResource(if (bannerUri == null) R.string.upload_banner else R.string.replace_banner), color = Gold) }
                            if (bannerUri != null) TextButton({ bannerUri = null }) { Text(stringResource(R.string.remove_banner), color = Danger) }
                        }
                    }
                }
                1 -> SectionCard(stringResource(R.string.step_branding)) { BrandingFields(draft) { draft = it } }
                2 -> SectionCard(stringResource(R.string.step_character)) {
                    CharacterAssignment(graph, draft, { draft = it }, openCharacter, createCharacter = { newCharacter = true })
                    PresenterPreview(graph, draft)
                }
                3 -> SectionCard(stringResource(R.string.step_voice)) {
                    VoiceQuickSetup(graph, draft.voice, draft.language) { draft = draft.copy(voice = it) }
                }
                4 -> SectionCard(stringResource(R.string.step_content)) { ContentFields(draft) { draft = it } }
                5 -> SectionCard(stringResource(R.string.step_production)) { ProductionFields(draft) { draft = it } }
                else -> ReviewStep(graph, draft, logoUri != null, bannerUri != null) { step = it }
            }
            ErrorText(error)
        }
        Surface(color = Charcoal) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                if (step > 0) QuietButton(stringResource(R.string.back), Modifier.weight(1f)) { step-- }
                if (step < steps.lastIndex) GoldButton(stringResource(R.string.next), Modifier.weight(1f), enabled = canContinue) { step++ }
                else if (imagesFailed != null) GoldButton(stringResource(R.string.next), Modifier.weight(1f)) { done(imagesFailed) }
                else GoldButton(stringResource(R.string.create_youtube_channel), Modifier.weight(1f).testTag("wizard_create"), enabled = draft.name.isNotBlank() && !busy) {
                    busy = true; error = null
                    scope.launchUi {
                        try {
                            // Created once: pressing the button again after a failure never makes a second channel.
                            val chId = createdId ?: graph.channels.createFull(draft).id.also { createdId = it }
                            // a character created during the wizard belongs to this new channel only
                            draft.character.libraryId?.let { cid -> graph.characters.library.get(cid)?.takeIf { it.ownerChannelId == null }?.let { graph.characters.setOwner(cid, chId) } }
                            graph.channels.setActive(chId)
                            val imageErrors = listOfNotNull(
                                logoUri?.let { u -> runCatching { graph.channels.setLogo(chId, Uri.parse(u)) }.exceptionOrNull() },
                                bannerUri?.let { u -> runCatching { graph.channels.setBanner(chId, Uri.parse(u)) }.exceptionOrNull() })
                            if (imageErrors.isEmpty()) done(chId)
                            else { imagesFailed = chId; error = imagesFailedMsg.format(imageErrors.joinToString("; ") { userMessage(ctx, it) }) }
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = userMessage(ctx, e) } finally { busy = false }
                    }
                }
            }
        }
    }

    if (newCharacter) NameDialog(stringResource(R.string.create_character), stringResource(R.string.character_name), onDismiss = { newCharacter = false }) { name ->
        newCharacter = false
        scope.launchUi {
            // Owned by the new channel as soon as it exists (see the create button).
            val c = graph.characters.create(name, CharacterKind.TWO_D, null)
            draft = draft.copy(character = draft.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = c.id))
            openCharacter(c.id)
        }
    }
}

@Composable
private fun ReviewStep(graph: AppGraph, d: Channel, hasLogo: Boolean, hasBanner: Boolean, edit: (Int) -> Unit) {
    val library by graph.characters.items.collectAsStateWithLifecycle()
    @Composable fun section(titleRes: Int, step: Int, rows: List<Pair<String, String>>) = SectionCard(stringResource(titleRes)) {
        rows.forEach { (k, v) -> KeyValue(k, v.ifBlank { "—" }) }
        TextButton({ edit(step) }) { Text(stringResource(R.string.edit), color = Gold) }
    }
    val yes = stringResource(R.string.yes); val no = stringResource(R.string.no)
    section(R.string.step_identity, 0, listOf(
        stringResource(R.string.channel_name) to d.name, stringResource(R.string.channel_category) to d.category,
        stringResource(R.string.content_language) to d.language.nativeName, stringResource(R.string.channel_logo) to if (hasLogo) yes else no,
        stringResource(R.string.channel_banner) to if (hasBanner) yes else no))
    section(R.string.step_branding, 1, listOf(
        stringResource(R.string.watermark) to d.watermarkText(), stringResource(R.string.brand_color) to "#%06X".format(d.branding.accentColor and 0xFFFFFF),
        stringResource(R.string.opening_title_card) to if (d.branding.openingTitle) yes else no, stringResource(R.string.end_card) to if (d.branding.endCard) yes else no))
    section(R.string.step_character, 2, listOf(stringResource(R.string.channel_character) to when (d.character.mode) {
        CharacterMode.REFERENCE_IMAGE -> library.firstOrNull { it.id == d.character.libraryId }?.name ?: stringResource(R.string.no_character_assigned)
        else -> characterModeLabel(d.character.mode) }))
    section(R.string.step_voice, 3, listOf(stringResource(R.string.narration_voice) to voiceSummary(d)))
    section(R.string.step_content, 4, listOf(stringResource(R.string.target_minutes) to "%.0f".format(d.targetMinutes), stringResource(R.string.video_style) to pacingLabel(d.pacing),
        stringResource(R.string.target_audience) to d.content.audience, stringResource(R.string.tone) to d.content.tone))
    section(R.string.step_production, 5, listOf(stringResource(R.string.resolution) to "${d.production.resolution.height}p",
        stringResource(R.string.burn_subs) to if (d.production.burnSubtitles) yes else no, stringResource(R.string.music) to if (d.production.music) yes else no))
    Text(stringResource(R.string.no_pin_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun NameDialog(title: String, label: String, initial: String = "", onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, containerColor = Charcoal, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it.take(80) }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton({ onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save), color = Gold) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = Ivory) } })
}
