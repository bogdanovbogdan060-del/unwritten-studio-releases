package studio.unwritten.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.render.AndroidRasterizer
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.*
import studio.unwritten.core.character.CharacterRenderer
import studio.unwritten.core.character.LibraryCharacter
import studio.unwritten.core.character.ReferenceImagePresenter
import studio.unwritten.core.model.*
import studio.unwritten.core.narration.TtsEngineKind
import studio.unwritten.core.visual.SceneRenderer
import java.io.File
import java.text.DateFormat
import java.util.Date

// ------------------------------------------------------------------ images

/** Decodes an image file for display (downsampled), reloading when the file changes. */
@Composable
fun rememberFileBitmap(file: File?, maxPx: Int = 512): Bitmap? {
    val key = file?.let { it.absolutePath + ":" + it.lastModified() + ":" + it.length() }
    var bmp by remember(key) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(key) {
        bmp = file?.takeIf { it.isFile }?.let { f ->
            withContext(Dispatchers.IO) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, o)
                var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
                BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
            }
        }
    }
    return bmp
}

/** Decodes a picked (not yet imported) image for preview. */
@Composable
fun rememberUriBitmap(uri: Uri?, maxPx: Int = 512): Bitmap? {
    val ctx = LocalContext.current
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri) {
        bmp = uri?.let { u ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
                    var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
                    ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
                }.getOrNull()
            }
        }
    }
    return bmp
}

@Composable
fun Avatar(bitmap: Bitmap?, fallback: String, size: Dp, description: String) {
    Box(Modifier.size(size).clip(CircleShape).background(Graphite).border(1.dp, Gold.copy(alpha = 0.6f), CircleShape).semantics { contentDescription = description },
        contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(fallback.trim().take(1).uppercase().ifBlank { "?" }, color = Gold, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun ChannelAvatar(graph: AppGraph, channel: Channel, size: Dp = 40.dp) =
    Avatar(rememberFileBitmap(graph.channels.logoFile(channel), 256), channel.name, size, stringResource(R.string.channel_logo_of, channel.name))

/** Approved preview image of a library character (or its newest reference). */
@Composable
fun CharacterThumb(graph: AppGraph, c: LibraryCharacter?, size: Dp = 56.dp) {
    val file = c?.let { ch -> (ch.approved?.images?.firstOrNull()?.file ?: ch.references.firstOrNull()?.workingFile)?.let { graph.characters.file(ch, it) } }
    val bmp = rememberFileBitmap(file, 256)
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Graphite).border(1.dp, Outline, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp.asImageBitmap(), c?.name, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
        else Icon(if (c?.model != null) Icons.Filled.ViewInAr else Icons.Filled.Face, c?.name, tint = Muted)
    }
}

@Composable
fun formatDate(millis: Long): String {
    val loc = LocalConfiguration.current.locales[0]
    return remember(millis, loc) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, loc).format(Date(millis)) }
}

// ------------------------------------------------------------------ active channel

/** The active channel, visible on every screen, with a switcher. */
@Composable
fun ActiveChannelBar(graph: AppGraph, onOpen: (String) -> Unit, onManage: () -> Unit) {
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val active by graph.channels.active.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    Surface(color = Charcoal) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.m, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable { open = true }.testTag("active_channel_bar").padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    active?.let { ChannelAvatar(graph, it, 34.dp) }
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(stringResource(R.string.active_channel).uppercase(), style = MaterialTheme.typography.labelSmall, color = Muted)
                        Text(active?.name ?: stringResource(R.string.no_channel_yet), style = MaterialTheme.typography.titleMedium, color = if (active == null) GoldLight else Ivory,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.switch_channel), tint = Gold)
                }
                DropdownMenu(open, { open = false }) {
                    channels.forEach { ch ->
                        DropdownMenuItem(text = { Text(ch.name) }, leadingIcon = { ChannelAvatar(graph, ch, 28.dp) },
                            trailingIcon = { if (ch.id == active?.id) Icon(Icons.Filled.Check, stringResource(R.string.active), tint = Gold) },
                            onClick = { open = false; scope.launchUi { graph.channels.setActive(ch.id) } })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.my_channels)) }, leadingIcon = { Icon(Icons.Filled.Tv, null) }, onClick = { open = false; onManage() })
                }
            }
            active?.let { a -> IconButton({ onOpen(a.id) }) { Icon(Icons.Filled.Tune, stringResource(R.string.open_channel), tint = Gold) } }
        }
    }
}

