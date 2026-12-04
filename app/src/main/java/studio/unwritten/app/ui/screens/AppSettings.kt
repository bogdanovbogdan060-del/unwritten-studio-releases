package studio.unwritten.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*

/**
 * App settings. The interface language only changes the app's own texts: channel content languages,
 * voices and existing projects are stored separately and never change with it.
 */
@Composable
fun AppSettingsScreen(graph: AppGraph, onLanguageChanged: () -> Unit, replayOnboarding: () -> Unit) {
    val theme by graph.settings.themeMode.collectAsStateWithLifecycle()
    var language by remember { mutableStateOf(graph.settings.appLanguage) }
    var pendingLanguage by remember { mutableStateOf<AppLanguage?>(null) }
    var defaults by remember { mutableStateOf(graph.settings.defaults) }
    var ua by remember { mutableStateOf(graph.settings.secUserAgent) }
    var token by remember { mutableStateOf(graph.settings.courtListenerToken) }
    var saved by remember { mutableStateOf<String?>(null) }
    val savedMsg = stringResource(R.string.saved)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        ScreenTitle(stringResource(R.string.nav_settings))

        SectionCard(stringResource(R.string.appearance)) {
            ThemeMode.entries.forEach { m ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(theme == m, role = Role.RadioButton) { graph.settings.setThemeMode(m) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(theme == m, { graph.settings.setThemeMode(m) }, colors = RadioButtonDefaults.colors(selectedColor = Gold))
                    Text(stringResource(when (m) { ThemeMode.SYSTEM -> R.string.theme_system; ThemeMode.LIGHT -> R.string.theme_light; ThemeMode.DARK -> R.string.theme_dark }))
                }
            }
        }

        SectionCard(stringResource(R.string.app_language)) {
            Text(stringResource(R.string.app_language_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
            AppLanguage.entries.forEach { l ->
                val label = if (l == AppLanguage.SYSTEM) stringResource(R.string.follow_device_language) else l.nativeName
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(language == l, role = Role.RadioButton) { if (l != language) pendingLanguage = l },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(language == l, { if (l != language) pendingLanguage = l }, colors = RadioButtonDefaults.colors(selectedColor = Gold))
                    Text(label, Modifier.weight(1f))
                    // Preview of the language in its own words
                    if (l != AppLanguage.SYSTEM) Text(languageSample(l), color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (language != AppLanguage.SYSTEM) TextButton({ pendingLanguage = AppLanguage.SYSTEM }) { Text(stringResource(R.string.restore_default_language), color = Gold) }
        }

        SectionCard(stringResource(R.string.defaults_new_channels)) {
            Text(stringResource(R.string.defaults_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
            Toggle(stringResource(R.string.burn_subs), defaults.burnInSubtitles) { defaults = defaults.copy(burnInSubtitles = it); graph.settings.defaults = defaults }
            Toggle(stringResource(R.string.music), defaults.musicEnabled) { defaults = defaults.copy(musicEnabled = it); graph.settings.defaults = defaults }
            Toggle(stringResource(R.string.sfx), defaults.sfxEnabled) { defaults = defaults.copy(sfxEnabled = it); graph.settings.defaults = defaults }
        }

        SectionCard(stringResource(R.string.research_sources)) {
            OutlinedTextField(ua, { ua = it.take(120) }, label = { Text(stringResource(R.string.sec_user_agent)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(token, { token = it.take(80) }, label = { Text(stringResource(R.string.courtlistener_token)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            GoldButton(stringResource(R.string.save)) { graph.settings.secUserAgent = ua; graph.settings.courtListenerToken = token; saved = savedMsg }
            SuccessText(saved)
            Text(stringResource(R.string.research_sources_note), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }

        SectionCard(stringResource(R.string.help)) {
            Text(stringResource(R.string.storage_explain), color = Muted, style = MaterialTheme.typography.bodyMedium)
            QuietButton(stringResource(R.string.show_introduction), Modifier.fillMaxWidth(), onClick = replayOnboarding)
        }
        Text(stringResource(R.string.licences), color = Muted, style = MaterialTheme.typography.bodyMedium)
    }

    pendingLanguage?.let { l ->
        ConfirmDialog(stringResource(R.string.change_language_q), stringResource(R.string.change_language_explain), stringResource(R.string.apply), destructive = false,
            onDismiss = { pendingLanguage = null }) {
            graph.settings.appLanguage = l; language = l; pendingLanguage = null
            onLanguageChanged()
        }
    }
}

/** A short greeting in each language, written in that language (shown next to the choice). */
private fun languageSample(l: AppLanguage) = when (l) {
    AppLanguage.BG -> "Здравейте"; AppLanguage.EN -> "Hello"; AppLanguage.ES -> "Hola"; AppLanguage.DE -> "Hallo"; AppLanguage.SYSTEM -> ""
}
