package app.mochi.phone

import androidx.compose.animation.core.animateFloat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.Glass
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Phase
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.StateDot
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.color
import kotlin.math.roundToInt

/** An action on the panel under a map: what a tapped node lets December do (never more than two). */
internal class GAct(val label: String, val primary: Boolean = false, val run: () -> Unit)

/** One thing on a map. [x], [y] are its centre in dp on the map's own sheet; [w] the widest it may be. */
internal class GNode(
    val id: String, val label: String, val sub: String = "", val x: Float, val y: Float, val phase: Phase,
    val big: Boolean = false, val w: Float = 220f, val detail: String = "", val actions: List<GAct> = emptyList(),
)

internal class GEdge(val from: String, val to: String, val live: Boolean = false, val dashed: Boolean = false)

/**
 * A map December can pan (drag), zoom (pinch or the + / − buttons) and tap. Nodes are glass pills with their state as a
 * shape, a colour and words; links are curves, glowing orange while that part is working. The sheet is [contentW] ×
 * [contentH] dp; it opens fitted to the width. Every map has a list twin ([GraphList]) for screen readers and for
 * anyone who finds a map harder than a list.
 */
@Composable
internal fun GraphCanvas(nodes: List<GNode>, edges: List<GEdge>, selected: String?, onPick: (String) -> Unit,
                         contentW: Float, contentH: Float, modifier: Modifier = Modifier) {
    val c = LocalMochi.current
    val d = LocalDensity.current.density
    // light that runs along the links of things that are working
    val flowT = androidx.compose.animation.core.rememberInfiniteTransition(label = "flow")
    val flow by flowT.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1600, easing = androidx.compose.animation.core.LinearEasing)), label = "f")
    BoxWithConstraints(modifier.clipToBounds()) {
        val viewW = constraints.maxWidth.toFloat()
        val fit = minOf(1f, viewW / (contentW * d))
        var scale by remember(contentW, contentH, viewW) { mutableFloatStateOf(fit) }
        var off by remember(contentW, contentH, viewW) { mutableStateOf(Offset((viewW - contentW * d * fit) / 2f, 0f)) }
        Box(Modifier.fillMaxSize().pointerInput(contentW, contentH, viewW) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(fit * 0.6f, fit * 3f)
                off += pan
            }
        }) {
            // the sheet, drawn at its own size and then scaled and moved: taps follow the same transform
            Box(Modifier.layout { m, _ ->
                val p = m.measure(Constraints.fixed((contentW * d).roundToInt(), (contentH * d).roundToInt()))
                layout(p.width, p.height) { p.place(0, 0) }
            }.graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = off.x; translationY = off.y
                transformOrigin = TransformOrigin(0f, 0f)
            }) {
                Canvas(Modifier.matchParentSize()) {
                    val byId = nodes.associateBy { it.id }
                    for (e in edges) {
                        val a = byId[e.from] ?: continue
                        val b = byId[e.to] ?: continue
                        val ax = a.x * d
                        val ay = a.y * d
                        val bx = b.x * d
                        val bottom = b.y * d
                        val mid = (ay + bottom) / 2f
                        val path = Path().apply { moveTo(ax, ay); cubicTo(ax, mid, bx, mid, bx, bottom) }
                        val col = when { e.live -> c.live; e.dashed -> c.muted.copy(alpha = 0.45f); else -> c.ok.copy(alpha = 0.55f) }
                        if (e.live) drawPath(path, c.live.copy(alpha = 0.18f), style = Stroke(width = 9f * d, cap = StrokeCap.Round))
                        drawPath(path, col, style = Stroke(width = (if (e.live) 2.4f else 1.4f) * d, cap = StrokeCap.Round,
                            pathEffect = if (e.dashed) PathEffect.dashPathEffect(floatArrayOf(8f * d, 8f * d)) else null))
                        if (e.live) for (k in 0 until 3) {
                            val f = (flow + k / 3f) % 1f
                            val g = 1 - f
                            val px = g * g * g * ax + 3 * g * g * f * ax + 3 * g * f * f * bx + f * f * f * bx
                            val py = g * g * g * ay + 3 * g * g * f * mid + 3 * g * f * f * mid + f * f * f * bottom
                            drawCircle(c.live.copy(alpha = 0.35f), 6f * d, Offset(px, py))
                            drawCircle(Color.White, 2.2f * d, Offset(px, py))
                        }
                    }
                }
                Layout(content = { nodes.forEach { n -> GraphNodeView(n, n.id == selected) { onPick(n.id) } } },
                    modifier = Modifier.matchParentSize()) { ms, cs ->
                    val ps = ms.mapIndexed { i, m -> m.measure(Constraints(maxWidth = (nodes[i].w * d).roundToInt())) }
                    layout(cs.maxWidth, cs.maxHeight) {
                        ps.forEachIndexed { i, p ->
                            p.place((nodes[i].x * d - p.width / 2f).roundToInt(), (nodes[i].y * d - p.height / 2f).roundToInt())
                        }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.TopEnd).padding(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            ZoomButton("+", "Zoom in") { scale = (scale * 1.3f).coerceAtMost(fit * 3f) }
            ZoomButton("−", "Zoom out") { scale = (scale / 1.3f).coerceAtLeast(fit * 0.6f) }
        }
    }
}

