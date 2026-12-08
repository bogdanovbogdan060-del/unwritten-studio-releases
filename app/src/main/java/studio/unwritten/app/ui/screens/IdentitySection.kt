package studio.unwritten.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.verticalScroll
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.character.*

@Composable
fun identityChangeLabel(c: IdentityChange) = stringResource(when (c) {
    IdentityChange.LOCKED -> R.string.identity_change_LOCKED; IdentityChange.PALETTE -> R.string.identity_change_PALETTE
    IdentityChange.CHECKLIST -> R.string.identity_change_CHECKLIST; IdentityChange.CLOSE_UP -> R.string.identity_change_CLOSE_UP
    IdentityChange.CANONICAL_VERSION -> R.string.identity_change_CANONICAL_VERSION; IdentityChange.UNLOCKED -> R.string.identity_change_UNLOCKED
})

/** One line naming the identity a draft, version or model was made from. */
@Composable
fun IdentityLinkText(link: IdentityLink?, items: List<LibraryCharacter>) {
    if (link == null) return
    val owner = items.firstOrNull { it.id == link.characterId }
    Text(stringResource(R.string.identity_link, owner?.name ?: "—", link.revision, link.approvedVersion), color = Muted, style = MaterialTheme.typography.labelSmall)
    lineageWarning(link, owner)?.let { Text("⚠ " + it, color = GoldLight, style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("stale_lineage")) }
}

/** Why [link] no longer describes the current identity, or null when it does. */
@Composable
fun lineageWarning(link: IdentityLink, owner: LibraryCharacter?): String? {
    val ident = owner?.identity ?: return stringResource(R.string.lineage_identity_gone)
    if (!ident.locked) return stringResource(R.string.lineage_unlocked)
    val cur = ident.current
    if (cur.approvedVersion != link.approvedVersion) return stringResource(R.string.lineage_version_changed, cur.approvedVersion)
    if (cur.revision != link.revision) return stringResource(R.string.lineage_revised, cur.revision)
    return null
}

/** True when something of [c] was made from an older state of its identity. */
fun hasStaleLineage(c: LibraryCharacter, items: List<LibraryCharacter>): Boolean {
    val links = listOfNotNull(c.model?.identity, c.approved?.identity, c.rig?.identity)
    return links.any { l -> val o = items.firstOrNull { it.id == l.characterId }?.identity; o == null || !o.locked || o.current.revision != l.revision }
}

/**
 * Identity review before approval: the draft beside the locked identity, every checklist point to confirm, and how
 * the exact palette matches the draft (CIEDE2000). Approve is enabled only when every point is confirmed.
 */