/** Horizontal channel chooser used where a channel must be picked explicitly. */
@Composable
fun ChannelChooser(graph: AppGraph, selectedId: String?, onSelect: (Channel) -> Unit) {
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        channels.forEach { ch ->
            FilterChip(ch.id == selectedId, { onSelect(ch) }, label = { Text(ch.name, maxLines = 1) }, leadingIcon = { ChannelAvatar(graph, ch, 22.dp) })
        }
    }
}

// ------------------------------------------------------------------ labels

@Composable
fun characterModeLabel(m: CharacterMode) = when (m) {
    CharacterMode.BUILTIN -> stringResource(R.string.character_builtin)
    CharacterMode.REFERENCE_IMAGE -> stringResource(R.string.character_own)
    CharacterMode.NONE -> stringResource(R.string.character_none)
}

@Composable
fun viewLabel(v: ReferenceView) = stringResource(when (v) {
    ReferenceView.PRIMARY -> R.string.view_primary
    ReferenceView.FULL_BODY -> R.string.view_full_body
    ReferenceView.PORTRAIT -> R.string.view_portrait
    ReferenceView.SIDE -> R.string.view_side
    ReferenceView.BACK -> R.string.view_back
    ReferenceView.DETAIL -> R.string.view_detail
})

@Composable
fun pacingLabel(p: VideoPacing) = stringResource(when (p) { VideoPacing.CALM -> R.string.pacing_calm; VideoPacing.STANDARD -> R.string.pacing_standard; VideoPacing.FAST -> R.string.pacing_fast })

@Composable
fun presenceLabel(p: CharacterPresence) = stringResource(when (p) { CharacterPresence.MINIMAL -> R.string.presence_minimal; CharacterPresence.BALANCED -> R.string.presence_balanced; CharacterPresence.FREQUENT -> R.string.presence_frequent })

@Composable
fun languageLabel(l: Language) = l.nativeName

@Composable
fun voiceSummary(ch: Channel, lang: Language = ch.language): String {
    val v = ch.voice.forLanguage(lang)
    val engine = if (v.engine == TtsEngineKind.KOKORO) "Kokoro" else stringResource(R.string.engine_system_short)
    val name = v.voiceId.substringAfter(':').let { n -> if (v.engine == TtsEngineKind.KOKORO) studio.unwritten.core.narration.KokoroV1Voices.displayName(n) else if (n == "default") stringResource(R.string.voice_device_default) else n }
    return "$name · $engine · %.2f×".format(v.speed)
}

val AccentSwatches = listOf(0xFFD4AF37, 0xFFC0392B, 0xFFE67E22, 0xFF27AE60, 0xFF16A085, 0xFF2E86DE, 0xFF5B4BDB, 0xFFC2185B, 0xFFB0BEC5, 0xFFEDE6D6).map { it.toInt() }

// ------------------------------------------------------------------ section editors (shared by wizard and workspace)

