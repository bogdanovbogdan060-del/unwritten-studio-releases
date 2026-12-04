package studio.unwritten.app.ui.screens

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.tts.KokoroInstall
import studio.unwritten.app.tts.KokoroProblem
import studio.unwritten.app.tts.SystemLanguageStatus
import studio.unwritten.app.tts.TtsSlot
import studio.unwritten.app.tts.VoiceCatalog
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.model.Language
import studio.unwritten.core.narration.*
import java.io.File
import kotlin.math.roundToInt

/** Localised explanation of why a voice cannot be used, or null if it can. */
@Composable
fun voiceProblemText(voiceId: String, language: Language, speed: Double, snapshot: VoiceCatalog.Snapshot?): String? {
    if (snapshot == null) return null
    val engine = TtsEngineKind.of(voiceId)
    if (engine == TtsEngineKind.KOKORO && !snapshot.kokoro.usable) return kokoroProblemText(snapshot.kokoro)
    val name = engine?.let { voiceId.removePrefix(it.prefix) } ?: voiceId
    return when (VoiceValidator.problem(voiceId, language, speed, snapshot.usable)) {
        null -> null
        VoiceProblem.SPEED_OUT_OF_RANGE -> stringResource(R.string.err_speed)
        VoiceProblem.UNKNOWN_ENGINE -> stringResource(R.string.err_unknown_engine)
        VoiceProblem.VOICE_NOT_INSTALLED -> stringResource(R.string.err_voice_missing, name)
        VoiceProblem.LANGUAGE_NOT_SUPPORTED -> if (engine == TtsEngineKind.KOKORO) stringResource(R.string.err_language, name, language.nativeName)
            else stringResource(R.string.err_language_system, name, language.nativeName)
    }
}

@Composable
fun kokoroProblemText(k: KokoroInstall): String? = when (k.problem) {
    null -> null
    KokoroProblem.RUNTIME_NOT_IN_BUILD -> stringResource(R.string.kokoro_runtime_missing)
    KokoroProblem.MODEL_NOT_INSTALLED -> stringResource(R.string.kokoro_not_installed)
    KokoroProblem.FILES_MISSING -> stringResource(R.string.kokoro_files_missing, k.missingFiles.joinToString())
    KokoroProblem.SPEAKER_TABLE_MISMATCH -> stringResource(R.string.kokoro_speaker_mismatch, k.speakerCount?.toString() ?: "?")
    KokoroProblem.NO_ENGLISH_LEXICON -> stringResource(R.string.kokoro_no_lexicon)
}

/** Synthesises the preview sentence with exactly this voice and speed and plays it; returns the clip length. */
suspend fun previewVoice(ctx: android.content.Context, graph: AppGraph, voiceId: String, speed: Double, lang: Language): Double {
    val slot = TtsSlot(ctx, { voiceId }, graph.models.dir, File(ctx.cacheDir, "tts"))
    try {
        val clip = withContext(Dispatchers.Default) {
            val tts = slot.acquire()
            tts.check(voiceId, lang, speed)?.let { error(it) }
            tts.synthesize(VoiceCatalog.previewSentence(lang), voiceId, speed, lang)
        }
        play(clip)
        return clip.durationSec
    } finally { slot.release() }
}

/** Plain voice name: "Michael" for Kokoro, "Device default voice" or the voice code for Android voices. */
@Composable
fun friendlyVoiceName(voiceId: String): String {
    val n = voiceId.substringAfter(':')
    return when {
        voiceId.startsWith(TtsEngineKind.KOKORO.prefix) -> KokoroV1Voices.displayName(n)
        n == VoiceSettings.SYSTEM_DEFAULT -> stringResource(R.string.voice_device_default)
        else -> systemVoiceCode(n)?.let { stringResource(R.string.voice_code_n, it) } ?: n
    }
}

/** Android voice names look like "en-us-x-iom-local": the short code ("IOM") is what tells voices apart. */
private fun systemVoiceCode(name: String) = Regex("-x-([a-z0-9]+)").find(name)?.groupValues?.get(1)?.uppercase()

