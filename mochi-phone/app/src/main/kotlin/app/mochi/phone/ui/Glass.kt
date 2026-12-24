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
 * The colours of Mochi's page (Settings > Look), kept on the phone so its own screens (calls, books, maps, charts)
 * wear the same ones. The page sends them when it opens and when December changes the look.
 */
object Look {
    var page by mutableStateOf<org.json.JSONObject?>(null)
        private set

    fun load(c: Context) {
        if (page == null) page = runCatching { org.json.JSONObject(c.getSharedPreferences("mochi", Context.MODE_PRIVATE).getString("look", "")!!) }.getOrNull()
    }

    fun fromPage(c: Context, m: org.json.JSONObject) {
        val night = c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        m.put("night", night)
        if (m.toString() == page?.toString()) return
        page = m
        c.getSharedPreferences("mochi", Context.MODE_PRIVATE).edit().putString("look", m.toString()).apply()
    }
}

/** The ground of a screen: the plain colour of the page. */
fun Modifier.wallpaper(c: MochiColors): Modifier = this.background(c.bg)

/** A sheet of paper on the ground: a flat fill and a thin line. [tint] lays a colour over it (needs December, stuck). */
@Composable
fun Glass(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(4.dp),
    tint: Color = Color.Transparent,
    padding: Dp = Space.l,
    spacing: Dp = Space.s,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalMochi.current
    Column(
        modifier.clip(shape).background(c.solid, shape).background(tint, shape).border(1.dp, c.line, shape)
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
        modifier = modifier.clip(RoundedCornerShape(4.dp)).background(bg).padding(horizontal = Space.m, vertical = 3.dp))
}

/** Mochi or an agent as one round light in its colour: it breathes while busy and sends rings out while it speaks. */
@Composable
fun Orb(modifier: Modifier, busy: Boolean = false, speaking: Boolean = false, tint: Color = LocalMochi.current.coral) {
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "orb")
    val t by tr.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(if (busy || speaking) 1100 else 3200, easing = androidx.compose.animation.core.LinearEasing)), label = "t")
    androidx.compose.foundation.Canvas(modifier) {
        val r = size.minDimension / 2
        val beat = if (busy) 0.5f + 0.5f * kotlin.math.sin(t * 6.2832f) else 0.5f
        drawCircle(tint, r * (0.46f + 0.08f * beat), center)
        if (speaking) for (k in 0..1) {
            val f = (t + k * 0.5f) % 1f
            drawCircle(tint.copy(alpha = 1f - f), r * (0.5f + 0.46f * f), center, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        }
    }
}

/** A card on the ground (the same as [Glass], for cards built by hand with a clip and padding of their own). */
fun Modifier.glassCard(c: MochiColors, shape: Shape): Modifier = this.background(c.solid, shape).border(1.dp, c.line, shape)
