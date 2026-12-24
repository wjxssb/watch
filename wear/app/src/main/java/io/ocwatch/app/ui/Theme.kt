package io.ocwatch.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

/**
 * Palette. True black background (the watch is OLED and round: the screen edge
 * should disappear into the bezel), one warm accent taken from OpenCode's
 * terminal theme, and the terminal's semantic colors for state.
 */
@Immutable
data class Palette(
    val accent: Color,
    val onAccent: Color,
    val accentDim: Color,
    val bg: Color = Color(0xFF000000),
    val surface: Color = Color(0xFF141417),
    val surfaceHi: Color = Color(0xFF1E1E23),
    val line: Color = Color(0xFF2C2C33),
    val text: Color = Color(0xFFEDEDED),
    val muted: Color = Color(0xFF9A9AA3),
    val faint: Color = Color(0xFF63636C),
    val blue: Color = Color(0xFF5C9CF5),
    val purple: Color = Color(0xFF9D7CD8),
    val green: Color = Color(0xFF7FD88F),
    val red: Color = Color(0xFFE06C75),
    val yellow: Color = Color(0xFFF5A742),
    val cyan: Color = Color(0xFF56B6C2),
    /** Stop where it stands ready the whole time something runs: there at a glance, without shouting over what is read. */
    val stop: Color = Color(0xFF43191E),
    val onStop: Color = Color(0xFFFF9FA6),
    val onRed: Color = Color(0xFF2A0B0E),
) {
    /** Code token colours: the roles of the OpenCode terminal theme in use on this PC (frost, dark). */
    val syntax: SyntaxColors
        get() = SyntaxColors(
            text = text, keyword = Color(0xFF9D7CD8), string = Color(0xFF7FD88F), number = Color(0xFFF5A742), comment = Color(0xFF808080),
            function = Color(0xFF7CC8FF), type = Color(0xFFE5C07B), operator = Color(0xFF56B6C2), variable = Color(0xFFE06C75), punctuation = Color(0xFFCFCFCF),
        )

    // Markdown roles from the same theme: each kind of emphasis has its own colour, so structure reads at a glance.
    val mdHeading: Color get() = Color(0xFF9D7CD8)
    val mdStrong: Color get() = Color(0xFFF5A742)
    val mdEmph: Color get() = Color(0xFFE5C07B)
    val mdCode: Color get() = Color(0xFF7FD88F)
    val mdLink: Color get() = Color(0xFF7CC8FF)
    val mdQuote: Color get() = Color(0xFFE5C07B)
    val mdBullet: Color get() = Color(0xFF7CC8FF)
}

val Accents = listOf(
    "Amber" to Triple(Color(0xFFFAB283), Color(0xFF2A1607), Color(0xFF5A3A22)),
    "Ice" to Triple(Color(0xFF7CC8FF), Color(0xFF06182E), Color(0xFF1E3A5F)),
    "Lilac" to Triple(Color(0xFFB79CF0), Color(0xFF180D33), Color(0xFF3B2C63)),
    "Mint" to Triple(Color(0xFF86E0A0), Color(0xFF062411), Color(0xFF1F4A2C)),
)

fun paletteFor(index: Int): Palette {
    val (a, on, dim) = Accents[index.coerceIn(0, Accents.lastIndex)].second
    return Palette(accent = a, onAccent = on, accentDim = dim)
}

@Immutable
data class Type(
    val scale: Float,
    val title: TextStyle,
    val body: TextStyle,
    val small: TextStyle,
    val tiny: TextStyle,
    val mono: TextStyle,
    val monoSmall: TextStyle,
    val display: TextStyle,
)

/**
 * The watch's own fonts with mathematical symbols behind them. The system fonts on Wear OS carry no maths
 * font, so ∮ ⟨ ⟩ ⇌ ℝ 𝔽 ∇ ⊗ ≅ and friends would show as empty boxes. Two bundled subsets (Noto Sans Math for
 * symbols and maths letters, DejaVu Sans for super/subscript digits and letters) come first in the fallback
 * chain; they hold no Latin, digits or CJK, so ordinary text still comes from the system font.
 */
