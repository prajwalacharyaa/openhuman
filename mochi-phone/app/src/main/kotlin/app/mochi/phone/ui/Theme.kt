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
 * Mochi's look (mochi-phone/DESIGN.md): Liquid Glass (2026-12-03). A soft wallpaper of three glows (orange, violet,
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

/** Deep space (2026-12-03): navy-black ground, violet and blue nebula glows, cool ink, a violet accent; every page
 *  matches Home's galaxy. Work in progress is cyan, needs-you gold, done teal, stuck coral-red. */
val DarkColors = MochiColors(
    bg = Color(0xFF060816), ink = Color(0xFFEEF1FF), muted = Color(0xFFA6ADCF), line = Color(0x2EB9C3FF),
    field = Color(0x1FB9C3FF), card = Color(0x17B9C3FF),
    amberBg = Color(0x33FFC266), amberInk = Color(0xFFFFD58A),
    blueBg = Color(0x334C7DFF), blueInk = Color(0xFFA9C4FF),
    greenBg = Color(0x3047C9B0), greenInk = Color(0xFF8FE8D6),
    violetBg = Color(0x388B5CFF), violetInk = Color(0xFFCDBBFF),
    coral = Color(0xFF7B61FF), danger = Color(0xFFFF8F8F),
    userBubble = Color(0xFF2A2F6B), onUserBubble = Color(0xFFEEF1FF),
    codeBg = Color(0x40000000), solid = Color(0xFF111633),
    glow1 = Color(0x4D5B3CC4), glow2 = Color(0x40204C9E), glow3 = Color(0x2E7A3CC4),
    live = Color(0xFF5FD4FF), needs = Color(0xFFFFD166), ok = Color(0xFF7FE3D9), stuck = Color(0xFFFF8F8F),
    dark = true,
)

val LocalMochi = staticCompositionLocalOf { LightColors }

/** The four text sizes (13 / 15 / 17 / 24) in two weights. */
object Type {
    val small = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    val title = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val display = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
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
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
