package studio.unwritten.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.character.*

private fun rigRes(r: RigKind) = when (r) {
    RigKind.NONE -> R.string.rig_none; RigKind.VRM_HUMANOID -> R.string.rig_vrm; RigKind.MIXAMO_HUMANOID -> R.string.rig_mixamo
    RigKind.HUMANOID_BY_NAMES -> R.string.rig_humanoid_names; RigKind.GENERIC -> R.string.rig_generic
}

private fun warningRes(w: ModelWarning) = when (w) {
    ModelWarning.NOT_RIGGED -> R.string.mw_not_rigged; ModelWarning.NOT_HUMANOID -> R.string.mw_not_humanoid
    ModelWarning.NO_ANIMATIONS -> R.string.mw_no_animations; ModelWarning.MISSING_NORMALS -> R.string.mw_missing_normals
    ModelWarning.NO_MATERIALS -> R.string.mw_no_materials; ModelWarning.VERY_HIGH_POLY -> R.string.mw_high_poly
    ModelWarning.LARGE_TEXTURE -> R.string.mw_large_texture; ModelWarning.MANY_MATERIALS -> R.string.mw_many_materials
    ModelWarning.SCALE_TINY -> R.string.mw_scale_tiny; ModelWarning.SCALE_HUGE -> R.string.mw_scale_huge
    ModelWarning.UNSUPPORTED_EXTENSION -> R.string.mw_unsupported_ext; ModelWarning.TEXTURE_UNREADABLE -> R.string.mw_texture_unreadable
}

/** Production review of a 3D model: geometry, PBR materials, textures, rig, blend shapes, animations, size, warnings. */
@Composable
fun ModelReportCard(a: ModelAnalysis, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Column(modifier.testTag("model_report"), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(stringResource(R.string.model_report), style = MaterialTheme.typography.titleMedium)
        KeyValue(stringResource(R.string.mr_geometry), stringResource(R.string.mr_geometry_value, a.triangles, a.vertices))
        KeyValue(stringResource(R.string.mr_size), "%.2f × %.2f × %.2f m".format(a.height, a.width, a.depth))
        KeyValue(stringResource(R.string.mr_rig), stringResource(rigRes(a.rig)) + if (a.joints > 0) " · " + stringResource(R.string.mr_joints, a.joints) else "")
        if (a.rig != RigKind.NONE) KeyValue(stringResource(R.string.mr_humanoid), "${a.humanoidBones.size} / ${ModelAnalyzer.HUMANOID_CORE.size}")
        KeyValue(stringResource(R.string.mr_blend_shapes), if (a.morphTargets == 0) "0" else "${a.morphTargets}" + a.morphTargetNames.takeIf { it.isNotEmpty() }?.let { " · " + it.take(8).joinToString(", ") }.orEmpty())
        KeyValue(stringResource(R.string.animations), if (a.animations.isEmpty()) "0" else a.animations.joinToString(", ") { "${it.name} (%.1f s)".format(it.durationSeconds) })
        a.warnings.forEach { w -> Text("⚠ " + stringResource(warningRes(w)) + if (w == ModelWarning.UNSUPPORTED_EXTENSION) " (${a.unsupportedRequired.joinToString()})" else "",
            color = GoldLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("model_warning")) }
        TextButton({ open = !open }) { Text(stringResource(if (open) R.string.mr_hide_materials else R.string.mr_show_materials, a.materials.size, a.textures.size), color = Gold) }
        if (open) {
            a.materials.forEach { m ->
                val channels = buildList {
                    if (m.unlit) add(stringResource(R.string.mr_unlit))
                    add(stringResource(R.string.mr_base_colour) + if (m.baseColorTexture) " (" + stringResource(R.string.mr_texture) + ")" else " #%02X%02X%02X".format(
                        (lin2srgb(m.baseColorFactor.getOrElse(0) { 1f })), (lin2srgb(m.baseColorFactor.getOrElse(1) { 1f })), (lin2srgb(m.baseColorFactor.getOrElse(2) { 1f }))))
                    if (!m.unlit) add(stringResource(R.string.mr_metal_rough, m.metallicFactor, m.roughnessFactor) + if (m.metallicRoughnessTexture) " (" + stringResource(R.string.mr_texture) + ")" else "")
                    if (m.normalTexture) add(stringResource(R.string.mr_normal_map))
                    if (m.occlusionTexture) add(stringResource(R.string.mr_occlusion))
                    if (m.emissiveTexture) add(stringResource(R.string.mr_emissive))
                    if (m.alphaMode != "OPAQUE") add(m.alphaMode.lowercase())
                }
                Text("${m.name}: " + channels.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            a.textures.forEach { t ->
                val colour = t.usedAs.any { it == "baseColor" || it == "emissive" }
                Text("${t.width}×${t.height} ${t.mimeType.substringAfter('/')} · " + t.usedAs.joinToString().ifBlank { "—" } + " · " +
                    stringResource(if (colour) R.string.mr_srgb else R.string.mr_linear), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

private fun lin2srgb(v: Float): Int {
    val c = v.coerceIn(0f, 1f).toDouble()
    return ((if (c <= 0.0031308) c * 12.92 else 1.055 * Math.pow(c, 1 / 2.4) - 0.055) * 255 + 0.5).toInt().coerceIn(0, 255)
}

/** Short guide for preparing a character model in Blender so it imports and animates correctly. */
@Composable
fun BlenderGuide() {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.testTag("blender_guide")) {
        TextButton({ open = !open }) { Text(stringResource(R.string.blender_guide_title), color = Gold) }
        if (open) listOf(R.string.blender_1, R.string.blender_2, R.string.blender_3, R.string.blender_4, R.string.blender_5, R.string.blender_6).forEachIndexed { i, r ->
            Text("${i + 1}. " + stringResource(r), style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}
