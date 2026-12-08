package studio.unwritten.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.character.*
import studio.unwritten.core.model.CharacterExpression
import studio.unwritten.core.model.CharacterPose

fun poseRes(p: CharacterPose) = when (p) {
    CharacterPose.STANDING -> R.string.pose_standing; CharacterPose.POINTING -> R.string.pose_pointing; CharacterPose.ARMS_CROSSED -> R.string.pose_arms_crossed
    CharacterPose.PRESENTING -> R.string.pose_presenting; CharacterPose.THINKING -> R.string.pose_thinking
}

fun expressionRes(e: CharacterExpression) = when (e) {
    CharacterExpression.NEUTRAL -> R.string.expr_neutral; CharacterExpression.SKEPTICAL -> R.string.expr_skeptical; CharacterExpression.SERIOUS -> R.string.expr_serious
    CharacterExpression.SURPRISED -> R.string.expr_surprised; CharacterExpression.KNOWING -> R.string.expr_knowing
}

private fun paletteVerdictRes(v: PaletteVerdict) = when (v) { PaletteVerdict.EXACT -> R.string.palette_exact; PaletteVerdict.CLOSE -> R.string.palette_close; PaletteVerdict.MISSING -> R.string.palette_missing }

private fun rigWarningRes(w: RigWarning) = when (w) {
    RigWarning.SILHOUETTE_DIFFERS -> R.string.rw_silhouette; RigWarning.PALETTE_COLOUR_MISSING -> R.string.rw_palette
    RigWarning.IDENTITY_NOT_CUT_OUT -> R.string.rw_not_cut_out; RigWarning.NO_HEAD -> R.string.rw_no_head
    RigWarning.UNRECOGNISED_PARTS -> R.string.rw_unrecognised; RigWarning.NO_IDENTITY -> R.string.rw_no_identity
}

/**
 * Cut-out rig of a character: import of layered artwork, the automatic rig and its comparison with the identity,
 * a live preview of poses and expressions, joint and pose editing, use in videos (confirmed) and exports.
 */
