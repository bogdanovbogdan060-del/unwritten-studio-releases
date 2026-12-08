package studio.unwritten.app.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import studio.unwritten.app.R
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.model.ProjectStatus
import studio.unwritten.core.model.Stage

// ------------------------------------------------------------------ containers

@Composable
fun SectionCard(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Charcoal, contentColor = Ivory),
        border = BorderStroke(1.dp, Outline)) {
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            if (title != null) Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = Gold, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
fun ScreenTitle(text: String, sub: String? = null) {
    Column(Modifier.padding(bottom = Space.s)) {
        Text(text, style = MaterialTheme.typography.displaySmall, color = Ivory, modifier = Modifier.semantics { heading() })
        if (sub != null) Text(sub, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

/** What to do next when a list is empty. */
@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, action: String? = null, onAction: () -> Unit = {}) {
    SectionCard {
        Column(Modifier.fillMaxWidth().padding(vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Icon(icon, null, tint = Gold, modifier = Modifier.size(40.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(text, color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            if (action != null) GoldButton(action, Modifier.padding(top = Space.s), onClick = onAction)
        }
    }
}

/** A tappable settings/navigation row with icon, title, optional value and chevron. */
@Composable
fun SettingsRow(icon: ImageVector?, title: String, value: String? = null, onClick: () -> Unit) {
    Surface(color = Charcoal, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Outline), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.l, vertical = 14.dp).heightIn(min = 24.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            if (icon != null) Icon(icon, null, tint = Gold)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (value != null) Text(value, color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
            Icon(Icons.Filled.ChevronRight, null, tint = Muted)
        }
    }
}

@Composable
fun KeyValue(k: String, v: String, valueColor: Color = Ivory) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(k, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(v, color = valueColor, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1f, fill = false))
    }
}

@Composable
fun StatusChip(text: String, color: Color) {
    Surface(color = color.copy(alpha = 0.14f), shape = RoundedCornerShape(50), border = BorderStroke(1.dp, color.copy(alpha = 0.6f))) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
fun RowCenter(content: @Composable RowScope.() -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s), content = content)

/** Wrapping row of choice chips (long translations wrap instead of being clipped). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T?, label: @Composable (T) -> String, enabled: Boolean = true, tag: String? = null, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        options.forEach { o -> FilterChip(o == selected, { onSelect(o) }, enabled = enabled, label = { Text(label(o)) }, modifier = if (tag != null) Modifier.testTag("${tag}_$o") else Modifier) }
    }
}

@Composable
fun Toggle(label: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f), color = if (enabled) Ivory else Muted)
        Switch(value, onChange, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = OnAccent))
    }

// ------------------------------------------------------------------ buttons and feedback

@Composable
fun GoldButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = OnAccent)) {
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ivory)) { Text(text, textAlign = TextAlign.Center) }

@Composable
fun ErrorText(text: String?) { if (text != null) Text("⚠ $text", color = Danger, style = MaterialTheme.typography.bodyMedium) }

@Composable
fun SuccessText(text: String?) { if (text != null) Text("✓ $text", color = Ok, style = MaterialTheme.typography.bodyMedium) }

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, destructive: Boolean = true, onDismiss: () -> Unit, onConfirm: () -> Unit) =
    AlertDialog(onDismissRequest = onDismiss, containerColor = Charcoal, titleContentColor = Ivory, textContentColor = Ivory,
        title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onConfirm) { Text(confirm, color = if (destructive) Danger else Gold) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = Ivory) } })

@Composable
fun LoadingBox(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(Space.xl), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }

// ------------------------------------------------------------------ labels

@Composable
fun projectStatusLabel(s: ProjectStatus): Pair<String, Color> = when (s) {
    ProjectStatus.DRAFT -> stringResource(R.string.status_draft) to Muted
    ProjectStatus.QUEUED -> stringResource(R.string.status_queued) to GoldLight
    ProjectStatus.RUNNING -> stringResource(R.string.status_running) to Gold
    ProjectStatus.PAUSED -> stringResource(R.string.status_paused) to Muted
    ProjectStatus.COMPLETED -> stringResource(R.string.status_completed) to Ok
    ProjectStatus.FAILED -> stringResource(R.string.status_failed) to Danger
    ProjectStatus.CANCELLED -> stringResource(R.string.status_cancelled) to Muted
}

@Composable
fun stageLabel(s: Stage): String = stringResource(stageRes(s))

fun stageRes(s: Stage): Int = when (s) {
    Stage.TOPIC_ANALYSIS -> R.string.stage_TOPIC_ANALYSIS; Stage.RESEARCH -> R.string.stage_RESEARCH
    Stage.SOURCE_VERIFICATION -> R.string.stage_SOURCE_VERIFICATION; Stage.STORY_DEVELOPMENT -> R.string.stage_STORY_DEVELOPMENT
    Stage.HOOK_GENERATION -> R.string.stage_HOOK_GENERATION; Stage.SCRIPT_GENERATION -> R.string.stage_SCRIPT_GENERATION
    Stage.SCRIPT_QC -> R.string.stage_SCRIPT_QC; Stage.NARRATION -> R.string.stage_NARRATION
    Stage.VISUAL_PLANNING -> R.string.stage_VISUAL_PLANNING; Stage.VISUAL_PRODUCTION -> R.string.stage_VISUAL_PRODUCTION
    Stage.CHARACTER_ANIMATION -> R.string.stage_CHARACTER_ANIMATION; Stage.VIDEO_EDITING -> R.string.stage_VIDEO_EDITING
    Stage.SUBTITLES -> R.string.stage_SUBTITLES; Stage.SOUND_DESIGN -> R.string.stage_SOUND_DESIGN
    Stage.THUMBNAIL -> R.string.stage_THUMBNAIL; Stage.METADATA -> R.string.stage_METADATA
    Stage.RENDER -> R.string.stage_RENDER; Stage.FINAL_QC -> R.string.stage_FINAL_QC; Stage.EXPORT -> R.string.stage_EXPORT
}

/** Plain-language explanation of a structured error code, in the interface language. */
@Composable
fun errorExplanation(code: String): String = stringResource(errorRes(code))

fun errorExplanation(ctx: Context, code: String): String = ctx.getString(errorRes(code))

private fun errorRes(code: String): Int = when (code) {
    "E-LLM-001" -> R.string.err_llm_001
    "E-LLM-002" -> R.string.err_llm_002
    "E-LLM-003" -> R.string.err_llm_003
    "E-LLM-004" -> R.string.err_llm_004
    "E-RES-002" -> R.string.err_res_002
    "E-RES-003" -> R.string.err_res_003
    "E-RES-004" -> R.string.err_res_004
    "E-SCR-001" -> R.string.err_scr_001
    "E-TTS-001" -> R.string.err_tts_001
    "E-TTS-002" -> R.string.err_tts_002
    "E-REN-001" -> R.string.err_ren_001
    "E-REN-002" -> R.string.err_ren_002
    "E-REN-003" -> R.string.err_ren_003
    "E-QA-001" -> R.string.err_qa_001
    "P-RES-001" -> R.string.err_p_res_001
    "P-RES-002" -> R.string.err_p_res_002
    "P-RES-003" -> R.string.err_p_res_003
    "E-USR-001" -> R.string.err_usr_001
    else -> R.string.err_unexpected
}

/**
 * Launches UI work (state updates, navigation) that calls suspending repository functions. Pinned to the main
 * thread so code after a background suspension never touches UI or navigation from a worker thread.
 */
fun kotlinx.coroutines.CoroutineScope.launchUi(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) =
    launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
        // An error in a button action is shown to the user (snackbar), never allowed to crash the app.
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { UiErrors.report(e) }
    }

/** App-wide channel for errors from UI actions; AppRoot shows them in a snackbar. */
object UiErrors {
    private val _errors = kotlinx.coroutines.flow.MutableSharedFlow<Throwable>(extraBufferCapacity = 8)
    val errors: kotlinx.coroutines.flow.SharedFlow<Throwable> = _errors
    fun report(t: Throwable) { android.util.Log.w("Unwritten", "UI action failed", t); _errors.tryEmit(t) }
}

/** Code of a library error, if it has one (character/3D codes are translated; others fall back to the message). */
private fun errorCode(e: Throwable): String? = when (e) {
    is studio.unwritten.core.character.CharacterException -> e.code
    is studio.unwritten.core.character.ModelException -> e.code
    else -> null
}

private val characterErrorRes: Map<String, Int> = mapOf(
    "name_required" to R.string.cerr_name_required, "not_found" to R.string.cerr_not_found, "file_too_large" to R.string.cerr_file_too_large,
    "not_image" to R.string.cerr_not_image, "image_too_small" to R.string.cerr_image_too_small, "no_references" to R.string.cerr_no_references,
    "reference_unreadable" to R.string.cerr_reference_unreadable, "version_in_use" to R.string.cerr_version_in_use,
    "model_too_large" to R.string.cerr_model_too_large, "model_is_image" to R.string.cerr_model_is_image, "model_fbx" to R.string.cerr_model_fbx,
    "model_obj" to R.string.cerr_model_obj, "model_blend" to R.string.cerr_model_blend, "model_zip" to R.string.cerr_model_zip,
    "model_not_gltf" to R.string.cerr_model_not_gltf, "model_truncated" to R.string.cerr_model_truncated, "model_version" to R.string.cerr_model_version,
    "model_external" to R.string.cerr_model_external, "model_invalid" to R.string.cerr_model_invalid, "model_no_mesh" to R.string.cerr_model_no_mesh,
    "sheet_no_figures" to R.string.cerr_sheet_no_figures, "input_is_model" to R.string.cerr_input_is_model, "no_front_view" to R.string.cerr_no_front_view,
    "view_empty" to R.string.cerr_view_empty, "empty_mesh" to R.string.cerr_empty_mesh, "generated_invalid" to R.string.cerr_generated_invalid,
    "identity_locked" to R.string.cerr_identity_locked, "identity_not_locked" to R.string.cerr_identity_not_locked,
    "identity_needs_approved" to R.string.cerr_identity_needs_approved, "identity_damaged" to R.string.cerr_identity_damaged,
    "identity_invalid" to R.string.cerr_identity_invalid, "package_check_failed" to R.string.cerr_package_check_failed, "identity_review_needed" to R.string.cerr_identity_review_needed,
    "rig_exists" to R.string.cerr_rig_exists, "rig_too_large" to R.string.cerr_rig_too_large, "rig_not_layers" to R.string.cerr_rig_not_layers, "rig_no_layers" to R.string.cerr_rig_no_layers, "rig_too_many_layers" to R.string.cerr_rig_too_many_layers, "rig_missing" to R.string.cerr_rig_missing, "rig_part_missing" to R.string.cerr_rig_part_missing, "rig_parent_loop" to R.string.cerr_rig_parent_loop, "rig_bad_limits" to R.string.cerr_rig_bad_limits, "rig_variant_missing" to R.string.cerr_rig_variant_missing, "rig_needs_approval" to R.string.cerr_rig_needs_approval,
)

/** The text shown for an error, in the interface language where the error has a known code. */
fun userMessage(ctx: Context, e: Throwable): String {
    errorCode(e)?.let { code -> characterErrorRes[code]?.let { return ctx.getString(it) } }
    if (e is android.content.ActivityNotFoundException) return ctx.getString(R.string.err_no_app_to_open)
    val io = generateSequence(e) { it.cause }.firstOrNull { it is java.io.IOException }
    if (io?.message?.contains("ENOSPC") == true || io?.message?.contains("No space left", ignoreCase = true) == true) return ctx.getString(R.string.err_storage_full)
    return e.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.err_unexpected)
}

@Composable
fun userMessage(e: Throwable): String = userMessage(androidx.compose.ui.platform.LocalContext.current, e)