/** Short, non-technical description: "Male · American English" or "Offline · Español (España)". */
@Composable
fun voiceDescription(v: VoiceOption): String = if (v.engine == TtsEngineKind.KOKORO) {
    val gender = when (KokoroV1Voices.gender(v.name)) { "male" -> stringResource(R.string.gender_male); "female" -> stringResource(R.string.gender_female); else -> "" }
    val accent = stringResource(when (v.name.firstOrNull()) {
        'a' -> R.string.accent_us; 'b' -> R.string.accent_gb; 'e' -> R.string.accent_es; 'f' -> R.string.accent_fr; 'h' -> R.string.accent_hi
        'i' -> R.string.accent_it; 'j' -> R.string.accent_ja; 'p' -> R.string.accent_pt; 'z' -> R.string.accent_zh; else -> R.string.accent_other })
    listOf(gender, accent).filter { it.isNotBlank() }.joinToString(" · ")
} else {
    val loc = runCatching { java.util.Locale.forLanguageTag(v.voiceLanguage) }.getOrNull()
    val ui = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    listOfNotNull(stringResource(R.string.voice_offline), loc?.takeIf { v.voiceLanguage != "device" }?.getDisplayName(ui)).joinToString(" · ")
}

/**
 * The selected voice, shown clearly; tapping opens a scrollable sheet with every compatible voice
 * (name, short description, selection mark). The list scrolls on any screen size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerField(options: List<VoiceOption>, selectedId: String?, loading: Boolean, onSelect: (VoiceOption) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val sel = options.firstOrNull { it.id == selectedId }
    Surface(color = Graphite, shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.clickable(enabled = options.isNotEmpty(), role = Role.Button) { open = true }.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(sel?.let { friendlyVoiceName(it.id) } ?: stringResource(R.string.choose_voice), style = MaterialTheme.typography.titleMedium, color = if (sel != null) Ivory else GoldLight)
                Text(sel?.let { voiceDescription(it) } ?: stringResource(R.string.voices_available_n, options.size), color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), color = Gold, strokeWidth = 2.dp)
            else Icon(androidx.compose.material.icons.Icons.Filled.UnfoldMore, stringResource(R.string.choose_voice), tint = Gold)
        }
    }
    if (open) ModalBottomSheet(onDismissRequest = { open = false }, containerColor = Charcoal) {
        Text(stringResource(R.string.voices_available_n, options.size), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        // The sheet is its own window: expose its test tag for accessibility-based UI tests here as well.
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }.testTag("voice_list"), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(options.size, key = { options[it].id }) { i ->
                val v = options[i]
                val isSel = v.id == selectedId
                Row(Modifier.fillMaxWidth().selectable(isSel, role = Role.RadioButton) { onSelect(v); open = false }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(friendlyVoiceName(v.id), style = MaterialTheme.typography.bodyLarge, color = if (isSel) Gold else Ivory)
                        Text(voiceDescription(v), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (isSel) Icon(androidx.compose.material.icons.Icons.Filled.Check, stringResource(R.string.selected), tint = Gold)
                }
            }
        }
    }
}

/** Compact voice setup for one language (wizard): engine, voice, speed and preview, without saving. */
@Composable
fun VoiceQuickSetup(graph: AppGraph, voice: ChannelVoice, lang: Language, onChange: (ChannelVoice) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<VoiceCatalog.Snapshot?>(null) }
    LaunchedEffect(Unit) { snapshot = withContext(Dispatchers.IO) { VoiceCatalog.load(ctx, graph.models.dir) } }
    val current = voice.forLanguage(lang)
    val engines = ChannelVoice.enginesFor(lang)
    var engine by remember(lang) { mutableStateOf(current.engine ?: engines.first()) }
    val compatible = snapshot?.compatible(engine, lang) ?: emptyList()
    val chosen = TtsEngineKind.of(current.voiceId) == engine
    var status by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }
    val problem = if (!chosen) stringResource(R.string.choose_voice_first) else voiceProblemText(current.voiceId, lang, current.speed, snapshot)
    Text(stringResource(R.string.narration_language_is, lang.nativeName), color = Muted)
    ChoiceChips(engines, engine, { stringResource(if (it == TtsEngineKind.KOKORO) R.string.engine_kokoro else R.string.engine_system) }) { engine = it }
    VoicePickerField(compatible, if (chosen) current.voiceId else null, snapshot == null) { onChange(voice.with(lang, current.copy(voiceId = it.id))); status = null }
    if (snapshot != null && compatible.isEmpty()) Text(stringResource(if (engine == TtsEngineKind.KOKORO) R.string.kokoro_unavailable_here else R.string.system_voices_none), color = Danger)
    Text("${stringResource(R.string.speech_speed)}: %.2f×".format(current.speed))
    Slider(current.speed.toFloat(), { onChange(voice.with(lang, current.copy(speed = (it * 20).roundToInt() / 20.0))) },
        valueRange = VoiceSettings.MIN_SPEED.toFloat()..VoiceSettings.MAX_SPEED.toFloat(), steps = 19, colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
    ErrorText(problem ?: err); SuccessText(status)
    QuietButton(stringResource(if (previewing) R.string.previewing else R.string.preview_voice), Modifier.fillMaxWidth(), enabled = problem == null && !previewing) {
        previewing = true; err = null
        scope.launchUi {
            try { val sec = previewVoice(ctx, graph, current.voiceId, current.speed, lang); status = "▶ %.1f s".format(sec) }
            catch (e: Exception) { err = e.message ?: e.toString() } finally { previewing = false }
        }
    }
    Text(stringResource(R.string.voice_more_languages_later), color = Muted, style = MaterialTheme.typography.bodyMedium)
}