@Composable
fun IdentityReviewDialog(data: DraftReviewData, draftFile: java.io.File, onDismiss: () -> Unit, onApprove: (IdentityReview) -> Unit) {
    var checked by remember(data) { mutableStateOf(data.revision.checklist.associateWith { false }) }
    val all = checked.values.all { it }
    AlertDialog(onDismissRequest = onDismiss, containerColor = Charcoal, titleContentColor = Ivory, textContentColor = Ivory,
        title = { Text(stringResource(R.string.review_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("identity_review"), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.review_explain, data.identityOwner.name, data.revision.approvedVersion, data.revision.revision), color = Muted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        FileImage(data.identityImages.firstOrNull(), 120.dp, stringResource(R.string.review_identity)); Text(stringResource(R.string.review_identity), style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        FileImage(draftFile, 120.dp, stringResource(R.string.review_draft)); Text(stringResource(R.string.review_draft), style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                }
                if (data.revision.checklist.isNotEmpty()) {
                    Text(stringResource(R.string.identity_checklist), style = MaterialTheme.typography.titleSmall)
                    data.revision.checklist.forEachIndexed { i, item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked[item] == true, { on -> checked = checked + (item to on) }, Modifier.testTag("review_check_$i"), colors = CheckboxDefaults.colors(checkedColor = Gold))
                            Text(item, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (data.palette.isNotEmpty()) {
                    Text(stringResource(R.string.identity_palette), style = MaterialTheme.typography.titleSmall)
                    data.palette.forEach { m ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            Box(Modifier.size(18.dp).background(Color(m.argb), RoundedCornerShape(4.dp)).border(1.dp, Outline, RoundedCornerShape(4.dp)))
                            val verdict = stringResource(when (m.verdict) { PaletteVerdict.EXACT -> R.string.palette_exact; PaletteVerdict.CLOSE -> R.string.palette_close; PaletteVerdict.MISSING -> R.string.palette_missing })
                            Text("${m.name} · $verdict · ΔE %.1f · %.1f %%".format(m.deltaE, m.coveragePercent), style = MaterialTheme.typography.bodySmall,
                                color = if (m.verdict == PaletteVerdict.MISSING) GoldLight else Ivory, modifier = Modifier.testTag("palette_match"))
                        }
                    }
                    Text(stringResource(R.string.palette_explain), color = Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            TextButton({ onApprove(IdentityReview(System.currentTimeMillis(), data.link, data.revision.checklist.map { ChecklistAnswer(it, checked[it] == true) }, data.palette)) },
                enabled = all, modifier = Modifier.testTag("review_approve")) { Text(stringResource(R.string.approve), color = if (all) Gold else Muted) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = Ivory) } })
}

@Composable
private fun FileImage(file: java.io.File?, size: androidx.compose.ui.unit.Dp, label: String) {
    val bmp = rememberFileBitmap(file, 512)
    Checker(Modifier.size(size).clip(RoundedCornerShape(12.dp)).border(1.dp, Outline, RoundedCornerShape(12.dp))) {
        bmp?.let { androidx.compose.foundation.Image(it.asImageBitmap(), label, Modifier.fillMaxSize().padding(4.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit) }
    }
}

/** Locked, lockable (an approved version), following another identity, or able to follow one in the same channel. */
fun identitySectionUseful(c: LibraryCharacter, items: List<LibraryCharacter>): Boolean =
    c.identity != null || c.approved != null || c.identitySource != null ||
        items.any { it.id != c.id && it.lockedVersion != null && it.ownerChannelId == c.ownerChannelId }

private fun parseHex(s: String): Int? = Regex("^#?([0-9a-fA-F]{6})$").find(s.trim())?.groupValues?.get(1)?.toInt(16)?.let { it or (0xFF shl 24) }

/**
 * The character's identity (source of truth): locking an approved version, the exact palette, the visual
 * checklist, close-up references, verification and history. For a character without its own identity, the
 * choice of another character's locked identity to follow (e.g. a 3D character made from the 2D one).
 * Every change here is an explicit action; the confirmations are in the dialogs below.
 */
@Composable
fun IdentitySection(graph: AppGraph, c: LibraryCharacter, items: List<LibraryCharacter>, busy: Boolean, run: (suspend () -> Unit) -> Unit) {
    var confirmLock by remember { mutableStateOf(false) }
    var confirmUnlock by remember { mutableStateOf(false) }
    var check by remember(c.id) { mutableStateOf<IdentityCheck?>(null) }
    val idn = c.identity
    val locked = c.lockedVersion != null

    SectionCard(stringResource(R.string.identity_title), modifier = Modifier.testTag("section_identity")) {
        if (!locked) {
            // Follow another character's identity, or lock this one's approved version.
            val source = c.identitySource?.let { s -> items.firstOrNull { it.id == s } }
            if (source != null) {
                Text(stringResource(R.string.identity_follows, source.name), color = Ok, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("identity_follows"))
                TextButton({ run { graph.characters.setIdentitySource(c.id, null) } }, enabled = !busy) { Text(stringResource(R.string.identity_stop_following), color = Muted) }
            }
            if (c.approved != null) {
                Text(stringResource(R.string.identity_explain_unlocked), color = Muted, style = MaterialTheme.typography.bodyMedium)
                GoldButton(stringResource(R.string.identity_lock_button, c.approved!!.version), Modifier.fillMaxWidth().testTag("lock_identity"), enabled = !busy) { confirmLock = true }
            } else if (source == null) {
                val candidates = items.filter { it.id != c.id && it.lockedVersion != null && it.ownerChannelId == c.ownerChannelId }
                if (candidates.isEmpty()) Text(stringResource(R.string.identity_needs_approved), color = Muted, style = MaterialTheme.typography.bodyMedium)
                else {
                    Text(stringResource(R.string.identity_follow_choose), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    candidates.forEach { o -> QuietButton(o.name, Modifier.fillMaxWidth().testTag("follow_identity"), enabled = !busy) { run { graph.characters.setIdentitySource(c.id, o.id) } } }
                }
            }
        } else {
            val cur = idn!!.current
            Text(stringResource(R.string.identity_locked_status, cur.approvedVersion, cur.revision), color = Ok, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("identity_status"))
            val since = idn.revisions.last { it.change == IdentityChange.LOCKED }.createdAt
            Text(stringResource(R.string.identity_locked_since, formatDate(since), cur.files.size), color = Muted, style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ run { check = graph.characters.verifyIdentity(c.id) } }, enabled = !busy, modifier = Modifier.testTag("verify_identity")) { Text(stringResource(R.string.identity_verify), color = Gold) }
            }
            check?.let { r ->
                Column(Modifier.testTag("identity_verify_result")) {
                    if (r.ok) SuccessText(stringResource(R.string.identity_verify_ok, r.checkedFiles))
                    else { ErrorText(stringResource(R.string.identity_verify_problems, r.problems.size, r.checkedFiles)); r.problems.take(8).forEach { Text(it, color = Danger, style = MaterialTheme.typography.labelSmall) } }
                }
            }

            // Exact palette
            HorizontalDivider(color = Outline)
            Text(stringResource(R.string.identity_palette), style = MaterialTheme.typography.titleMedium)
            if (cur.palette.isEmpty()) Text(stringResource(R.string.identity_palette_empty), color = Muted, style = MaterialTheme.typography.bodyMedium)
            cur.palette.forEachIndexed { i, p ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Box(Modifier.size(28.dp).background(Color(p.argb), RoundedCornerShape(6.dp)).border(1.dp, Outline, RoundedCornerShape(6.dp)))
                    Text(p.name, Modifier.weight(1f))
                    Text(p.hex, color = Muted, style = MaterialTheme.typography.bodyMedium)
                    IconButton({ run { graph.characters.setPalette(c.id, cur.palette.filterIndexed { j, _ -> j != i }) } }, enabled = !busy) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = Danger) }
                }
            }
            var colourName by remember { mutableStateOf("") }
            var colourHex by remember { mutableStateOf("") }
            val parsed = parseHex(colourHex)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(colourName, { colourName = it }, Modifier.weight(1f).testTag("palette_name"), label = { Text(stringResource(R.string.identity_colour_name)) }, singleLine = true)
                OutlinedTextField(colourHex, { colourHex = it }, Modifier.weight(1f).testTag("palette_hex"), label = { Text(stringResource(R.string.identity_colour_hex)) }, singleLine = true,
                    isError = colourHex.isNotBlank() && parsed == null)
            }
            if (colourHex.isNotBlank() && parsed == null) Text(stringResource(R.string.identity_invalid_hex), color = Danger, style = MaterialTheme.typography.bodyMedium)
            QuietButton(stringResource(R.string.identity_add_colour), Modifier.fillMaxWidth().testTag("palette_add"), enabled = !busy && parsed != null && colourName.isNotBlank()) {
                val add = PaletteColor(colourName.trim(), parsed!!)
                run { graph.characters.setPalette(c.id, cur.palette + add); colourName = ""; colourHex = "" }
            }

            // Visual identity checklist
            HorizontalDivider(color = Outline)
            Text(stringResource(R.string.identity_checklist), style = MaterialTheme.typography.titleMedium)
            if (cur.checklist.isEmpty()) Text(stringResource(R.string.identity_checklist_empty), color = Muted, style = MaterialTheme.typography.bodyMedium)
            cur.checklist.forEachIndexed { i, item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("• $item", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    IconButton({ run { graph.characters.setChecklist(c.id, cur.checklist.filterIndexed { j, _ -> j != i }) } }, enabled = !busy) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = Danger) }
                }
            }
            var item by remember { mutableStateOf("") }
            OutlinedTextField(item, { item = it }, Modifier.fillMaxWidth().testTag("checklist_item"), label = { Text(stringResource(R.string.identity_checklist_item)) })
            QuietButton(stringResource(R.string.identity_add_item), Modifier.fillMaxWidth().testTag("checklist_add"), enabled = !busy && item.isNotBlank()) {
                val add = item.trim(); run { graph.characters.setChecklist(c.id, cur.checklist + add); item = "" }
            }

            // Close-up references (mask, ornaments, palette card), stored byte for byte
            HorizontalDivider(color = Outline)
            Text(stringResource(R.string.identity_closeups), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.identity_closeups_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
            val shown = cur.files.filter { it.role != IdentityFileRole.ORIGINAL_REFERENCE }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                shown.forEach { f ->
                    val label = if (f.role == IdentityFileRole.CLOSE_UP) f.label else stringResource(R.string.version_n, cur.approvedVersion)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) { CharImage(graph, c, f.file, 88.dp, label); Text(label, color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                }
            }
            var closeUpLabel by remember { mutableStateOf("") }
            val pickCloseUp = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                val l = closeUpLabel.trim()
                if (uri != null && l.isNotEmpty()) run { graph.characters.addIdentityCloseUp(c.id, uri, l); closeUpLabel = "" }
            }
            OutlinedTextField(closeUpLabel, { closeUpLabel = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.identity_closeup_label)) }, singleLine = true)
            QuietButton(stringResource(R.string.identity_add_closeup), Modifier.fillMaxWidth(), enabled = !busy && closeUpLabel.isNotBlank()) {
                pickCloseUp.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }

            // History (newest first)
            HorizontalDivider(color = Outline)
            Text(stringResource(R.string.identity_history), style = MaterialTheme.typography.titleMedium)
            idn.revisions.reversed().take(12).forEach { r ->
                Text(stringResource(R.string.identity_revision_line, r.revision, identityChangeLabel(r.change), formatDate(r.createdAt), r.approvedVersion), color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton({ confirmUnlock = true }, enabled = !busy) { Text(stringResource(R.string.identity_unlock), color = Danger) }
        }
    }

    if (confirmLock) c.approved?.let { v ->
        ConfirmDialog(stringResource(R.string.identity_lock_q), stringResource(R.string.identity_lock_explain, v.version), stringResource(R.string.identity_lock), destructive = false,
            onDismiss = { confirmLock = false }) { confirmLock = false; run { graph.characters.lockIdentity(c.id) } }
    }
    if (confirmUnlock) ConfirmDialog(stringResource(R.string.identity_unlock_q), stringResource(R.string.identity_unlock_explain), stringResource(R.string.identity_unlock),
        onDismiss = { confirmUnlock = false }) { confirmUnlock = false; run { graph.characters.unlockIdentity(c.id) } }
}