@Composable
fun RigSection(graph: AppGraph, c: LibraryCharacter, items: List<LibraryCharacter>, number: String, busy: Boolean, setInfo: (String) -> Unit, run: (suspend () -> Unit) -> Unit) {
    val rig = c.rig
    var confirmReplace by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf(false) }
    var confirmUse by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var pose by remember { mutableStateOf(CharacterPose.STANDING) }
    var expr by remember { mutableStateOf(CharacterExpression.NEUTRAL) }
    var editing by remember(rig?.id) { mutableStateOf<Map<String, Float>?>(null) }
    var editPart by remember { mutableStateOf<RigPart?>(null) }
    var showGuide by remember { mutableStateOf(rig == null) }
    var showParts by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { val r = replace; run { graph.characters.importRig(c.id, uri, r) } }; replace = false }
    val oraDone = stringResource(R.string.rig_ora_exported)
    val seqDone = stringResource(R.string.rig_sequence_exported)
    val exportOra = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/openraster")) { uri -> if (uri != null) run { graph.characters.exportRigOra(c.id, uri); setInfo(oraDone) } }
    val exportSeq = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) { val p = pose; val e = expr; run { val n = graph.characters.exportRigSequence(c.id, p, e, uri); setInfo(seqDone.format(n)) } }
    }
    val types = arrayOf("image/openraster", "application/zip", "application/x-zip-compressed", "application/octet-stream")

    SectionCard("$number · " + stringResource(R.string.rig_title), Modifier.testTag("rig_section")) {
        Text(stringResource(R.string.rig_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
        TextButton({ showGuide = !showGuide }) { Text(stringResource(if (showGuide) R.string.rig_guide_hide else R.string.rig_guide_show), color = Gold) }
        if (showGuide) Column(Modifier.testTag("rig_guide"), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            listOf(R.string.rig_guide_1, R.string.rig_guide_2, R.string.rig_guide_3, R.string.rig_guide_4, R.string.rig_guide_5)
                .forEachIndexed { i, r -> Text("${i + 1}. " + stringResource(r), style = MaterialTheme.typography.bodySmall) }
        }
        if (rig == null) {
            GoldButton(stringResource(R.string.rig_import), Modifier.fillMaxWidth().testTag("import_rig"), enabled = !busy) { replace = false; importer.launch(types) }
            return@SectionCard
        }
        // what was imported and how it compares with the identity
        Text(stringResource(R.string.rig_summary, rig.parts.size, rig.groups.size, rig.canvasWidth, rig.canvasHeight), modifier = Modifier.testTag("rig_summary"))
        val v = rig.validation
        v.silhouetteIoU?.let { KeyValue(stringResource(R.string.rig_silhouette_match), "%.0f %%".format(it * 100), if (it >= 0.8) Ok else GoldLight) }
        v.palette.forEach { m -> Text("${m.name}: " + stringResource(paletteVerdictRes(m.verdict)) + " · ΔE %.1f".format(m.deltaE), style = MaterialTheme.typography.bodySmall,
            color = if (m.verdict == PaletteVerdict.MISSING) GoldLight else Muted) }
        v.warnings.forEach { w -> Text("⚠ " + stringResource(rigWarningRes(w)) + if (w == RigWarning.UNRECOGNISED_PARTS) " (${v.unrecognised.joinToString()})" else "",
            color = GoldLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("rig_warning")) }
        IdentityLinkText(rig.identity, items)
        TextButton({ run { graph.characters.revalidateRig(c.id) } }, enabled = !busy, modifier = Modifier.testTag("rig_revalidate")) { Text(stringResource(R.string.rig_revalidate), color = Gold) }

        // live preview (software compositor, the same drawing as image-sequence export)
        ChoiceChips(CharacterPose.entries, pose, { stringResource(poseRes(it)) }) { pose = it; editing = null }
        ChoiceChips(CharacterExpression.entries, expr, { stringResource(expressionRes(it)) }) { expr = it }
        val angles = editing ?: Rigging.poseAngles(rig, pose)
        val state = RigState(angles, Rigging.expressionVariants(rig, expr))
        var preview by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
        LaunchedEffect(rig, state) { preview = runCatching { graph.characters.renderRig(c.id, state) }.getOrNull() }
        Checker(Modifier.fillMaxWidth().height(300.dp).testTag("rig_preview")) {
            preview?.let { Image(it.asImageBitmap(), stringResource(R.string.rig_preview), Modifier.fillMaxSize().padding(Space.s)) }
        }

        // pose editor: one slider per joint, within its limits
        if (editing == null) QuietButton(stringResource(R.string.rig_edit_pose, stringResource(poseRes(pose))), Modifier.fillMaxWidth().testTag("edit_rig_pose"), enabled = !busy) { editing = Rigging.poseAngles(rig, pose) }
        else {
            rig.parts.filter { it.group == null && it.maxAngle > it.minAngle }.forEach { p ->
                val a = editing!![p.id] ?: 0f
                Text("${p.name}: %.0f°".format(a), style = MaterialTheme.typography.bodySmall)
                Slider(a, { x -> editing = editing!! + (p.id to x) }, Modifier.testTag("rig_angle_${p.id}"), valueRange = p.minAngle..p.maxAngle,
                    colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                val name = pose.name
                GoldButton(stringResource(R.string.rig_save_pose), Modifier.weight(1f).testTag("save_rig_pose"), enabled = !busy) {
                    val e = editing!!.filterValues { it != 0f }; editing = null
                    run { graph.characters.saveRigPose(c.id, RigPose(name, e)) }
                }
                TextButton({ editing = null }) { Text(stringResource(R.string.cancel), color = Muted) }
            }
        }
        if (rig.poses.any { it.name.equals(pose.name, true) }) TextButton({ val n = pose.name; run { graph.characters.deleteRigPose(c.id, n) } }, enabled = !busy) {
            Text(stringResource(R.string.rig_reset_pose), color = Muted)
        }

        // joints
        TextButton({ showParts = !showParts }, Modifier.testTag("rig_parts_toggle")) { Text(stringResource(R.string.rig_parts_n, rig.parts.size), color = Gold) }
        if (showParts) rig.parts.sortedByDescending { it.z }.forEachIndexed { i, p ->
            Row(Modifier.fillMaxWidth().testTag("rig_part_$i"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name + (p.group?.let { " · $it=${p.variant}" } ?: ""), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.rig_part_detail, rig.parts.firstOrNull { it.id == p.parent }?.name ?: "—", p.minAngle.toInt(), p.maxAngle.toInt()),
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                TextButton({ editPart = p }, enabled = !busy) { Text(stringResource(R.string.edit), color = Gold) }
            }
        }

        // use in videos: an explicit decision; existing projects keep what they were made with
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.rig_use_in_videos))
                Text(stringResource(if (c.approved == null) R.string.rig_needs_approval else R.string.rig_use_explain), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            Switch(rig.useInVideos, { on -> if (on) confirmUse = true else run { graph.characters.setRigInVideos(c.id, false) } }, Modifier.testTag("rig_in_videos"),
                enabled = !busy && (rig.useInVideos || c.approved != null), colors = SwitchDefaults.colors(checkedThumbColor = OnAccent, checkedTrackColor = Gold))
        }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            QuietButton(stringResource(R.string.rig_export_ora), Modifier.testTag("export_rig_ora"), enabled = !busy) { exportOra.launch(c.name.filter { it.isLetterOrDigit() || it == ' ' }.trim().ifBlank { "character" } + ".ora") }
            QuietButton(stringResource(R.string.rig_export_sequence), Modifier.testTag("export_rig_sequence"), enabled = !busy) { exportSeq.launch("${c.name.filter { it.isLetterOrDigit() }.ifBlank { "character" }}_${pose.name.lowercase()}.zip") }
        }
        Text(stringResource(R.string.rig_export_explain), color = Muted, style = MaterialTheme.typography.bodySmall)
        Row {
            TextButton({ confirmReplace = true }, enabled = !busy) { Text(stringResource(R.string.rig_replace), color = Gold) }
            TextButton({ confirmRemove = true }, enabled = !busy, modifier = Modifier.testTag("remove_rig")) { Text(stringResource(R.string.rig_remove), color = Danger) }
        }
    }

    if (confirmUse) ConfirmDialog(stringResource(R.string.rig_use_q), stringResource(R.string.rig_use_q_explain), stringResource(R.string.rig_use_confirm), destructive = false, onDismiss = { confirmUse = false }) {
        confirmUse = false; run { graph.characters.setRigInVideos(c.id, true) }
    }
    if (confirmReplace) ConfirmDialog(stringResource(R.string.rig_replace_q), stringResource(R.string.rig_replace_explain), stringResource(R.string.rig_replace), onDismiss = { confirmReplace = false }) {
        confirmReplace = false; replace = true; importer.launch(types)
    }
    if (confirmRemove) ConfirmDialog(stringResource(R.string.rig_remove_q), stringResource(R.string.rig_remove_explain), stringResource(R.string.rig_remove), onDismiss = { confirmRemove = false }) {
        confirmRemove = false; run { graph.characters.removeRig(c.id) }
    }
    editPart?.let { p -> RigPartDialog(rig!!, p, onDismiss = { editPart = null }) { px, py, parent, lo, hi -> editPart = null; run { graph.characters.editRigPart(c.id, p.id, px, py, parent, lo, hi) } } }
}

