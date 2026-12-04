package studio.unwritten.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import studio.unwritten.core.character.CharacterSpec
import studio.unwritten.core.model.Language
import studio.unwritten.core.model.ProductionSettings
import studio.unwritten.core.model.Resolution
import studio.unwritten.core.narration.VoiceSettings
import studio.unwritten.core.util.StudioJson
import kotlinx.serialization.builtins.ListSerializer

/**
 * App settings. Credentials (CourtListener token) are kept in EncryptedSharedPreferences backed by the
 * Android Keystore; everything else in normal private preferences.
 */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = runCatching {
        EncryptedSharedPreferences.create(context, "secure", MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }.getOrElse { context.getSharedPreferences("secure_fallback", Context.MODE_PRIVATE) }

    private val _activeUser = MutableStateFlow(prefs.getString("active_user", null))
    val activeUser: StateFlow<String?> = _activeUser
    fun setActiveUser(id: String?) { prefs.edit().putString("active_user", id).apply(); _activeUser.value = id }

    /** Light / dark / follow system (stored by name). */
    private val _theme = MutableStateFlow(runCatching { studio.unwritten.app.ui.theme.ThemeMode.valueOf(prefs.getString("theme_mode", "SYSTEM")!!) }.getOrDefault(studio.unwritten.app.ui.theme.ThemeMode.SYSTEM))
    val themeMode: StateFlow<studio.unwritten.app.ui.theme.ThemeMode> = _theme
    fun setThemeMode(m: studio.unwritten.app.ui.theme.ThemeMode) { prefs.edit().putString("theme_mode", m.name).apply(); _theme.value = m }

    /** Interface language (independent of every channel's video language). Read before the UI starts, see AppLocale. */
    var appLanguage: studio.unwritten.app.ui.AppLanguage
        get() = studio.unwritten.app.ui.AppLocale.stored(prefs)
        set(v) { prefs.edit().putString(studio.unwritten.app.ui.AppLocale.KEY, v.tag).commit() }

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(v) { prefs.edit().putBoolean("onboarding_done", v).apply() }

    var activeModelId: String?
        get() = prefs.getString("active_model", null)
        set(v) { prefs.edit().putString("active_model", v).apply() }

    var secUserAgent: String
        get() = prefs.getString("sec_ua", "") ?: ""
        set(v) { prefs.edit().putString("sec_ua", v.trim()).apply() }

    var courtListenerToken: String
        get() = secure.getString("cl_token", "") ?: ""
        set(v) { secure.edit().putString("cl_token", v.trim()).apply() }

    /** Default production settings; the documented preference is Kokoro am_michael at speed 0.95. */
    var defaults: ProductionSettings
        get() = prefs.getString("defaults", null)?.let { runCatching { StudioJson.decodeFromString(ProductionSettings.serializer(), it) }.getOrNull() } ?: ProductionSettings()
        set(v) { prefs.edit().putString("defaults", StudioJson.encodeToString(ProductionSettings.serializer(), v)).apply() }

    /** Version 0.1 global narration preferences; migrated into the first channel and then only read for that. */
    fun legacyVoiceSettings(): VoiceSettings? = prefs.getString("voice_settings", null)
        ?.let { runCatching { StudioJson.decodeFromString(VoiceSettings.serializer(), it) }.getOrNull() }

    var channelsMigrated: Boolean
        get() = prefs.getBoolean("channels_migrated", false)
        set(v) { prefs.edit().putBoolean("channels_migrated", v).apply() }

    fun pronunciation(lang: Language): Map<String, String> = (prefs.getString("pron_${lang.code}", "") ?: "").lines()
        .mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 && it[0].isNotBlank() }?.let { it[0].trim() to it[1].trim() } }.toMap()
    fun pronunciationText(lang: Language) = prefs.getString("pron_${lang.code}", "") ?: ""
    fun setPronunciation(lang: Language, text: String) = prefs.edit().putString("pron_${lang.code}", text).apply()

    /** Character versions: never silently replaced; the approved version is used for production. */
    var characterVersions: List<CharacterSpec>
        get() = prefs.getString("character_versions", null)?.let { runCatching { StudioJson.decodeFromString(ListSerializer(CharacterSpec.serializer()), it) }.getOrNull() } ?: listOf(CharacterSpec(version = 1, approved = true))
        set(v) { prefs.edit().putString("character_versions", StudioJson.encodeToString(ListSerializer(CharacterSpec.serializer()), v)).apply() }
    fun approvedCharacter(): CharacterSpec = characterVersions.lastOrNull { it.approved } ?: CharacterSpec()

    fun fallbackResolution(r: Resolution) = when (r) { Resolution.FHD -> Resolution.HD; Resolution.HD -> Resolution.SD; else -> r }
}
