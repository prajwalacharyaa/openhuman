package app.mochi.phone.ui

import androidx.compose.animation.core.animateFloat
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The look's one setting: "Less glass" (Settings > Display). Panels turn solid and the wallpaper's glows calm down:
 * easier to read in sunlight, lighter on an old phone. Kept on the phone.
 */
object Look {
    var less by mutableStateOf(false)
        private set

    fun load(c: Context) {
        less = c.getSharedPreferences("mochi", Context.MODE_PRIVATE).getBoolean("less_glass", false)
    }

    fun setLess(c: Context, on: Boolean) {
        less = on
        c.getSharedPreferences("mochi", Context.MODE_PRIVATE).edit().putBoolean("less_glass", on).apply()
    }
}

/**
 * The ground of a screen: the theme's ground colour with three soft glows (orange, violet, pink). The glows are
 * smooth gradients, so panels over them look frosted without any live blur (which costs battery on every scroll).
 */
fun Modifier.wallpaper(c: MochiColors): Modifier = this.background(c.bg).drawBehind {
    val k = if (Look.less) 0.4f else 1f
    val w = size.width
    val h = size.height
    fun glow(color: Color, cx: Float, cy: Float, r: Float) {
        drawRect(Brush.radialGradient(listOf(color.copy(alpha = color.alpha * k), Color.Transparent),
            center = Offset(cx, cy), radius = r))
    }
    glow(c.glow1, w * 0.95f, h * 0.10f, w * 1.0f)
    glow(c.glow2, w * 0.05f, h * 0.55f, w * 0.9f)
    glow(c.glow3, w * 0.70f, h * 1.0f, w * 1.0f)
    // a few still stars: the same sky as Home, without the cost of moving it
    for (s in WALL_STARS) drawCircle(Color.White.copy(alpha = s[3]), s[2] * density, Offset(s[0] * w, s[1] * h))
}

private val WALL_STARS: List<FloatArray> by lazy {
    val r = java.util.Random(19)
    List(46) { floatArrayOf(r.nextFloat(), r.nextFloat(), 0.4f + r.nextFloat() * 0.8f, 0.10f + r.nextFloat() * 0.35f) }
}

/**
 * A glass panel: a translucent fill that is lighter at the top, a thin bright edge, and the content padded inside.
 * [tint] lays a colour over it (a card that needs December, one that is stuck). With "Less glass" it is solid.
 */
@Composable
fun Glass(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color = Color.Transparent,
    padding: Dp = Space.l,
    spacing: Dp = Space.s,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalMochi.current
    val top = if (c.dark) Color(0x2EFFFFFF) else Color(0xC7FFFFFF)
    val bottom = if (c.dark) Color(0x17FFFFFF) else Color(0x8CFFFFFF)
    val edge = if (c.dark) listOf(Color(0x73FFFFFF), Color(0x1FFFFFFF)) else listOf(Color(0xE6FFFFFF), Color(0x261E1226))
    val fill = if (Look.less) Modifier.background(c.solid, shape) else Modifier.background(Brush.verticalGradient(listOf(top, bottom)), shape)
    Column(
        modifier.clip(shape).then(fill).background(tint, shape).border(1.dp, Brush.verticalGradient(edge), shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) { content() }
}

/**
 * A node on a page's timeline: a thin glowing rail down the left with this card's dot on it, so a page reads as one
 * connected flow (what needs you → what is running → what happened). [last] ends the rail at this card.
 */
fun Modifier.rail(color: Color, last: Boolean = false): Modifier = this.padding(start = 26.dp).drawBehind {
    val x = -14.dp.toPx()
    val dotY = 26.dp.toPx()
    val end = if (last) dotY else size.height + 12.dp.toPx()
    drawLine(Brush.verticalGradient(listOf(color.copy(alpha = 0.55f), color.copy(alpha = 0.15f)), 0f, end), Offset(x, 0f), Offset(x, end),
        strokeWidth = 1.5.dp.toPx())
    drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.45f), Color.Transparent), Offset(x, dotY), 12.dp.toPx()), 12.dp.toPx(), Offset(x, dotY))
    drawCircle(color, 4.dp.toPx(), Offset(x, dotY))
    drawCircle(Color.White.copy(alpha = 0.85f), 1.6.dp.toPx(), Offset(x, dotY))
}

/** A small caps section label with an optional action on the right ("See all"). */
@Composable
fun SectionLabel(text: String, action: String? = null, onAction: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val c = LocalMochi.current
    Row(modifier.padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), style = Type.small.copy(fontWeight = Type.strong, letterSpacing = 0.6.sp), color = c.ink,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null && onAction != null) {
            Text(action, style = Type.small.copy(fontWeight = Type.strong), color = c.muted,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onAction)
                    .heightIn(min = 44.dp).padding(horizontal = Space.s).padding(top = 12.dp))
        }
    }
}

/** What a thing is doing, always as a shape AND a colour AND words: done ✓, live ●, waiting ◌, needs you ?, stuck !. */
enum class Phase(val mark: String, val word: String) {
    Done("✓", "done"), Live("●", "working"), Wait("◌", "waiting"), Needs("?", "needs you"), Stuck("!", "stuck"), Off("–", "off")
}

fun Phase.color(c: MochiColors): Color = when (this) {
    Phase.Done -> c.ok
    Phase.Live -> c.live
    Phase.Wait, Phase.Off -> c.muted
    Phase.Needs -> c.needs
    Phase.Stuck -> c.stuck
}