@Composable
fun IdentityFields(draft: Channel, onChange: (Channel) -> Unit) {
    OutlinedTextField(draft.name, { onChange(draft.copy(name = it.take(80))) }, label = { Text(stringResource(R.string.channel_name)) }, singleLine = true,
        isError = draft.name.isBlank(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(draft.description, { onChange(draft.copy(description = it.take(500))) }, label = { Text(stringResource(R.string.channel_description)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(draft.category, { onChange(draft.copy(category = it.take(80))) }, label = { Text(stringResource(R.string.channel_category)) },
        placeholder = { Text(stringResource(R.string.channel_category_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text(stringResource(R.string.content_language), color = Muted)
    ChoiceChips(Language.entries, draft.language, { languageLabel(it) }) { onChange(draft.copy(language = it)) }
    Text(stringResource(R.string.content_language_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun BrandingFields(draft: Channel, onChange: (Channel) -> Unit) {
    val b = draft.branding
    fun set(f: (ChannelBranding) -> ChannelBranding) = onChange(draft.copy(branding = f(b)))
    Text(stringResource(R.string.brand_color), color = Muted)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AccentSwatches.forEach { c ->
            val sel = (b.accentColor or (0xFF shl 24)) == c
            Box(Modifier.size(40.dp).clip(CircleShape).background(Color(c)).border(if (sel) 3.dp else 1.dp, if (sel) Ivory else Outline, CircleShape)
                .clickable { set { it.copy(accentColor = c) } }.semantics { contentDescription = "#%06X".format(c and 0xFFFFFF) },
                contentAlignment = Alignment.Center) { if (sel) Icon(Icons.Filled.Check, null, tint = Color.Black) }
        }
    }
    OutlinedTextField(b.watermark, { v -> set { it.copy(watermark = v.take(40)) } }, label = { Text(stringResource(R.string.watermark)) }, placeholder = { Text(draft.name) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(b.kicker, { v -> set { it.copy(kicker = v.take(60)) } }, label = { Text(stringResource(R.string.kicker)) }, placeholder = { Text(stringResource(R.string.kicker_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text(stringResource(R.string.logo_placement), color = Muted)
    ChoiceChips(LogoPosition.entries, b.logoPosition, { stringResource(when (it) { LogoPosition.TOP_RIGHT -> R.string.pos_top_right; LogoPosition.TOP_LEFT -> R.string.pos_top_left; LogoPosition.BOTTOM_RIGHT -> R.string.pos_bottom_right }) }) { p -> set { it.copy(logoPosition = p) } }
    Toggle(stringResource(R.string.show_logo_in_video), b.showLogo) { v -> set { it.copy(showLogo = v) } }
    Text(stringResource(R.string.subtitle_size), color = Muted)
    ChoiceChips(SubtitleSize.entries, b.subtitleSize, { stringResource(when (it) { SubtitleSize.SMALL -> R.string.size_small; SubtitleSize.MEDIUM -> R.string.size_medium; SubtitleSize.LARGE -> R.string.size_large }) }) { s -> set { it.copy(subtitleSize = s) } }
    Toggle(stringResource(R.string.opening_title_card), b.openingTitle) { v -> set { it.copy(openingTitle = v) } }
    Toggle(stringResource(R.string.end_card), b.endCard) { v -> set { it.copy(endCard = v) } }
    Text(stringResource(R.string.thumbnail_style), color = Muted)
    ChoiceChips(ThumbnailStyle.entries, b.thumbnailStyle, { stringResource(when (it) {
        ThumbnailStyle.AUTO -> R.string.thumb_auto; ThumbnailStyle.PRESENTER -> R.string.thumb_presenter; ThumbnailStyle.FIGURE -> R.string.thumb_figure
        ThumbnailStyle.DOCUMENT -> R.string.thumb_document; ThumbnailStyle.BOLD_TYPE -> R.string.thumb_bold }) }) { t -> set { it.copy(thumbnailStyle = t) } }
    Text(stringResource(R.string.thumbnail_style_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun ContentFields(draft: Channel, onChange: (Channel) -> Unit) {
    val c = draft.content
    fun set(f: (ContentProfile) -> ContentProfile) = onChange(draft.copy(content = f(c)))
    OutlinedTextField(c.subjects, { v -> set { it.copy(subjects = v.take(400)) } }, label = { Text(stringResource(R.string.preferred_subjects)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(c.audience, { v -> set { it.copy(audience = v.take(200)) } }, label = { Text(stringResource(R.string.target_audience)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(c.storytelling, { v -> set { it.copy(storytelling = v.take(200)) } }, label = { Text(stringResource(R.string.storytelling_style)) },
        placeholder = { Text(stringResource(R.string.storytelling_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(c.tone, { v -> set { it.copy(tone = v.take(120)) } }, label = { Text(stringResource(R.string.tone)) }, placeholder = { Text(stringResource(R.string.tone_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("${stringResource(R.string.target_minutes)}: ${"%.0f".format(draft.targetMinutes)}")
    Slider(draft.targetMinutes.toFloat(), { onChange(draft.copy(targetMinutes = Math.round(it).toDouble())) }, valueRange = 3f..25f, steps = 21,
        colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
    Text(stringResource(R.string.video_style), color = Muted)
    ChoiceChips(VideoPacing.entries, draft.pacing, { pacingLabel(it) }) { onChange(draft.copy(pacing = it)) }
    OutlinedTextField(c.researchInstructions, { v -> set { it.copy(researchInstructions = v.take(1200)) } }, label = { Text(stringResource(R.string.research_instructions)) },
        placeholder = { Text(stringResource(R.string.research_instructions_hint)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(draft.instructions, { onChange(draft.copy(instructions = it.take(4000))) }, label = { Text(stringResource(R.string.channel_instructions)) },
        placeholder = { Text(stringResource(R.string.channel_instructions_hint)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp))
}

@Composable
fun ProductionFields(draft: Channel, onChange: (Channel) -> Unit) {
    val p = draft.production
    fun set(f: (ChannelProduction) -> ChannelProduction) = onChange(draft.copy(production = f(p)))
    Text(stringResource(R.string.resolution), color = Muted)
    ChoiceChips(listOf(Resolution.FHD, Resolution.HD, Resolution.SD), p.resolution, { "${it.height}p" }) { r -> set { it.copy(resolution = r) } }
    Text(stringResource(R.string.aspect_ratio_fixed), color = Muted, style = MaterialTheme.typography.bodyMedium)
    Toggle(stringResource(R.string.burn_subs), p.burnSubtitles) { v -> set { it.copy(burnSubtitles = v) } }
    Toggle(stringResource(R.string.music), p.music) { v -> set { it.copy(music = v) } }
    Toggle(stringResource(R.string.sfx), p.sfx) { v -> set { it.copy(sfx = v) } }
    Text("${stringResource(R.string.review_passes)}: ${p.reviewPasses}")
    Slider(p.reviewPasses.toFloat(), { v -> set { it.copy(reviewPasses = Math.round(v)) } }, valueRange = 1f..3f, steps = 1, colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
    Text(stringResource(R.string.character_presence), color = Muted)
    ChoiceChips(CharacterPresence.entries, draft.character.presence, { presenceLabel(it) }, enabled = draft.character.mode != CharacterMode.NONE) { pr ->
        onChange(draft.copy(character = draft.character.copy(presence = pr)))
    }
    Text(stringResource(R.string.character_animation_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
}

/** Choose the channel's presenter: a library character, the built-in presenter, or none. */
@Composable
fun CharacterAssignment(graph: AppGraph, draft: Channel, onChange: (Channel) -> Unit, openCharacter: (String) -> Unit, createCharacter: () -> Unit) {
    val all by graph.characters.items.collectAsStateWithLifecycle()
    // Only this channel's own characters (in the wizard: the ones created while setting up the new channel).
    val library = all.filter { it.ownerChannelId == draft.id || (it.ownerChannelId == null && graph.channels.channels.value.none { ch -> ch.id == draft.id }) }
    val assigned = library.firstOrNull { it.id == draft.character.libraryId }
    var picking by remember { mutableStateOf(false) }
    Text(stringResource(R.string.character_mode), color = Muted)
    ChoiceChips(CharacterMode.entries, draft.character.mode, { characterModeLabel(it) }) { m ->
        onChange(draft.copy(character = draft.character.copy(mode = m, libraryId = if (m == CharacterMode.REFERENCE_IMAGE) draft.character.libraryId else draft.character.libraryId)))
        if (m == CharacterMode.REFERENCE_IMAGE && draft.character.libraryId == null) picking = true
    }
    when (draft.character.mode) {
        CharacterMode.REFERENCE_IMAGE -> {
            if (assigned != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                CharacterThumb(graph, assigned, 72.dp)
                Column(Modifier.weight(1f)) {
                    Text(assigned.name, style = MaterialTheme.typography.titleMedium)
                    Text(assigned.approved?.let { stringResource(R.string.approved_version_n, it.version) } ?: stringResource(R.string.not_approved_yet),
                        color = if (assigned.approved != null) Ok else Danger, style = MaterialTheme.typography.bodyMedium)
                }
            } else Text(stringResource(R.string.no_character_assigned), color = GoldLight)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                QuietButton(stringResource(if (assigned == null) R.string.choose_character else R.string.change_character)) { picking = true }
                if (assigned != null) TextButton({ openCharacter(assigned.id) }) { Text(stringResource(R.string.open_in_studio), color = Gold) }
            }
            if (assigned != null && assigned.approved == null) Text(stringResource(R.string.character_needs_approval), color = Danger, style = MaterialTheme.typography.bodyMedium)
        }
        CharacterMode.BUILTIN -> Text(stringResource(R.string.character_builtin_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
        CharacterMode.NONE -> Text(stringResource(R.string.character_none_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
    if (picking) AlertDialog(onDismissRequest = { picking = false }, containerColor = Charcoal,
        title = { Text(stringResource(R.string.choose_character)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                if (library.isEmpty()) Text(stringResource(R.string.no_characters_yet), color = Muted)
                library.forEach { c ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                        onChange(draft.copy(character = draft.character.copy(mode = CharacterMode.REFERENCE_IMAGE, libraryId = c.id))); picking = false
                    }.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        CharacterThumb(graph, c, 48.dp)
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleMedium)
                            Text(c.approved?.let { stringResource(R.string.approved_version_n, it.version) } ?: stringResource(R.string.not_approved_yet), color = Muted, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (c.id == draft.character.libraryId) Icon(Icons.Filled.Check, stringResource(R.string.active), tint = Gold)
                    }
                }
            }
        },
        confirmButton = { TextButton({ picking = false; createCharacter() }) { Text(stringResource(R.string.create_character), color = Gold) } },
        dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.cancel), color = Ivory) } })
}

@Composable
private fun Modifier.verticalScrollCompat(): Modifier = this.then(Modifier.verticalScroll(rememberScrollState()))

/** Renders the channel's presenter with the real video renderer (same code path as production). */
@Composable
fun PresenterPreview(graph: AppGraph, ch: Channel) {
    val library by graph.characters.items.collectAsStateWithLifecycle()
    val c = ch.character
    val lib = library.firstOrNull { it.id == c.libraryId }
    var framing by remember { mutableStateOf(CharacterFraming.MEDIUM) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    val accent = ch.branding.accentColor
    val key = listOf(c.mode, lib?.approved?.version, lib?.id, c.builtin, framing, accent, lib?.rig?.updatedAt, lib?.rig?.useInVideos)
    LaunchedEffect(key) {
        bmp = if (c.mode == CharacterMode.NONE || (c.mode == CharacterMode.REFERENCE_IMAGE && lib?.approved == null)) null else withContext(Dispatchers.Default) {
            val rig = lib?.rig?.takeIf { it.useInVideos && lib.approved != null && c.mode == CharacterMode.REFERENCE_IMAGE }
            val presenter = if (rig != null) studio.unwritten.core.character.RigPresenter(rig, graph.characters.file(lib, "rig").absolutePath)
            else if (c.mode == CharacterMode.REFERENCE_IMAGE && lib?.approved != null)
                ReferenceImagePresenter(lib.approved!!.images.map { PresenterImage(graph.characters.file(lib, it.file).absolutePath, if (it.view.usedInVideo) it.view else ReferenceView.PRIMARY, it.hasAlpha, it.sha256) })
            else CharacterRenderer(c.builtin)
            val px = AndroidRasterizer(graph.fonts).render(960, 540) { cv ->
                cv.scale(960 / 1920f, 540 / 1080f)
                SceneRenderer.studioBackground(cv, 1.0, 3)
                presenter.draw(cv, CharacterPose.PRESENTING, CharacterExpression.NEUTRAL, framing, 1.5, 0.6f, 1300f, 0)
            }
            Bitmap.createBitmap(px, 960, 540, Bitmap.Config.ARGB_8888)
        }
    }
    if (c.mode == CharacterMode.NONE) return
    if (c.mode == CharacterMode.REFERENCE_IMAGE && lib?.approved == null) return
    bmp?.let { Image(it.asImageBitmap(), stringResource(R.string.presenter_preview), Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) }
        ?: Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Graphite), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }
    ChoiceChips(listOf(CharacterFraming.FULL_BODY, CharacterFraming.MEDIUM, CharacterFraming.CLOSE), framing,
        { stringResource(when (it) { CharacterFraming.FULL_BODY -> R.string.view_full_body; CharacterFraming.MEDIUM -> R.string.framing_medium; CharacterFraming.CLOSE -> R.string.view_portrait }) }) { framing = it }
}
