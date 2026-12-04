package studio.unwritten.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import studio.unwritten.app.ui.AppLanguage
import studio.unwritten.app.ui.AppLocale

/** Interface language: every string resolves in all four languages and the choice persists. */
@RunWith(AndroidJUnit4::class)
class LocaleDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun withLanguage(l: AppLanguage, block: (Context) -> Unit) {
        val before = prefs.getString(AppLocale.KEY, null)
        try { prefs.edit().putString(AppLocale.KEY, l.tag).commit(); block(AppLocale.wrap(ctx)) }
        finally { prefs.edit().putString(AppLocale.KEY, before ?: AppLanguage.SYSTEM.tag).commit() }
    }

    @Test fun allStringsExistInEveryLanguage() {
        val ids = R.string::class.java.fields.map { it.getInt(null) to it.name }
        val values = AppLanguage.translated.associateWith { l -> var m: Map<String, String> = emptyMap(); withLanguage(l) { c -> m = ids.associate { (id, n) -> n to c.getString(id) } }; m }
        values.forEach { (l, m) -> m.forEach { (k, v) -> assertTrue("$l/$k empty", v.isNotBlank()) } }
        assertEquals("Моите канали", values.getValue(AppLanguage.BG)["my_channels"])
        assertEquals("My channels", values.getValue(AppLanguage.EN)["my_channels"])
        assertEquals("Mis canales", values.getValue(AppLanguage.ES)["my_channels"])
        assertEquals("Meine Kanäle", values.getValue(AppLanguage.DE)["my_channels"])
        val en = values.getValue(AppLanguage.EN)
        listOf(AppLanguage.ES, AppLanguage.DE).forEach { l -> assertTrue("$l mostly translated", values.getValue(l).count { (k, v) -> v != en[k] } > en.size * 0.85) }
    }

    @Test fun choiceIsStoredAndUnsupportedDeviceLanguageFallsBackToEnglish() {
        withLanguage(AppLanguage.DE) { assertEquals("de", AppLocale.effective(ctx).language); assertEquals(AppLanguage.DE, AppLocale.stored(ctx)) }
        withLanguage(AppLanguage.SYSTEM) {
            val device = ctx.resources.configuration.locales[0].language
            val expected = if (AppLanguage.translated.any { it.tag == device }) device else "en"
            assertEquals(expected, AppLocale.effective(ctx).language)
        }
    }
}