/** A round mark for a [Phase]: its shape inside, its colour around. */
@Composable
fun StateDot(state: Phase, size: Dp = 20.dp) {
    val c = LocalMochi.current
    val col = state.color(c)
    Box(Modifier.size(size).clip(CircleShape).background(col.copy(alpha = 0.22f))
        .border(1.5.dp, col, CircleShape).semantics { contentDescription = state.word }, contentAlignment = Alignment.Center) {
        Text(state.mark, style = Type.small.copy(fontSize = (size.value * 0.55f).sp, lineHeight = (size.value * 0.6f).sp,
            fontWeight = FontWeight.Bold), color = col)
    }
}

/** A small pill of text on a tinted ground (a count, a state word, a model name). */
@Composable
fun Chip(text: String, bg: Color, ink: Color, modifier: Modifier = Modifier) {
    Text(text, style = Type.small.copy(fontWeight = Type.strong), color = ink, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = Space.m, vertical = 3.dp))
}

/**
 * The bottom bar, one row (2026-12-06: no Maps, and no second row during a call). Off a call: Home · Talk · Chats, the
 * round Talk button in the middle starts a call. On a call: Back to call · Mute/Unmute in the middle · End.
 */
@Composable
fun FloatingNav(selected: String, go: (String) -> Unit, talk: () -> Unit, modifier: Modifier = Modifier,
                onCall: Boolean = false, muted: Boolean = false, mute: () -> Unit = {}, end: () -> Unit = {}) {
    val c = LocalMochi.current
    val shape = RoundedCornerShape(36.dp)
    Glass(modifier, shape = shape, padding = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            if (onCall) NavItem("Back to call", Icons2.Phone, true, Modifier.weight(1f), tint = c.ok) { go("home") }
            else NavItem("Home", Icons2.Home, selected == "today", Modifier.weight(1f)) { go("home") }
            if (!onCall) NavItem("Control", Icons2.Control, selected == "control", Modifier.weight(1f)) { go("control") }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val label = if (!onCall) "Talk to Mochi" else if (muted) "Unmute" else "Mute"
                Box(Modifier.size(58.dp).shadow(14.dp, CircleShape, ambientColor = c.coral, spotColor = c.coral)
                    .clip(CircleShape).then(if (onCall && muted) Modifier.background(Color.White) else Modifier.background(AccentBrush))
                    .clickable(role = Role.Button, onClick = if (onCall) mute else talk)
                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    LineIcon(if (onCall && muted) Icons2.MicOff else Icons2.Mic, if (onCall && muted) OnWhite else Color.White, 26.dp)
                }
            }
            if (onCall) Column(Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(28.dp)).clickable(role = Role.Button, onClick = end)
                .semantics { contentDescription = "End the call" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(EndRed), contentAlignment = Alignment.Center) { LineIcon(Icons2.HangUp, Color.White, 22.dp) }
                Text("End", style = Type.small.copy(fontWeight = Type.strong), color = c.ink)
            }
            else NavItem("Chats", Icons2.Chat, selected == "chats", Modifier.weight(1f)) { go("chats") }
        }
    }
}

@Composable
private fun NavItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, on: Boolean, modifier: Modifier,
                    tint: Color? = null, onClick: () -> Unit) {
    val c = LocalMochi.current
    Column(modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(28.dp))
        .then(if (on && tint == null) Modifier.background(c.field) else Modifier)
        .selectable(selected = on, role = Role.Tab, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        LineIcon(icon, tint ?: if (on) c.ink else c.muted, 22.dp)
        Text(label, style = Type.small.copy(fontWeight = if (on) Type.strong else null), color = tint ?: if (on) c.ink else c.muted, maxLines = 1)
    }
}

/**
 * Mochi as a small glowing orb (the canvas's call orb): a soft orange light with a bright centre.
 * [busy] makes it breathe faster; [speaking] sends rings out. Used where a face used to be (chat header, empty chat).
 */
@Composable
fun Orb(modifier: Modifier, busy: Boolean = false, speaking: Boolean = false, tint: Color = Color(0xFFFF9A52)) {
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "orb")
    val t by tr.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(if (busy || speaking) 1100 else 3200, easing = androidx.compose.animation.core.LinearEasing)), label = "t")
    androidx.compose.foundation.Canvas(modifier) {
        val r = size.minDimension / 2
        val c = center
        val beat = 0.5f + 0.5f * kotlin.math.sin(t * 6.2832f)
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.45f + 0.2f * beat), Color(0xFFFF4F8B).copy(alpha = 0.18f), Color.Transparent), c, r), r, c)
        drawCircle(Brush.radialGradient(listOf(Color.White, tint.copy(alpha = 0.6f), Color.Transparent), c, r * (0.32f + 0.08f * beat)), r * (0.32f + 0.08f * beat), c)
        if (speaking) for (k in 0..1) {
            val f = (t + k * 0.5f) % 1f
            drawCircle(tint.copy(alpha = (1f - f) * 0.5f), r * (0.35f + 0.6f * f), c, style = androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx()))
        }
    }
}

/** A card's glass: a translucent fill lighter at the top and a thin bright edge (the same as [Glass], for cards built
 *  by hand with a clip and padding of their own). Solid with "Less glass". */
fun Modifier.glassCard(c: MochiColors, shape: Shape): Modifier =
    if (Look.less) this.background(c.solid, shape)
    else this.background(Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x17FFFFFF))), shape)
        .border(1.dp, Brush.verticalGradient(listOf(Color(0x73FFFFFF), Color(0x1FFFFFFF))), shape)