@Composable
private fun ZoomButton(text: String, label: String, onClick: () -> Unit) {
    val c = LocalMochi.current
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(c.solid.copy(alpha = 0.85f))
        .border(1.dp, c.line, RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(text, style = Type.title, color = c.ink)
    }
}

@Composable
private fun GraphNodeView(n: GNode, selected: Boolean, onClick: () -> Unit) {
    val c = LocalMochi.current
    val shape = RoundedCornerShape(if (n.big) 28.dp else 22.dp)
    val tone = n.phase.color(c)
    val live = n.phase == Phase.Live
    val waiting = n.phase == Phase.Wait || n.phase == Phase.Off
    Row(
        Modifier.then(if (live) Modifier.shadow(16.dp, shape, ambientColor = c.live, spotColor = c.live) else Modifier)
            .clip(shape).background(Color(0xE60B0E22), shape).background(tone.copy(alpha = if (waiting) 0.05f else 0.16f), shape)
            .border(if (selected) 2.dp else 1.dp, if (selected) c.ink else tone.copy(alpha = if (waiting) 0.45f else 0.85f), shape)
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = if (n.big) 52.dp else 44.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StateDot(n.phase, 18.dp)
        Column {
            Text(n.label, style = Type.small.copy(fontWeight = Type.strong), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (n.sub.isNotBlank()) Text(n.sub, style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The glass panel under a map: the tapped node in words, with its actions. */
@Composable
internal fun NodePanel(n: GNode?, hint: String, modifier: Modifier = Modifier) {
    val c = LocalMochi.current
    Glass(modifier.fillMaxWidth(), padding = Space.m) {
        if (n == null) {
            Text(hint, style = Type.small, color = c.muted)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                StateDot(n.phase)
                Text(n.label, style = Type.title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(n.phase.word, style = Type.small.copy(fontWeight = Type.strong), color = n.phase.color(c))
            }
            if (n.sub.isNotBlank()) Text(n.sub, style = Type.body, color = c.ink, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (n.detail.isNotBlank()) Text(n.detail, style = Type.small, color = c.muted, maxLines = 6, overflow = TextOverflow.Ellipsis)
            if (n.actions.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                n.actions.take(2).forEach { a -> Pill(a.label, a.primary, Modifier.weight(1f)) { a.run() } }
            }
        }
    }
}

/** The list twin of a map: the same nodes, one row each (also what a screen reader walks through). */
@Composable
internal fun GraphList(nodes: List<GNode>, selected: String?, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalMochi.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        nodes.forEach { n ->
            Glass(Modifier.fillMaxWidth(), padding = Space.m, onClick = { onPick(n.id) },
                tint = if (n.id == selected) c.field else Color.Transparent) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    StateDot(n.phase)
                    Column(Modifier.weight(1f)) {
                        Text(n.label, style = Type.body.copy(fontWeight = Type.strong), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (n.sub.isNotBlank()) Text(n.sub, style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text(n.phase.word, style = Type.small, color = n.phase.color(c))
                }
            }
        }
    }
}

/** Nodes in two columns below a hub at the top: for a fan of memories, services (no overlaps on a phone). */
internal fun fan(count: Int, top: Float = 150f, rowGap: Float = 84f): List<Pair<Float, Float>> =
    (0 until count).map { i -> (if (i % 2 == 0) 100f else 260f) to (top + (i / 2) * rowGap + (if (i % 2 == 0) 0f else 20f)) }

internal fun fanHeight(count: Int, top: Float = 150f, rowGap: Float = 84f) = top + ((count + 1) / 2) * rowGap + 50f

/** Nodes in two rings round a hub in the middle (a small galaxy): the first five close in, the rest further out. */
internal fun orbit(count: Int, cx: Float = 200f, cy: Float = 230f): List<Pair<Float, Float>> =
    (0 until count).map { i ->
        val outer = i >= 5
        val k = if (outer) i - 5 else i
        val n = if (outer) maxOf(1, count - 5) else minOf(5, count)
        val a = 2 * Math.PI * k / n - Math.PI / 2 + (if (outer) Math.PI / n else 0.0)
        val r = if (outer) 190f else 118f
        (cx + r * kotlin.math.cos(a).toFloat()) to (cy + r * 0.92f * kotlin.math.sin(a).toFloat())
    }