class TextFonts(val sans: FontFamily, val mono: FontFamily)

fun loadTextFonts(context: android.content.Context): TextFonts = runCatching {
    val res = context.resources
    fun family(id: Int) = android.graphics.fonts.FontFamily.Builder(android.graphics.fonts.Font.Builder(res, id).build()).build()
    fun chain(system: String): FontFamily {
        val tf = android.graphics.Typeface.CustomFallbackBuilder(family(io.ocwatch.app.R.font.math_symbols))
            .addCustomFallback(family(io.ocwatch.app.R.font.math_scripts))
            .setSystemFallback(system)
            .build()
        return FontFamily(androidx.compose.ui.text.font.Typeface(tf))
    }
    TextFonts(chain("sans-serif"), chain("monospace"))
}.getOrElse { TextFonts(FontFamily.Default, FontFamily.Monospace) }

fun typeFor(scale: Float, fonts: TextFonts = TextFonts(FontFamily.Default, FontFamily.Monospace)): Type {
    fun s(v: Float) = (v * scale).sp
    val sans = fonts.sans
    return Type(
        scale = scale,
        title = TextStyle(fontSize = s(15f), lineHeight = s(19f), fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, fontFamily = sans),
        body = TextStyle(fontSize = s(13.5f), lineHeight = s(18.5f), fontWeight = FontWeight.Normal, fontFamily = sans),
        small = TextStyle(fontSize = s(11.5f), lineHeight = s(15f), fontWeight = FontWeight.Normal, fontFamily = sans),
        tiny = TextStyle(fontSize = s(10f), lineHeight = s(13f), fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp, fontFamily = sans),
        mono = TextStyle(fontSize = s(11.5f), lineHeight = s(15.5f), fontFamily = fonts.mono),
        monoSmall = TextStyle(fontSize = s(9.5f), lineHeight = s(12.5f), fontFamily = fonts.mono),
        display = TextStyle(fontSize = s(26f), lineHeight = s(30f), fontWeight = FontWeight.Light, letterSpacing = 1.sp, fontFamily = sans),
    )
}

val LocalPalette = staticCompositionLocalOf { paletteFor(0) }
val LocalType = staticCompositionLocalOf { typeFor(1f) }

object T {
    val c: Palette @Composable get() = LocalPalette.current
    val t: Type @Composable get() = LocalType.current
}

@Composable
fun OcwTheme(accent: Int, textScale: Float, content: @Composable () -> Unit) {
    val p = paletteFor(accent)
    val scheme = ColorScheme(
        primary = p.accent,
        primaryDim = p.accent.copy(alpha = 0.8f),
        primaryContainer = p.accentDim,
        onPrimary = p.onAccent,
        onPrimaryContainer = p.accent,
        secondary = p.blue,
        secondaryDim = p.blue.copy(alpha = 0.8f),
        secondaryContainer = Color(0xFF1E3A5F),
        onSecondary = Color(0xFF06182E),
        onSecondaryContainer = p.blue,
        tertiary = p.purple,
        tertiaryDim = p.purple.copy(alpha = 0.8f),
        tertiaryContainer = Color(0xFF3B2C63),
        onTertiary = Color(0xFF180D33),
        onTertiaryContainer = p.purple,
        surfaceContainerLow = Color(0xFF0E0E11),
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.surfaceHi,
        onSurface = p.text,
        onSurfaceVariant = p.muted,
        outline = p.faint,
        outlineVariant = p.line,
        background = p.bg,
        onBackground = p.text,
        error = p.red,
        errorDim = p.red.copy(alpha = 0.8f),
        errorContainer = Color(0xFF4A1F24),
        onError = Color(0xFF2A0B0E),
        onErrorContainer = p.red,
    )
    // Made here, should the other thread not have begun with them yet.
    val fonts = remember { io.ocwatch.app.App.instance.fonts.also { it.run() }.get() }
    CompositionLocalProvider(LocalPalette provides p, LocalType provides remember(textScale, fonts) { typeFor(textScale, fonts) }) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** The one shape of a card in a conversation, with 11dp to its sides and 14dp marks inside. */
val CardShape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
