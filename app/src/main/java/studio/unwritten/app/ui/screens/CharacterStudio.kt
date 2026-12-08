package studio.unwritten.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.character.*
import java.io.File

private enum class LibFilter(val label: Int) { ALL(R.string.filter_all), APPROVED(R.string.filter_approved), DRAFTS(R.string.filter_drafts), TWO_D(R.string.filter_2d), THREE_D(R.string.filter_3d), IMPORTED(R.string.filter_imported) }

/** Model files only. Pictures are rejected by content anyway and pointed to “3D from reference images”. */
val MODEL_MIME_TYPES = arrayOf("model/gltf-binary", "model/gltf+json", "model/vrm", "application/octet-stream", "*/*")

@Composable
fun turnaroundLabel(v: TurnaroundView) = stringResource(when (v) { TurnaroundView.FRONT -> R.string.tview_FRONT; TurnaroundView.SIDE -> R.string.tview_SIDE; TurnaroundView.BACK -> R.string.tview_BACK; TurnaroundView.UNUSED -> R.string.tview_UNUSED })

fun warningRes(code: String): Int? = when (code) { "no_side_view" -> R.string.warn_no_side_view; "no_back_view" -> R.string.warn_no_back_view; "thin_side" -> R.string.warn_thin_side; else -> null }

@Composable
fun characterKindLabel(c: LibraryCharacter) = stringResource(if (c.kind == CharacterKind.THREE_D) R.string.kind_3d else R.string.kind_2d)

/** Character Library: every character with its status, type and the channels using it. */
@Composable
fun CharacterLibraryScreen(graph: AppGraph, open: (String) -> Unit) {
    val all by graph.characters.items.collectAsStateWithLifecycle()
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val activeChannel by graph.channels.active.collectAsStateWithLifecycle()
    // Each channel workspace has its own characters; only the active channel's are shown and created here.
    val items = all.filter { it.ownerChannelId != null && it.ownerChannelId == activeChannel?.id }
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf(LibFilter.ALL) }
    var creating by remember { mutableStateOf<CharacterKind?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launchUi {
            error = null
            val owner = activeChannel?.id ?: return@launchUi
            val c = graph.characters.create(uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.take(40)?.ifBlank { null } ?: "3D", CharacterKind.THREE_D, owner)
            try { graph.characters.importModel(c.id, uri); open(c.id) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { runCatching { graph.characters.delete(c.id) }; error = userMessage(ctx, e) }
        }
    }
    LaunchedEffect(Unit) { graph.characters.refresh() }
    val shown = items.filter { c -> when (filter) {
        LibFilter.ALL -> true; LibFilter.APPROVED -> c.approved != null; LibFilter.DRAFTS -> c.drafts.isNotEmpty() && c.approved == null
        LibFilter.TWO_D -> c.kind == CharacterKind.TWO_D; LibFilter.THREE_D -> c.kind == CharacterKind.THREE_D; LibFilter.IMPORTED -> c.model?.origin == ModelOrigin.IMPORTED } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle(stringResource(R.string.character_library), activeChannel?.let { stringResource(R.string.characters_of_channel, it.name) } ?: stringResource(R.string.create_channel_first)) }
        if (activeChannel == null) return@LazyColumn
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                GoldButton(stringResource(R.string.create_2d_character), Modifier.weight(1f)) { creating = CharacterKind.TWO_D }
                QuietButton(stringResource(R.string.create_3d_from_images), Modifier.weight(1f).testTag("create_3d_from_images")) { creating = CharacterKind.THREE_D }
            }
            QuietButton(stringResource(R.string.import_3d_model), Modifier.fillMaxWidth().testTag("import_3d_model")) { importModel.launch(MODEL_MIME_TYPES) }
        }
        item { ErrorText(error) }
        item { Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) { LibFilter.entries.forEach { f -> FilterChip(filter == f, { filter = f }, label = { Text(stringResource(f.label)) }) } } }
        if (shown.isEmpty()) item { EmptyState(Icons.Filled.Face, stringResource(R.string.no_characters_title), stringResource(R.string.no_characters_yet), stringResource(R.string.create_2d_character)) { creating = CharacterKind.TWO_D } }
        items(shown, key = { it.id }) { c ->
            val assigned = channels.filter { it.character.libraryId == c.id }
            SectionCard(modifier = Modifier.clickable { open(c.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    CharacterThumb(graph, c, 72.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${characterKindLabel(c)}${c.model?.let { " · " + stringResource(if (it.origin == ModelOrigin.GENERATED) R.string.origin_GENERATED else R.string.filter_imported) } ?: ""} · ${formatDate(c.createdAt)}", color = Muted, style = MaterialTheme.typography.bodyMedium)
                        Text(if (assigned.isEmpty()) stringResource(R.string.not_assigned) else assigned.joinToString { it.name }, color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (c.approved != null) StatusChip(stringResource(R.string.version_n, c.approved!!.version), Ok) else StatusChip(stringResource(R.string.draft), GoldLight)
                        if (c.lockedVersion != null) StatusChip(stringResource(R.string.identity_locked_chip), Gold)
                        c.identitySource?.let { sid -> items.firstOrNull { it.id == sid } }?.let { StatusChip(stringResource(R.string.badge_follows, it.name), Gold) }
                        if (hasStaleLineage(c, items)) StatusChip(stringResource(R.string.badge_stale), GoldLight)
                    }
                }
            }
        }
    }
    creating?.let { k ->
        NameDialog(stringResource(R.string.create_character), stringResource(R.string.character_name), onDismiss = { creating = null }) { name ->
            creating = null; val owner = activeChannel?.id; if (owner != null) scope.launchUi { open(graph.characters.create(name, k, owner).id) }
        }
    }
}

