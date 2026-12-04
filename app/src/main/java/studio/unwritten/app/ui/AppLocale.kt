package studio.unwritten.app.ui

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import java.util.Locale

/**
 * Interface languages with complete translations. To add one: add values-<tag>/strings.xml with every key
 * (the translation completeness test lists missing ones) and an entry here.
 */
enum class AppLanguage(val tag: String, val nativeName: String) {
    SYSTEM("system", ""),
    BG("bg", "Български"),
    EN("en", "English"),
    ES("es", "Español"),
    DE("de", "Deutsch");

    companion object {
        val translated = entries.filter { it != SYSTEM }
        fun of(tag: String?) = entries.firstOrNull { it.tag == tag } ?: SYSTEM
    }
}

/** Applies the chosen interface language to a context. It never touches any channel's video language. */
object AppLocale {
    const val KEY = "app_language"

    fun stored(prefs: SharedPreferences) = AppLanguage.of(prefs.getString(KEY, AppLanguage.SYSTEM.tag))

    fun stored(context: Context) = stored(context.getSharedPreferences("settings", Context.MODE_PRIVATE))

    /** The locale actually used: the chosen one, or the device language if it is translated, else English. */
    fun effective(context: Context): Locale {
        val chosen = stored(context)
        if (chosen != AppLanguage.SYSTEM) return Locale.forLanguageTag(chosen.tag)
        val device = context.resources.configuration.locales[0]
        return if (AppLanguage.translated.any { it.tag == device.language }) device else Locale.ENGLISH
    }

    fun wrap(base: Context): Context {
        val loc = effective(base)
        if (base.resources.configuration.locales[0] == loc) return base
        Locale.setDefault(loc)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc)
        cfg.setLayoutDirection(loc)
        return base.createConfigurationContext(cfg)
    }
}
