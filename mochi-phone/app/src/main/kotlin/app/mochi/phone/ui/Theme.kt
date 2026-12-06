package app.mochi.phone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mochi's look (mochi-phone/DESIGN.md): Liquid Glass (2026-12-03; again from 2026-12-06 after the deep-space blue). A soft wallpaper of three glows (orange, violet,
 * pink) under translucent glass panels, ink text, colour-coded tiles that are tinted glass, one orange accent for
 * work in progress and the Talk button. Follows the phone's light/dark setting; "Less glass" (Settings) makes the
 * panels solid and calms the wallpaper. Four text sizes, two weights, an 8 dp grid.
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
    /** Solid panel colour for "Less glass". */
    val solid: Color,
    /** The wallpaper's three glows. */
    val glow1: Color, val glow2: Color, val glow3: Color,
    /** Work in progress (orange), a thing waiting for December (gold), done (green), stuck (red): each also has its
     *  own shape on screen, so colour is never the only signal. */
    val live: Color, val needs: Color, val ok: Color, val stuck: Color,
    val dark: Boolean,
)

val LightColors = MochiColors(
    bg = Color(0xFFF4EEF8), ink = Color(0xFF1E1226), muted = Color(0xFF5E5069), line = Color(0x331E1226),
    field = Color(0xB3FFFFFF), card = Color(0x99FFFFFF),
    amberBg = Color(0x38FF8A3D), amberInk = Color(0xFF8A3B00),
    blueBg = Color(0x2E3E8EDB), blueInk = Color(0xFF1F4F7E),
    greenBg = Color(0x3047C98A), greenInk = Color(0xFF1B6B43),
    violetBg = Color(0x2E8B5CFF), violetInk = Color(0xFF553BB5),
    coral = Color(0xFFE0541A), danger = Color(0xFFB3402B),
    userBubble = Color(0xFF1E1226), onUserBubble = Color(0xFFFFFFFF),
    codeBg = Color(0x14000000), solid = Color(0xFFFFFFFF),
    glow1 = Color(0x59FF8A3D), glow2 = Color(0x4D8B5CFF), glow3 = Color(0x38FF4F8B),
    live = Color(0xFFE0541A), needs = Color(0xFFB07A00), ok = Color(0xFF1B6B43), stuck = Color(0xFFB3402B),
    dark = false,
)

/** Liquid Glass at night (2026-12-06, back to the canvas "Liquid Glass" look): a deep plum ground with soft orange,
 *  violet and pink glows, white frosted glass, white ink, one orange accent. Work in progress is orange, needs-you
 *  gold, done teal, stuck coral-red. Home keeps its space scene in the same colours. */
val DarkColors = MochiColors(
    bg = Color(0xFF1A0F1F), ink = Color(0xFFFFFFFF), muted = Color(0xBFFFFFFF), line = Color(0x4DFFFFFF),
    field = Color(0x24FFFFFF), card = Color(0x1FFFFFFF),
    amberBg = Color(0x38FF8A3D), amberInk = Color(0xFFFFD9BD),
    blueBg = Color(0x338B5CFF), blueInk = Color(0xFFD9CCFF),
    greenBg = Color(0x387FE3D9), greenInk = Color(0xFFB8F2EC),
    violetBg = Color(0x388B5CFF), violetInk = Color(0xFFD9CCFF),
    coral = Color(0xFFFF8A3D), danger = Color(0xFFFFB4A8),
    userBubble = Color(0x40FF8A3D), onUserBubble = Color(0xFFFFFFFF),
    codeBg = Color(0x40000000), solid = Color(0xFF2A1A30),
    glow1 = Color(0xCCFF8A3D), glow2 = Color(0xCC8B5CFF), glow3 = Color(0xB3FF4F8B),
    live = Color(0xFFFF8A3D), needs = Color(0xFFFFD166), ok = Color(0xFF7FE3D9), stuck = Color(0xFFFF8F8F),
    dark = true,
)

/** The accent fill (the Talk button, a filled pill's alternative): orange into pink. */
val AccentBrush = androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFFFF9A52), Color(0xFFFF5E7E)))

/** Hang up: the canvas's red, filled, with a white icon. */
val EndRed = Color(0xFFE5484D)

/** Ink on a white filled button (the canvas's #2A1420). */
val OnWhite = Color(0xFF2A1420)

/** Inter, as on the canvas: one variable file (weights 400-800, Latin, 86 KB); other scripts fall back to the phone's font. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Inter = androidx.compose.ui.text.font.FontFamily(
    listOf(400, 500, 600, 700, 800).map { w ->
        androidx.compose.ui.text.font.Font(app.mochi.phone.R.font.inter, androidx.compose.ui.text.font.FontWeight(w),
            variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w)))
    })

val LocalMochi = staticCompositionLocalOf { DarkColors }

/** The four text sizes (13 / 15 / 17 / 24) in two weights. */
object Type {
    val small = TextStyle(fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp)
    val body = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp)
    val title = TextStyle(fontFamily = Inter, fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val display = TextStyle(fontFamily = Inter, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp)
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
        // the app is always dark now: tell Android, so the status bar's icons and any system dialog are light-on-dark
        runCatching { ctx.getSystemService(android.app.UiModeManager::class.java)?.setApplicationNightMode(android.app.UiModeManager.MODE_NIGHT_YES) }
    }
    // one look everywhere: deep space, whatever the phone's light/dark setting
    val dark = true
    val c = DarkColors
    val scheme = if (dark) {
        darkColorScheme(primary = c.ink, onPrimary = c.bg, background = c.bg, surface = c.bg, onBackground = c.ink,
            onSurface = c.ink, surfaceVariant = c.field, onSurfaceVariant = c.muted, outline = c.line, error = c.danger)
    } else {
        lightColorScheme(primary = c.ink, onPrimary = c.bg, background = c.bg, surface = c.bg, onBackground = c.ink,
            onSurface = c.ink, surfaceVariant = c.field, onSurfaceVariant = c.muted, outline = c.line, error = c.danger)
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalMochi provides c) {
        // every Text without its own style gets Inter too
        val base = androidx.compose.material3.Typography()
        val typo = androidx.compose.material3.Typography(
            displayLarge = base.displayLarge.copy(fontFamily = Inter), displayMedium = base.displayMedium.copy(fontFamily = Inter),
            displaySmall = base.displaySmall.copy(fontFamily = Inter), headlineLarge = base.headlineLarge.copy(fontFamily = Inter),
            headlineMedium = base.headlineMedium.copy(fontFamily = Inter), headlineSmall = base.headlineSmall.copy(fontFamily = Inter),
            titleLarge = base.titleLarge.copy(fontFamily = Inter), titleMedium = base.titleMedium.copy(fontFamily = Inter),
            titleSmall = base.titleSmall.copy(fontFamily = Inter), bodyLarge = base.bodyLarge.copy(fontFamily = Inter),
            bodyMedium = base.bodyMedium.copy(fontFamily = Inter), bodySmall = base.bodySmall.copy(fontFamily = Inter),
            labelLarge = base.labelLarge.copy(fontFamily = Inter), labelMedium = base.labelMedium.copy(fontFamily = Inter),
            labelSmall = base.labelSmall.copy(fontFamily = Inter))
        MaterialTheme(colorScheme = scheme, typography = typo, content = content)
    }
}
