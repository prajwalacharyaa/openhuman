package app.mochi.phone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mochi's look (mochi-phone/DESIGN.md, 2026-12-24): the colours and the font of Mochi's web page, sent by the page
 * itself ([Look]), so a theme chosen there is worn here too. Flat paper, thin lines, 4 dp corners, one red.
 */
@Immutable
data class MochiColors(
    val bg: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val field: Color,
    val card: Color,
    val amberBg: Color, val amberInk: Color,
    val blueBg: Color, val blueInk: Color,
    val greenBg: Color, val greenInk: Color,
    val violetBg: Color, val violetInk: Color,
    val coral: Color,
    val danger: Color,
    val userBubble: Color, val onUserBubble: Color,
    val codeBg: Color,
    /** A sheet of paper on the ground. */
    val solid: Color,
    /** Words on the red ([coral]). */
    val onCoral: Color,
    /** Work in progress, a thing waiting for December, done, stuck: each also has its own shape on screen, so colour
     *  is never the only signal. */
    val live: Color, val needs: Color, val ok: Color, val stuck: Color,
    val dark: Boolean,
)

/** All of a screen's colours from the few the page sends. */
fun colorsOf(ground: Color, sheet: Color, ink: Color, muted: Color, line: Color, mine: Color, onMine: Color, fail: Color, lively: Color): MochiColors {
    val dark = ground.luminance() < 0.3f
    val good = if (dark) Color(0xFF8FCBA9) else Color(0xFF22633F)
    val violet = if (dark) Color(0xFFBFB0E6) else Color(0xFF5B4A87)
    return MochiColors(bg = ground, ink = ink, muted = muted, line = line, field = sheet, card = sheet,
        amberBg = mine.copy(alpha = 0.12f), amberInk = mine, blueBg = lively.copy(alpha = 0.55f), blueInk = if (dark) ink else violet,
        greenBg = good.copy(alpha = 0.14f), greenInk = good, violetBg = lively.copy(alpha = 0.55f), violetInk = if (dark) ink else violet,
        coral = mine, danger = fail, userBubble = lively, onUserBubble = ink, codeBg = ink.copy(alpha = 0.07f), solid = sheet, onCoral = onMine,
        live = violet, needs = mine, ok = good, stuck = fail, dark = dark)
}

val LightColors = colorsOf(Color(0xFFE9EAEC), Color(0xFFF8F8F7), Color(0xFF19171C), Color(0xFF5B5862), Color(0xFFCBCBD0), Color(0xFFAD1450), Color.White, Color(0xFFA3260F), Color(0xFFCFC8DE))
val DarkColors = colorsOf(Color(0xFF141216), Color(0xFF1E1B21), Color(0xFFEFEDF1), Color(0xFFA8A3AE), Color(0xFF37333C), Color(0xFFFF86AE), Color(0xFF141216), Color(0xFFFF9C84), Color(0xFF4A4159))

/** The red as a fill that white icons read on, in every look. */
val AccentBrush = androidx.compose.ui.graphics.SolidColor(Color(0xFFAD1450))

/** Hang up. */
val EndRed = Color(0xFFC22A30)

/** Instrument Sans, the page's font: one variable file (weight 400-700, width 75-100); other scripts fall back to the phone's font. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun sans(width: Float) = androidx.compose.ui.text.font.FontFamily(
    listOf(400, 500, 600, 700).map { w ->
        androidx.compose.ui.text.font.Font(app.mochi.phone.R.font.instrument_sans, FontWeight(w),
            variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w),
                androidx.compose.ui.text.font.FontVariation.width(width)))
    })
val Sans = sans(100f)
val Narrow = sans(75f)

val LocalMochi = staticCompositionLocalOf { LightColors }

/** The text sizes: two for reading, two for headings (narrow, like the page), one for a screen's first line. */
object Type {
    val small = TextStyle(fontFamily = Sans, fontSize = 14.sp, lineHeight = 20.sp)
    val body = TextStyle(fontFamily = Sans, fontSize = 16.sp, lineHeight = 24.sp)
    val title = TextStyle(fontFamily = Narrow, fontSize = 23.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
    val display = TextStyle(fontFamily = Narrow, fontSize = 34.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
    val huge = TextStyle(fontFamily = Narrow, fontSize = 56.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp)
    val strong = FontWeight.SemiBold
}

/** Spacing on the 8 dp grid. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

@Composable
fun MochiTheme(content: @Composable () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.remember {
        Look.load(ctx)
        // until December 24 the app was always dark; from now on it follows the phone, and the page's own choice
        runCatching { ctx.getSystemService(android.app.UiModeManager::class.java)?.setApplicationNightMode(android.app.UiModeManager.MODE_NIGHT_AUTO) }
    }
    val night = isSystemInDarkTheme()
    val page = Look.page
    val c = androidx.compose.runtime.remember(page, night) {
        val plain = if (night) DarkColors else LightColors
        // the page follows the phone's light and dark: its colours from the other half of the day don't count
        if (page == null || (page.optBoolean("auto") && page.optBoolean("night") != night)) plain else {
            fun of(k: String, or: Color) = runCatching { Color(android.graphics.Color.parseColor(page.getString(k))) }.getOrDefault(or)
            colorsOf(of("ground", plain.bg), of("sheet", plain.solid), of("ink", plain.ink), of("muted", plain.muted), of("line", plain.line),
                of("mine", plain.coral), of("onMine", plain.onCoral), of("fail", plain.danger), of("live", plain.userBubble))
        }
    }
    val dark = c.dark
    (ctx as? android.app.Activity)?.window?.let { w ->
        androidx.compose.runtime.SideEffect {
            androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    val scheme = if (dark) {
        darkColorScheme(primary = c.ink, onPrimary = c.bg, background = c.bg, surface = c.bg, onBackground = c.ink,
            onSurface = c.ink, surfaceVariant = c.field, onSurfaceVariant = c.muted, outline = c.line, error = c.danger)
    } else {
        lightColorScheme(primary = c.ink, onPrimary = c.bg, background = c.bg, surface = c.bg, onBackground = c.ink,
            onSurface = c.ink, surfaceVariant = c.field, onSurfaceVariant = c.muted, outline = c.line, error = c.danger)
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalMochi provides c) {
        // every Text without its own style gets the page's font too
        val base = androidx.compose.material3.Typography()
        val typo = androidx.compose.material3.Typography(
            displayLarge = base.displayLarge.copy(fontFamily = Sans), displayMedium = base.displayMedium.copy(fontFamily = Sans),
            displaySmall = base.displaySmall.copy(fontFamily = Sans), headlineLarge = base.headlineLarge.copy(fontFamily = Sans),
            headlineMedium = base.headlineMedium.copy(fontFamily = Sans), headlineSmall = base.headlineSmall.copy(fontFamily = Sans),
            titleLarge = base.titleLarge.copy(fontFamily = Sans), titleMedium = base.titleMedium.copy(fontFamily = Sans),
            titleSmall = base.titleSmall.copy(fontFamily = Sans), bodyLarge = base.bodyLarge.copy(fontFamily = Sans),
            bodyMedium = base.bodyMedium.copy(fontFamily = Sans), bodySmall = base.bodySmall.copy(fontFamily = Sans),
            labelLarge = base.labelLarge.copy(fontFamily = Sans), labelMedium = base.labelMedium.copy(fontFamily = Sans),
            labelSmall = base.labelSmall.copy(fontFamily = Sans))
        MaterialTheme(colorScheme = scheme, typography = typo, content = content)
    }
}
