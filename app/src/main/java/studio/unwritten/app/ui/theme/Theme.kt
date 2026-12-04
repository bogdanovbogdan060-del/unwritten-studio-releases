package studio.unwritten.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unwritten.app.R

/** Theme choice stored in Settings. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Design tokens. Two intentionally designed palettes share one identity (ink, ivory, gold):
 * dark is a deep cinema black with warm gold; light is warm paper with a deeper, higher-contrast gold.
 */
@Immutable
data class Palette(
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val outline: Color,
    val accent: Color,
    val accentStrong: Color,
    val onAccent: Color,
    val text: Color,
    val textMuted: Color,
    val danger: Color,
    val ok: Color,
    val isDark: Boolean,
)

val DarkPalette = Palette(
    background = Color(0xFF0A0A0C), surface = Color(0xFF16161A), surfaceHigh = Color(0xFF26262C), outline = Color(0xFF2E2A20),
    accent = Color(0xFFD4AF37), accentStrong = Color(0xFFF1D27A), onAccent = Color(0xFF0A0A0C),
    text = Color(0xFFEDE6D6), textMuted = Color(0xFF9A9486), danger = Color(0xFFE5534B), ok = Color(0xFF6FBF73), isDark = true,
)

val LightPalette = Palette(
    background = Color(0xFFF6F3EC), surface = Color(0xFFFFFFFF), surfaceHigh = Color(0xFFEEE8DC), outline = Color(0xFFDCD3C1),
    accent = Color(0xFF8C6D12), accentStrong = Color(0xFF6E540B), onAccent = Color(0xFFFFFFFF),
    text = Color(0xFF1C1A16), textMuted = Color(0xFF5F594D), danger = Color(0xFFB3261E), ok = Color(0xFF2E7D32), isDark = false,
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

// Token accessors. Names are kept from the original dark-only theme so every screen follows the active palette.
val Ink: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.background
val Charcoal: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.surface
val Graphite: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.surfaceHigh
val Outline: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.outline
val Gold: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accent
val GoldLight: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accentStrong
val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onAccent
val Ivory: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.text
val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.textMuted
val Danger: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.danger
val Ok: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ok

val Serif = FontFamily(Font(R.font.caladea_regular), Font(R.font.caladea_bold, FontWeight.Bold))
val Sans = FontFamily(Font(R.font.inter_regular), Font(R.font.inter_bold, FontWeight.Bold))

/** Spacing scale (dp) used by all screens. */
object Space { val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 24.dp }

private val type = Typography(
    displaySmall = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 14.sp, letterSpacing = 0.5.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontSize = 11.sp, letterSpacing = 1.0.sp),
)

private val shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp))

@Composable
fun UnwrittenTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    val p = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent, secondary = p.accentStrong, onSecondary = p.onAccent, background = p.background, onBackground = p.text,
        surface = p.surface, onSurface = p.text, surfaceVariant = p.surfaceHigh, onSurfaceVariant = p.textMuted, error = p.danger, outline = p.outline,
        surfaceContainer = p.surface, surfaceContainerHigh = p.surfaceHigh, surfaceContainerHighest = p.surfaceHigh, secondaryContainer = p.surfaceHigh,
    ) else lightColorScheme(
        primary = p.accent, onPrimary = p.onAccent, secondary = p.accentStrong, onSecondary = p.onAccent, background = p.background, onBackground = p.text,
        surface = p.surface, onSurface = p.text, surfaceVariant = p.surfaceHigh, onSurfaceVariant = p.textMuted, error = p.danger, outline = p.outline,
        surfaceContainer = p.surface, surfaceContainerHigh = p.surfaceHigh, surfaceContainerHighest = p.surfaceHigh, secondaryContainer = p.surfaceHigh,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes, content = content)
    }
}