@Composable
private fun RigPartDialog(rig: CharacterRig, p: RigPart, onDismiss: () -> Unit, onSave: (Float, Float, String?, Float, Float) -> Unit) {
    var px by remember { mutableStateOf(p.pivotX.toInt().toString()) }
    var py by remember { mutableStateOf(p.pivotY.toInt().toString()) }
    var lo by remember { mutableStateOf(p.minAngle.toInt().toString()) }
    var hi by remember { mutableStateOf(p.maxAngle.toInt().toString()) }
    var parent by remember { mutableStateOf(p.parent) }
    var menu by remember { mutableStateOf(false) }
    val ok = listOf(px, py, lo, hi).all { it.toFloatOrNull() != null }
    AlertDialog(onDismissRequest = onDismiss, containerColor = Charcoal, titleContentColor = Ivory, textContentColor = Ivory, modifier = Modifier.testTag("rig_part_dialog"),
        title = { Text(p.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.rig_pivot_explain), color = Muted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    OutlinedTextField(px, { px = it }, Modifier.weight(1f), label = { Text("X") }, singleLine = true)
                    OutlinedTextField(py, { py = it }, Modifier.weight(1f), label = { Text("Y") }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    OutlinedTextField(lo, { lo = it }, Modifier.weight(1f).testTag("rig_min_angle"), label = { Text(stringResource(R.string.rig_min_angle)) }, singleLine = true)
                    OutlinedTextField(hi, { hi = it }, Modifier.weight(1f).testTag("rig_max_angle"), label = { Text(stringResource(R.string.rig_max_angle)) }, singleLine = true)
                }
                Box {
                    TextButton({ menu = true }) { Text(stringResource(R.string.rig_attached_to, rig.parts.firstOrNull { it.id == parent }?.name ?: "—"), color = Gold) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("—") }, { parent = null; menu = false })
                        rig.parts.filter { it.id != p.id && it.group == null }.forEach { q -> DropdownMenuItem({ Text(q.name) }, { parent = q.id; menu = false }) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onSave(px.toFloat(), py.toFloat(), parent, lo.toFloat(), hi.toFloat()) }, enabled = ok, modifier = Modifier.testTag("rig_part_save")) { Text(stringResource(R.string.save), color = Gold) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = Muted) } })
}