/** Checkerboard behind images so transparency is visible. */
@Composable
fun Checker(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val a = Graphite; val b = Charcoal
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            val s = 12.dp.toPx(); var y = 0f; var row = 0
            while (y < size.height) { var x = 0f; var col = 0
                while (x < size.width) { drawRect(if ((row + col) % 2 == 0) a else b, Offset(x, y), Size(s, s)); x += s; col++ }
                y += s; row++ }
        }
        content()
    }
}

@Composable
internal fun CharImage(graph: AppGraph, c: LibraryCharacter, rel: String, size: Dp, label: String) {
    val bmp = rememberFileBitmap(graph.characters.file(c, rel), 512)
    Checker(Modifier.size(size).clip(RoundedCornerShape(12.dp)).border(1.dp, Outline, RoundedCornerShape(12.dp))) {
        bmp?.let { Image(it.asImageBitmap(), label, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit) }
    }
}

/** Resolution, source and background-removal warnings of one draft image. */
@Composable
internal fun ImageQualityNote(img: CharacterImage, prefix: String?) {
    val src = img.source
    val size = "${img.width}×${img.height}"
    val line = when {
        src == null -> size
        src.fromOriginal -> stringResource(R.string.image_from_original, size, "${src.sourceWidth}×${src.sourceHeight}")
        else -> stringResource(R.string.image_from_working, size)
    }
    Text((prefix?.let { "$it: " } ?: "") + line, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("image_quality"))
    src?.cutout?.warnings?.forEach { w -> Text("⚠ " + stringResource(cutoutWarningRes(w)), color = GoldLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cutout_warning")) }
}

private fun cutoutWarningRes(w: CutoutWarning) = when (w) {
    CutoutWarning.ALREADY_TRANSPARENT -> R.string.cw_already_transparent
    CutoutWarning.NO_BACKDROP_FOUND -> R.string.cw_no_backdrop
    CutoutWarning.DARK_BACKDROP -> R.string.cw_dark_backdrop
    CutoutWarning.LOW_CONTRAST_EDGES -> R.string.cw_low_contrast
    CutoutWarning.ENCLOSED_BACKDROP_KEPT -> R.string.cw_enclosed_kept
    CutoutWarning.ENCLOSED_BACKDROP_REMOVED -> R.string.cw_enclosed_removed
    CutoutWarning.TOUCHES_EDGE -> R.string.cw_touches_edge
}

@Composable
private fun recipeLabel(r: DraftRecipe) = stringResource(when (r.style) { DraftStyle.ORIGINAL -> R.string.style_original; DraftStyle.CUTOUT -> R.string.style_cutout; DraftStyle.STICKER -> R.string.style_sticker })

/**
 * Character Studio: references by view → local drafts → compare → approve a version. Drafts are prepared on the
 * phone from the user's own images (no AI image generation); approval is always an explicit action.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CharacterStudioScreen(graph: AppGraph, id: String, back: () -> Unit, open3d: (String, String?) -> Unit) {
    val items by graph.characters.items.collectAsStateWithLifecycle()
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val c = items.firstOrNull { it.id == id }
    LaunchedEffect(id) { graph.characters.refresh() }
    if (c == null) { Column(Modifier.padding(Space.l)) { LoadingBox() }; return }
    val scope = rememberCoroutineScope()
    val activeChannel by graph.channels.active.collectAsStateWithLifecycle()
    // A character is opened and changed only inside its own channel workspace (unowned = being made in the channel wizard).
    if (c.ownerChannelId != null && c.ownerChannelId != activeChannel?.id) {
        val owner = channels.firstOrNull { it.id == c.ownerChannelId }
        Column(Modifier.fillMaxSize().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            ScreenTitle(c.name)
            Text(stringResource(R.string.character_other_channel, owner?.name ?: "—"), color = GoldLight, modifier = Modifier.testTag("other_channel_notice"))
            if (owner != null) GoldButton(stringResource(R.string.switch_to_channel, owner.name), Modifier.fillMaxWidth()) { scope.launchUi { graph.channels.setActive(owner.id) } }
            TextButton(back) { Text(stringResource(R.string.back), color = Muted) }
        }
        return
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var recipe by remember { mutableStateOf(DraftRecipe()) }
    var compare by remember { mutableStateOf(setOf<String>()) }
    var uploadView by remember { mutableStateOf(ReferenceView.PRIMARY) }
    var replaceRef by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmApprove by remember { mutableStateOf<CharacterDraft?>(null) }
    var confirmUseOther by remember { mutableStateOf<Int?>(null) }
    var confirmMakeLocked by remember { mutableStateOf<Int?>(null) }
    var renaming by remember { mutableStateOf(false) }
    val approvedMsg = stringResource(R.string.character_approved_msg)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var pickTarget by remember { mutableStateOf<String?>(null) }
    var singleView by remember { mutableStateOf(TurnaroundView.FRONT) }
    var sideFacesRight by remember { mutableStateOf(true) }
    var confirmUseDraft by remember { mutableStateOf<ModelDraft?>(null) }
    // When pictures for the 3D model are added, the Generate button is brought on screen (it can be far down).
    val generateInView = remember { BringIntoViewRequester() }
    var seenModelInputs by rememberSaveable { mutableStateOf(c.modelInputs.size) }
    LaunchedEffect(c.modelInputs.size) {
        if (c.modelInputs.size > seenModelInputs) runCatching { generateInView.bringIntoView() }
        seenModelInputs = c.modelInputs.size
    }
    // A newly generated 3D draft appears below the Generate button: it is brought on screen with its Preview and Use buttons.
    val newestDraftInView = remember { BringIntoViewRequester() }
    var seenModelDrafts by rememberSaveable { mutableStateOf(c.modelDrafts.size) }
    LaunchedEffect(c.modelDrafts.size) {
        if (c.modelDrafts.size > seenModelDrafts) { withFrameNanos { }; runCatching { newestDraftInView.bringIntoView() } }
        seenModelDrafts = c.modelDrafts.size
    }
    // When a model is set or replaced (a draft is used, or a file is imported), its card is brought on screen.
    val currentModelInView = remember { BringIntoViewRequester() }
    var seenModelFile by rememberSaveable { mutableStateOf(c.model?.file) }
    LaunchedEffect(c.model?.file) {
        if (c.model != null && c.model?.file != seenModelFile) { withFrameNanos { }; runCatching { currentModelInView.bringIntoView() } }
        seenModelFile = c.model?.file
    }
    fun run(block: suspend () -> Unit) { busy = true; error = null; info = null; scope.launchUi { try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = userMessage(ctx, e) } finally { busy = false } } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { val r = replaceRef; run { if (r != null) graph.characters.replaceReference(c.id, r, uri) else graph.characters.addReference(c.id, uri, uploadView) } }
        replaceRef = null
    }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) run { graph.characters.importModel(c.id, uri) } }
    val exportedMsg = stringResource(R.string.package_exported)
    val modelExportedMsg = stringResource(R.string.model_exported)
    val exportModel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("model/gltf-binary")) { uri ->
        if (uri != null) run { val sha = graph.characters.exportModel(c.id, uri); info = modelExportedMsg.format(sha.take(12)) }
    }
    val exportPackage = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) run { val m = graph.characters.exportPackage(c.id, uri); info = exportedMsg.format(m.entries.size) }
    }
    val pickModelImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val target = pickTarget; val v = singleView
        if (uri != null) run { if (target == "sheet") graph.characters.addModelSheet(c.id, uri) else graph.characters.addModelInput(c.id, uri, v) }
        pickTarget = null
    }
    val imageOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val assigned = channels.filter { it.character.libraryId == c.id }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = Space.s, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Filled.ArrowBack, stringResource(R.string.back), tint = Gold) }
            Text(c.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ renaming = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.rename), tint = Muted) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("studio_busy"), color = Gold)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            ErrorText(error); SuccessText(info)
            // Status
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    CharacterThumb(graph, c, 88.dp)
                    Column(Modifier.weight(1f)) {
                        Text("${characterKindLabel(c)} · ${formatDate(c.createdAt)}", color = Muted)
                        Text(c.approved?.let { stringResource(R.string.approved_version_n, it.version) } ?: stringResource(R.string.not_approved_yet),
                            color = if (c.approved != null) Ok else GoldLight, style = MaterialTheme.typography.titleMedium)
                        Text(if (assigned.isEmpty()) stringResource(R.string.not_assigned) else stringResource(R.string.used_by, assigned.joinToString { it.name }), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                // A character belongs to one channel and can only be that channel's default character.
                val owner = channels.firstOrNull { it.id == c.ownerChannelId }
                if (owner != null) {
                    val isDefault = owner.character.libraryId == c.id && owner.character.mode == studio.unwritten.core.channels.CharacterMode.REFERENCE_IMAGE
                    if (isDefault) {
                        Text(stringResource(R.string.default_character_of, owner.name), color = Ok, style = MaterialTheme.typography.bodyMedium)
                        TextButton({ run { graph.channels.assignCharacter(owner.id, null) } }, enabled = !busy) { Text(stringResource(R.string.remove_as_default), color = Muted) }
                    } else TextButton({ run { graph.channels.assignCharacter(owner.id, c.id) } }, enabled = !busy, modifier = Modifier.testTag("make_default_character")) {
                        Text(stringResource(R.string.make_default_character_of, owner.name), color = Gold)
                    }
                }
            }

            // A character made as "3D from images" opens on its 3D workflow; a 2D character on its 2D workflow.
            // (Previously the 3D section always came after the whole 2D workflow, far down a long screen.)
            val twoDSections: @Composable () -> Unit = {
                // 1 · References
                SectionCard("1 · " + stringResource(R.string.reference_images)) {
                    Text(stringResource(R.string.references_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    c.references.forEach { ref ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            CharImage(graph, c, ref.workingFile, 84.dp, viewLabel(ref.view))
                            Column(Modifier.weight(1f)) {
                                var viewMenu by remember { mutableStateOf(false) }
                                Box {
                                    TextButton({ viewMenu = true }) { Text(viewLabel(ref.view), color = Gold); Icon(Icons.Filled.ArrowDropDown, null, tint = Gold) }
                                    DropdownMenu(viewMenu, { viewMenu = false }) {
                                        ReferenceView.entries.forEach { v -> DropdownMenuItem(text = { Text(viewLabel(v)) }, onClick = { viewMenu = false; run { graph.characters.setReferenceView(c.id, ref.id, v) } }) }
                                    }
                                }
                                Text("${ref.width}×${ref.height} · ${stringResource(if (ref.hasAlpha) R.string.transparent_bg else R.string.opaque_bg)}", color = Muted, style = MaterialTheme.typography.bodyMedium)
                                if (ref.isModelSnapshot) Text(stringResource(R.string.from_3d_snapshot), color = GoldLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("from_3d"))
                                Row {
                                    TextButton({ replaceRef = ref.id; pick.launch(imageOnly) }, enabled = !busy) { Text(stringResource(R.string.replace), color = Gold) }
                                    TextButton({ run { graph.characters.removeReference(c.id, ref.id) } }, enabled = !busy) { Text(stringResource(R.string.delete), color = Danger) }
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.add_reference_as), color = Muted)
                    ChoiceChips(ReferenceView.entries, uploadView, { viewLabel(it) }) { uploadView = it }
                    QuietButton(stringResource(R.string.upload_from_gallery), Modifier.fillMaxWidth(), enabled = !busy) { replaceRef = null; pick.launch(imageOnly) }
                    Text(stringResource(R.string.originals_kept), color = Muted, style = MaterialTheme.typography.bodyMedium)
                }

                // 2 · Create a draft
                SectionCard("2 · " + stringResource(R.string.create_draft)) {
                    Text(stringResource(R.string.draft_honesty), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    ChoiceChips(DraftStyle.entries, recipe.style, { stringResource(when (it) { DraftStyle.ORIGINAL -> R.string.style_original; DraftStyle.CUTOUT -> R.string.style_cutout; DraftStyle.STICKER -> R.string.style_sticker }) }) { recipe = recipe.copy(style = it) }
                    Text(stringResource(when (recipe.style) { DraftStyle.ORIGINAL -> R.string.style_original_explain; DraftStyle.CUTOUT -> R.string.style_cutout_explain; DraftStyle.STICKER -> R.string.style_sticker_explain }), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    if (recipe.style != DraftStyle.ORIGINAL) {
                        Text("${stringResource(R.string.background_tolerance)}: ${recipe.tolerance}")
                        Slider(recipe.tolerance.toFloat(), { recipe = recipe.copy(tolerance = Math.round(it)) }, valueRange = 8f..90f, colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
                    }
                    if (recipe.style == DraftStyle.STICKER) {
                        Text(stringResource(R.string.outline_color), color = Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(0xFFFFFFFF, 0xFF0A0A0C, 0xFFD4AF37, 0xFF2E86DE).map { it.toInt() }.forEach { col ->
                                val sel = recipe.outlineColor == col
                                Box(Modifier.size(36.dp).clip(CircleShape).background(Color(col)).border(if (sel) 3.dp else 1.dp, if (sel) Gold else Outline, CircleShape)
                                    .clickable { recipe = recipe.copy(outlineColor = col) }.semantics { contentDescription = "#%06X".format(col and 0xFFFFFF) })
                            }
                        }
                        Text("${stringResource(R.string.outline_width)}: ${"%.1f".format(recipe.outlinePercent)} %")
                        Slider(recipe.outlinePercent.toFloat(), { recipe = recipe.copy(outlinePercent = (Math.round(it * 10) / 10.0)) }, valueRange = 0.4f..4f, colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
                    }
                    if (recipe.style != DraftStyle.ORIGINAL) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(recipe.removeEnclosed, { recipe = recipe.copy(removeEnclosed = it) }, Modifier.testTag("remove_enclosed"), colors = SwitchDefaults.colors(checkedThumbColor = OnAccent, checkedTrackColor = Gold))
                            Spacer(Modifier.width(Space.s)); Text(stringResource(R.string.remove_enclosed), style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(stringResource(R.string.remove_enclosed_explain), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (c.references.any { it.isModelSnapshot } && c.references.any { !it.isModelSnapshot }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(recipe.includeModelSnapshots, { recipe = recipe.copy(includeModelSnapshots = it) }, Modifier.testTag("include_snapshots"), colors = SwitchDefaults.colors(checkedThumbColor = OnAccent, checkedTrackColor = Gold))
                            Spacer(Modifier.width(Space.s)); Text(stringResource(R.string.include_snapshots), style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(stringResource(R.string.include_snapshots_explain), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(recipe.note, { recipe = recipe.copy(note = it.take(200)) }, label = { Text(stringResource(R.string.draft_note)) }, modifier = Modifier.fillMaxWidth())
                    GoldButton(stringResource(R.string.generate_draft), Modifier.fillMaxWidth(), enabled = c.references.isNotEmpty() && !busy) { run { graph.characters.generateDraft(c.id, recipe) } }
                    if (c.references.isEmpty()) Text(stringResource(R.string.add_reference_first), color = GoldLight, style = MaterialTheme.typography.bodyMedium)
                }

                // 3 · Drafts (compare, approve, delete)
                if (c.drafts.isNotEmpty()) SectionCard("3 · " + stringResource(R.string.drafts)) {
                    if (compare.size == 2) {
                        Text(stringResource(R.string.comparison), style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            compare.mapNotNull { did -> c.drafts.firstOrNull { it.id == did } }.forEach { d ->
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    d.images.firstOrNull()?.let { CharImage(graph, c, it.file, 150.dp, recipeLabel(d.recipe)) }
                                    Text(recipeLabel(d.recipe), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    } else Text(stringResource(R.string.compare_hint), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    c.drafts.reversed().forEach { d ->
                        HorizontalDivider(color = Outline)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(d.id in compare, { on -> compare = if (on) (compare + d.id).toList().takeLast(2).toSet() else compare - d.id }, colors = CheckboxDefaults.colors(checkedColor = Gold))
                            Column(Modifier.weight(1f)) {
                                Text(recipeLabel(d.recipe), style = MaterialTheme.typography.titleMedium)
                                Text(formatDate(d.createdAt) + if (d.recipe.note.isNotBlank()) " · ${d.recipe.note}" else "", color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                IdentityLinkText(d.identity, items)
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            d.images.forEach { img -> Column(horizontalAlignment = Alignment.CenterHorizontally) { CharImage(graph, c, img.file, 110.dp, viewLabel(img.view)); Text(viewLabel(img.view), color = Muted, style = MaterialTheme.typography.labelSmall) } }
                        }
                        d.images.forEach { img -> ImageQualityNote(img, if (d.images.size > 1) viewLabel(img.view) else null) }
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            GoldButton(stringResource(R.string.approve_this_version), enabled = !busy) { confirmApprove = d }
                            TextButton({ compare = compare - d.id; run { graph.characters.deleteDraft(c.id, d.id) } }, enabled = !busy) { Text(stringResource(R.string.delete_draft), color = Danger) }
                        }
                    }
                }

                // 4 · Approved versions
                if (c.versions.isNotEmpty()) SectionCard("4 · " + stringResource(R.string.approved_versions)) {
                    c.versions.reversed().forEach { v ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            v.images.firstOrNull()?.let { CharImage(graph, c, it.file, 72.dp, stringResource(R.string.version_n, v.version)) }
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.version_n, v.version) + " · " + recipeLabel(v.recipe), style = MaterialTheme.typography.titleMedium)
                                Text(formatDate(v.approvedAt), color = Muted, style = MaterialTheme.typography.bodyMedium)
                                IdentityLinkText(v.identity, items)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                if (v.version == c.activeVersion) StatusChip(stringResource(R.string.in_use), Ok)
                                if (v.version == c.lockedVersion) StatusChip(stringResource(R.string.identity_locked_chip), Gold)
                            }
                        }
                        val locked = c.lockedVersion
                        if (v.version != c.activeVersion) Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton({ if (locked != null && v.version != locked) confirmUseOther = v.version else run { graph.characters.restoreVersion(c.id, v.version) } }, enabled = !busy) { Text(stringResource(R.string.use_this_version), color = Gold) }
                            if (v.version != locked) TextButton({ run { graph.characters.deleteVersion(c.id, v.version) } }, enabled = !busy) { Text(stringResource(R.string.delete), color = Danger) }
                        }
                        if (locked != null && v.version != locked) TextButton({ confirmMakeLocked = v.version }, enabled = !busy) { Text(stringResource(R.string.identity_make_locked), color = Muted) }
                    }
                    Text(stringResource(R.string.versions_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    QuietButton(stringResource(R.string.export_package), Modifier.fillMaxWidth().testTag("export_package"), enabled = !busy) { exportPackage.launch(CharacterPackage.fileName(c)) }
                    Text(stringResource(R.string.export_package_explain), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            val threeDSections: @Composable () -> Unit = {
                // 3D: two separate workflows. A builds a model from pictures on the phone; B imports a model file.
                c.model?.let { m ->
                    SectionCard(stringResource(R.string.current_model), modifier = Modifier.bringIntoViewRequester(currentModelInView)) {
                        Box(Modifier.testTag("current_model_origin")) { KeyValue(stringResource(R.string.model_origin), stringResource(if (m.origin == ModelOrigin.GENERATED) R.string.origin_GENERATED else R.string.origin_IMPORTED)) }
                        if (m.origin == ModelOrigin.IMPORTED) KeyValue(stringResource(R.string.file), m.sourceName)
                        KeyValue(stringResource(R.string.format), m.info.format.name)
                        KeyValue(stringResource(R.string.meshes_materials), "${m.info.meshes} / ${m.info.materials}")
                        KeyValue(stringResource(R.string.rigged), stringResource(if (m.info.hasSkin) R.string.yes else R.string.no))
                        if (m.origin == ModelOrigin.IMPORTED) KeyValue(stringResource(R.string.animations), m.info.animations.toString())
                        m.report?.let { r -> Text(stringResource(R.string.triangles_n, r.triangles), color = Muted, style = MaterialTheme.typography.bodyMedium) }
                        IdentityLinkText(m.identity, items)
                        if (m.origin == ModelOrigin.GENERATED) Text(stringResource(R.string.proxy_label), color = GoldLight, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("proxy_label"))
                        var analysis by remember(m.file) { mutableStateOf<ModelAnalysis?>(null) }
                        LaunchedEffect(m.file) { analysis = runCatching { graph.characters.analyzeModel(graph.characters.file(c, m.file)) }.getOrNull() }
                        analysis?.let { ModelReportCard(it) }
                        GoldButton(stringResource(R.string.open_3d_viewer), Modifier.fillMaxWidth().testTag("open_3d_viewer")) { open3d(c.id, null) }
                        QuietButton(stringResource(R.string.export_glb), Modifier.fillMaxWidth().testTag("export_glb"), enabled = !busy) { exportModel.launch(m.sourceName.substringBeforeLast('.').ifBlank { c.name } + "." + m.file.substringAfterLast('.', "glb")) }
                        TextButton({ run { graph.characters.removeModel(c.id) } }, enabled = !busy) { Text(stringResource(R.string.remove_model), color = Danger) }
                    }
                }
                Text(stringResource(R.string.model_3d_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)

                SectionCard(stringResource(R.string.model_from_images_title), modifier = Modifier.testTag("section_3d_from_images")) {
                    Text(stringResource(R.string.model_from_images_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        QuietButton(stringResource(R.string.upload_turnaround_sheet), Modifier.weight(1f), enabled = !busy) { pickTarget = "sheet"; pickModelImage.launch(imageOnly) }
                        QuietButton(stringResource(R.string.add_single_view), Modifier.weight(1f), enabled = !busy) { pickTarget = "single"; pickModelImage.launch(imageOnly) }
                    }
                    if (pickTarget == null || pickTarget == "single") ChoiceChips(listOf(TurnaroundView.FRONT, TurnaroundView.SIDE, TurnaroundView.BACK), singleView, { turnaroundLabel(it) }) { singleView = it }
                    c.modelInputs.forEach { inp ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            CharImage(graph, c, inp.file, 72.dp, turnaroundLabel(inp.view))
                            Column(Modifier.weight(1f)) {
                                var menu by remember { mutableStateOf(false) }
                                Box {
                                    TextButton({ menu = true }, enabled = !busy) { Text(turnaroundLabel(inp.view), color = if (inp.view == TurnaroundView.UNUSED) Muted else Gold); Icon(Icons.Filled.ArrowDropDown, null, tint = Gold) }
                                    DropdownMenu(menu, { menu = false }) {
                                        TurnaroundView.entries.forEach { v -> DropdownMenuItem(text = { Text(turnaroundLabel(v)) }, onClick = { menu = false; run { graph.characters.setModelInputView(c.id, inp.id, v) } }) }
                                    }
                                }
                                Text("${inp.width}×${inp.height} · ${inp.sourceName}", color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                inp.warnings.forEach { w -> Text("⚠ " + stringResource(cutoutWarningRes(w)), color = GoldLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("input_warning")) }
                            }
                            IconButton({ run { graph.characters.removeModelInput(c.id, inp.id) } }, enabled = !busy) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = Danger) }
                        }
                    }
                    if (c.modelInputs.any { it.view == TurnaroundView.SIDE }) Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(sideFacesRight, { sideFacesRight = it }, colors = SwitchDefaults.colors(checkedThumbColor = OnAccent, checkedTrackColor = Gold))
                        Spacer(Modifier.width(Space.s)); Text(stringResource(R.string.side_faces_right), style = MaterialTheme.typography.bodyMedium)
                    }
                    GoldButton(stringResource(R.string.generate_3d_model), Modifier.fillMaxWidth().bringIntoViewRequester(generateInView).testTag("generate_3d"), enabled = !busy && c.modelInputs.any { it.view == TurnaroundView.FRONT }) {
                        run { graph.characters.generateModelDraft(c.id, sideFacesRight) }
                    }
                    if (c.modelInputs.none { it.view == TurnaroundView.FRONT }) Text(stringResource(R.string.cerr_no_front_view), color = GoldLight, style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.model_from_images_limits), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    if (c.modelDrafts.isNotEmpty()) {
                        HorizontalDivider(color = Outline)
                        Text(stringResource(R.string.model_drafts_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.model_drafts_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
                        c.modelDrafts.reversed().forEach { d ->
                            val newest = d.id == c.modelDrafts.last().id
                            Column(Modifier.fillMaxWidth().let { if (newest) it.bringIntoViewRequester(newestDraftInView) else it }.testTag("model_draft"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(formatDate(d.createdAt) + " · " + stringResource(if (d.report.method == "silhouette_hull") R.string.method_silhouette_hull else R.string.method_front_inflation), style = MaterialTheme.typography.bodyMedium)
                                Text(stringResource(R.string.triangles_n, d.report.triangles) + " · %.1f MB".format(d.bytes / 1_048_576.0), color = Muted, style = MaterialTheme.typography.bodyMedium)
                                d.report.warnings.forEach { w -> warningRes(w)?.let { Text("• " + stringResource(it), color = GoldLight, style = MaterialTheme.typography.bodyMedium) } }
                                IdentityLinkText(d.identity, items)
                                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                    GoldButton(stringResource(R.string.preview_3d), Modifier.testTag("preview_model_draft"), enabled = !busy) { open3d(c.id, d.id) }
                                    TextButton({ confirmUseDraft = d }, enabled = !busy) { Text(stringResource(R.string.use_this_model), color = Gold) }
                                    TextButton({ run { graph.characters.deleteModelDraft(c.id, d.id) } }, enabled = !busy) { Text(stringResource(R.string.delete), color = Danger) }
                                }
                            }
                        }
                    }
                }

                SectionCard(stringResource(R.string.model_import_title)) {
                    Text(stringResource(R.string.model_import_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    QuietButton(stringResource(if (c.model != null) R.string.replace_model else R.string.import_3d_model), Modifier.fillMaxWidth(), enabled = !busy) { importModel.launch(MODEL_MIME_TYPES) }
                    BlenderGuide()
                }
            }
            // The identity card appears only when there is something to show or do; on 3D characters it follows the 3D work.
            val identity: @Composable () -> Unit = { if (identitySectionUseful(c, items)) IdentitySection(graph, c, items, busy) { b -> run(b) } }
            val rigSection: @Composable () -> Unit = { RigSection(graph, c, items, "5", busy, { info = it }) { b -> run(b) } }
            if (c.kind == CharacterKind.THREE_D) { threeDSections(); identity(); twoDSections(); rigSection() } else { identity(); twoDSections(); rigSection(); threeDSections() }

            val deleteLockedMsg = stringResource(R.string.identity_delete_locked)
            OutlinedButton({ if (c.lockedVersion != null) error = deleteLockedMsg else confirmDelete = true }, Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Danger)) { Text(stringResource(R.string.delete_character)) }
            Text(stringResource(R.string.character_privacy), color = Muted, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(Space.xl))
        }
    }

    confirmUseDraft?.let { d ->
        ConfirmDialog(stringResource(R.string.use_model_q), stringResource(R.string.use_model_explain), stringResource(R.string.use_this_model), destructive = false, onDismiss = { confirmUseDraft = null }) {
            confirmUseDraft = null; run { graph.characters.useModelDraft(c.id, d.id) }
        }
    }
    confirmApprove?.let { d ->
        // With a locked identity (own or followed), approval goes through the identity review.
        var review by remember(d.id) { mutableStateOf<DraftReviewData?>(null) }
        var loaded by remember(d.id) { mutableStateOf(false) }
        LaunchedEffect(d.id) { review = runCatching { graph.characters.reviewData(c.id, d.id) }.getOrNull(); loaded = true }
        val r = review
        if (loaded && r != null) IdentityReviewDialog(r, graph.characters.file(c, d.images.first().file), onDismiss = { confirmApprove = null }) { rv ->
            confirmApprove = null; run { graph.characters.approve(c.id, d.id, rv); info = approvedMsg }
        } else if (loaded) {
            val explain = c.lockedVersion?.let { stringResource(R.string.approve_explain_locked, it) } ?: stringResource(R.string.approve_explain)
            ConfirmDialog(stringResource(R.string.approve_q), explain, stringResource(R.string.approve), destructive = false, onDismiss = { confirmApprove = null }) {
                confirmApprove = null; run { graph.characters.approve(c.id, d.id); info = approvedMsg }
            }
        }
    }
    confirmUseOther?.let { v ->
        ConfirmDialog(stringResource(R.string.identity_use_other_q), stringResource(R.string.identity_use_other_explain, v, c.lockedVersion ?: 0), stringResource(R.string.use_this_version), destructive = false,
            onDismiss = { confirmUseOther = null }) { confirmUseOther = null; run { graph.characters.restoreVersion(c.id, v, confirmed = true) } }
    }
    confirmMakeLocked?.let { v ->
        ConfirmDialog(stringResource(R.string.identity_change_q), stringResource(R.string.identity_change_explain, v), stringResource(R.string.identity_make_locked),
            onDismiss = { confirmMakeLocked = null }) { confirmMakeLocked = null; run { graph.characters.changeLockedVersion(c.id, v) } }
    }
    if (confirmDelete) ConfirmDialog(stringResource(R.string.delete_character_q, c.name), stringResource(R.string.delete_character_explain, assigned.size), stringResource(R.string.delete),
        onDismiss = { confirmDelete = false }) {
        confirmDelete = false
        // Deleted first: if that is refused (e.g. a locked identity), the channels keep their character.
        run { graph.characters.delete(c.id); assigned.forEach { ch -> graph.channels.assignCharacter(ch.id, null) }; back() }
    }
    if (renaming) NameDialog(stringResource(R.string.rename), stringResource(R.string.character_name), c.name, onDismiss = { renaming = false }) { n -> renaming = false; run { graph.characters.rename(c.id, n) } }

}