/**
 * Narration setup of one channel. Each production language (tab) has its own engine, voice and speed.
 * Only voices that can narrate the selected language are listed; nothing is ever switched automatically.
 * Preview synthesises with exactly the shown engine, voice and speed; Save stores them on the channel,
 * and New Video uses the saved values.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSettingsScreen(graph: AppGraph, channelId: String? = null, openModels: () -> Unit = {}, openChannels: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val channels by graph.channels.channels.collectAsStateWithLifecycle()
    val active by graph.channels.active.collectAsStateWithLifecycle()
    var selectedChannelId by remember { mutableStateOf(channelId) }
    val channel = channels.firstOrNull { it.id == (selectedChannelId ?: active?.id) }
    if (channel == null) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenTitle(stringResource(R.string.voice_settings))
            Text(stringResource(R.string.no_channels), color = GoldLight)
            GoldButton(stringResource(R.string.create_channel), Modifier.fillMaxWidth(), onClick = openChannels)
        }
        return
    }
    var lang by remember(channel.id) { mutableStateOf(channel.language) }
    var draft by remember(channel.id, channel.voice) { mutableStateOf(channel.voice) }
    var snapshot by remember { mutableStateOf<VoiceCatalog.Snapshot?>(null) }
    var refreshTick by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }
    var dict by remember(lang) { mutableStateOf(graph.settings.pronunciationText(lang)) }
    LaunchedEffect(refreshTick) { snapshot = null; snapshot = withContext(Dispatchers.IO) { VoiceCatalog.load(ctx, graph.models.dir) } }

    val current = draft.forLanguage(lang)
    val engines = ChannelVoice.enginesFor(lang)
    // The engine follows the selected voice; choosing another engine is an explicit action that clears the voice until one is picked.
    var engine by remember(channel.id, lang) { mutableStateOf(current.engine ?: engines.first()) }
    val voiceChosen = TtsEngineKind.of(current.voiceId) == engine
    val compatible = snapshot?.compatible(engine, lang) ?: emptyList()
    val problem = if (!voiceChosen) stringResource(R.string.choose_voice_first) else voiceProblemText(current.voiceId, lang, current.speed, snapshot)
    val savedVoice = channel.voice.forLanguage(lang)
    val unsaved = draft != channel.voice
    val savedMsg = stringResource(R.string.voice_saved_channel, channel.name)

    fun setVoice(v: LanguageVoice) { draft = draft.with(lang, v); status = null; previewError = null }

    fun save() = scope.launchUi { graph.channels.update(channel.id) { it.copy(voice = draft) }; status = savedMsg }
    val canSave = unsaved && problem == null && snapshot != null
    Column(Modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScreenTitle(stringResource(R.string.voice_settings), stringResource(R.string.voice_settings_sub))

        // Channel whose voices are edited
        SectionCard(stringResource(R.string.channel)) {
            // Unsaved edits are never dropped silently: switching channel requires saving or discarding first.
            ChannelChooser(graph, channel.id) { if (!unsaved) { selectedChannelId = it.id; status = null; previewError = null } }
            if (unsaved) Text(stringResource(R.string.save_or_discard_first), color = GoldLight, style = MaterialTheme.typography.bodyMedium)
        }

        // Language tabs
        TabRow(selectedTabIndex = Language.entries.indexOf(lang), containerColor = Charcoal, contentColor = Gold) {
            Language.entries.forEach { l ->
                Tab(lang == l, { lang = l; status = null; previewError = null }, text = { Text(l.nativeName) })
            }
        }

        // Engine selector: only engines that can narrate this language
        SectionCard(stringResource(R.string.tts_engine)) {
            engines.forEach { k ->
                val choose = {
                    if (engine != k) { engine = k; status = null; previewError = null }
                }
                Row(Modifier.fillMaxWidth().selectable(engine == k, role = Role.RadioButton) { choose() }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(engine == k, { choose() }, colors = RadioButtonDefaults.colors(selectedColor = Gold))
                    Text(stringResource(if (k == TtsEngineKind.KOKORO) R.string.engine_kokoro else R.string.engine_system))
                }
            }
            if (lang != Language.EN) Text(stringResource(R.string.kokoro_english_only), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }

        // Voice list (compatible voices only), in a scrollable sheet
        SectionCard(stringResource(R.string.voice)) {
            VoicePickerField(compatible, if (voiceChosen) current.voiceId else null, loading = snapshot == null) { setVoice(current.copy(voiceId = it.id)) }
            if (snapshot != null && compatible.isEmpty()) Text(stringResource(if (engine == TtsEngineKind.KOKORO) R.string.kokoro_unavailable_here else R.string.system_voices_none), color = Danger)
            if (savedVoice.voiceId != current.voiceId) Text(stringResource(R.string.saved_voice_was, friendlyVoiceName(savedVoice.voiceId)), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }

        // Speed
        SectionCard(stringResource(R.string.speech_speed)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("%.2f×".format(current.speed), style = MaterialTheme.typography.headlineSmall, color = Gold, modifier = Modifier.weight(1f))
                val def = ChannelVoice.defaults().getValue(lang).speed
                TextButton({ setVoice(current.copy(speed = def)) }, enabled = current.speed != def) { Text(stringResource(R.string.reset_speed) + " (%.2f)".format(def), color = Gold) }
            }
            Slider(current.speed.toFloat(), { setVoice(current.copy(speed = (it * 20).roundToInt() / 20.0)) },
                valueRange = VoiceSettings.MIN_SPEED.toFloat()..VoiceSettings.MAX_SPEED.toFloat(), steps = 19,
                colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("0.50×", color = Muted); Text("1.00×", color = Muted); Text("1.50×", color = Muted) }
        }

        // Preview + save
        SectionCard {
            problem?.let { Text(it, color = Danger) }
            previewError?.let { Text(it, color = Danger) }
            status?.let { Text(it, color = Ok) }
            if (unsaved) Text(stringResource(R.string.unsaved_changes), color = GoldLight)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val previewName = friendlyVoiceName(current.voiceId)
                OutlinedButton({
                    val v = current
                    previewing = true; previewError = null; status = null
                    scope.launchUi {
                        try {
                            val sec = previewVoice(ctx, graph, v.voiceId, v.speed, lang)
                            status = "▶ %s · %.2f× · %.1f s".format(previewName, v.speed, sec)
                        } catch (e: Exception) {
                            previewError = e.message ?: e.toString()
                        } finally { previewing = false }
                    }
                }, Modifier.weight(1f).heightIn(min = 52.dp), enabled = problem == null && snapshot != null && !previewing) {
                    Text(stringResource(if (previewing) R.string.previewing else R.string.preview_voice))
                }
                GoldButton(stringResource(R.string.save_settings), Modifier.weight(1f), enabled = canSave) { save() }
            }
            if (unsaved) TextButton({ draft = channel.voice; engine = channel.voice.forLanguage(lang).engine ?: engines.first(); status = null; previewError = null }) {
                Text(stringResource(R.string.discard_changes), color = Muted)
            }
        }

        // What is installed (auto-detected) + how to fix
        SectionCard(stringResource(R.string.detected_engines)) {
            val s = snapshot
            if (s == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
            else {
                Text("Kokoro", style = MaterialTheme.typography.titleMedium)
                KeyValue(stringResource(R.string.kokoro_runtime), stringResource(if (s.kokoro.runtimeIncluded) R.string.yes else R.string.no), if (s.kokoro.runtimeIncluded) Ok else Danger)
                KeyValue(stringResource(R.string.kokoro_model_files), stringResource(when {
                    !s.kokoro.dir.isDirectory -> R.string.not_installed
                    s.kokoro.missingFiles.isNotEmpty() -> R.string.incomplete
                    else -> R.string.installed
                }), if (s.kokoro.dir.isDirectory && s.kokoro.missingFiles.isEmpty()) Ok else Danger)
                KeyValue(stringResource(R.string.kokoro_speakers), s.kokoro.speakerCount?.toString() ?: "—", if (s.kokoro.speakerCount == KokoroV1Voices.SPEAKERS.size) Ok else Muted)
                KeyValue(stringResource(R.string.kokoro_languages), if (s.kokoro.usable) Language.EN.nativeName else "—")
                kokoroProblemText(s.kokoro)?.let { Text(it, color = Danger) }
                if (!s.kokoro.usable && s.kokoro.runtimeIncluded) TextButton(openModels) { Text(stringResource(R.string.kokoro_install_howto), color = Gold) }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Android TTS", style = MaterialTheme.typography.titleMedium)
                s.systemError?.let { Text(it, color = Danger) }
                s.systemStatus?.let { st ->
                    KeyValue(stringResource(R.string.tts_engines_installed), st.engines.joinToString().ifBlank { "—" })
                    KeyValue(stringResource(R.string.tts_default_engine), st.defaultEngine ?: "—")
                    Language.entries.forEach { l ->
                        val ls = st.languages[l]
                        val n = s.system.count { l in it.narrationLanguages }
                        KeyValue(l.nativeName, when (ls) {
                            SystemLanguageStatus.AVAILABLE -> stringResource(R.string.tts_lang_ok, n)
                            SystemLanguageStatus.MISSING_DATA -> stringResource(R.string.tts_lang_missing)
                            else -> stringResource(R.string.tts_lang_unsupported)
                        }, if (ls == SystemLanguageStatus.AVAILABLE && n > 0) Ok else Danger)
                        st.unavailableVoices[l]?.takeIf { it > 0 }?.let { Text(stringResource(R.string.tts_voices_need_download, it, l.nativeName), color = Muted, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
                Text(stringResource(R.string.tts_install_howto), color = Muted, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ openIntent(ctx, android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }) { Text(stringResource(R.string.install_voice_data)) }
                    OutlinedButton({ openIntent(ctx, android.content.Intent("com.android.settings.TTS_SETTINGS")) }) { Text(stringResource(R.string.tts_settings)) }
                }
            }
            OutlinedButton({ refreshTick++ }, Modifier.fillMaxWidth(), enabled = snapshot != null) { Text(stringResource(R.string.refresh)) }
        }

        SectionCard(stringResource(R.string.pronunciation)) {
            Text(stringResource(R.string.pronunciation_hint, lang.nativeName), color = Muted, style = MaterialTheme.typography.bodyMedium)
            var dictSaved by remember(lang) { mutableStateOf(false) }
            OutlinedTextField(dict, { dict = it; dictSaved = false }, Modifier.fillMaxWidth().heightIn(min = 120.dp), placeholder = { Text("Skilling=Skilling\nLJM=L J M") })
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton({ graph.settings.setPronunciation(lang, dict); dictSaved = true }) { Text(stringResource(R.string.save), color = Gold) }
                if (dictSaved) SuccessText(stringResource(R.string.saved))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    // Unsaved voice changes: always reachable at the bottom, whatever the screen size.
    if (unsaved) Surface(color = Charcoal) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.unsaved_changes), color = GoldLight, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton({ draft = channel.voice; engine = channel.voice.forLanguage(lang).engine ?: engines.first(); status = null; previewError = null }) { Text(stringResource(R.string.discard_changes), color = Muted) }
            GoldButton(stringResource(R.string.save_settings), enabled = canSave) { save() }
        }
    }
    }
}

private fun openIntent(ctx: android.content.Context, intent: android.content.Intent) {
    runCatching { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Plays a synthesized clip once and releases the audio track afterwards. */
private suspend fun play(clip: studio.unwritten.core.audio.PcmClip) {
    val pcm = ShortArray(clip.samples.size) { (clip.samples[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() }
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(clip.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
    try {
        track.write(pcm, 0, pcm.size); track.play()
        delay((clip.durationSec * 1000).toLong() + 300)
    } finally { runCatching { track.stop() }; track.release() }
}
