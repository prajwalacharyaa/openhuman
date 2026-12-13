package app.mochi.phone

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.alpha
import app.mochi.phone.ui.glassCard

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.horizontalScroll

import androidx.compose.animation.core.animateFloat

import androidx.compose.foundation.layout.height

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.DisposableEffect
import org.json.JSONObject
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.Chip
import app.mochi.phone.ui.DarkColors
import app.mochi.phone.ui.Glass
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.Look
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Phase
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.StateDot
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.WhileVisible
import app.mochi.phone.ui.io
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Home, redesigned (2026-12-03): a quiet galaxy, Saturn top-left (its rings turn and shine while Tailscale and the
 * server are connected; tap it for the connection, which is only asked for then), Mochi as a glowing figure in the
 * middle with Mochi's agents as small lights around it (light runs along a link while an agent works), and the call
 * right here: the mic starts it, then the bottom buttons are Mute and End. The old Today list is one tap away
 * (the pill at the top right, which also shows what needs December and a new app version).
 */

/** The phone's own Tailscale address (100.64.0.0/10) if the phone is on the tailnet: a local look, no network. */
internal fun tailnetIp(): String? = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { it.inetAddresses.toList() }
        .firstOrNull { a -> a is java.net.Inet4Address && (a.address[0].toInt() and 255) == 100 && (a.address[1].toInt() and 255) in 64..127 }
        ?.hostAddress
}.getOrNull()

// ---------------------------------------------------------------- the sky

private class Star(val x: Float, val y: Float, val r: Float, val a: Float, val ph: Float)

private val stars: List<Star> by lazy {
    val rnd = Random(7)
    List(70) { Star(rnd.nextFloat(), rnd.nextFloat(), 0.5f + rnd.nextFloat() * 1.0f, 0.12f + rnd.nextFloat() * 0.45f, rnd.nextFloat() * 6.28f) }
}

private fun DrawScope.sky(t: Float) {
    drawRect(Brush.verticalGradient(listOf(Color(0xFF0D0710), Color(0xFF170C1B), Color(0xFF110813))))
    val w = size.width
    val h = size.height
    val k = if (Look.less) 0.5f else 1f
    fun neb(c: Color, x: Float, y: Float, r: Float) =
        drawRect(Brush.radialGradient(listOf(c.copy(alpha = c.alpha * k), Color.Transparent), Offset(x, y), r))
    neb(Color(0x408B5CFF), w * 0.85f, h * 0.22f, w * 1.1f)
    neb(Color(0x38FF8A3D), w * 0.10f, h * 0.70f, w * 1.0f)
    neb(Color(0x2EFF4F8B), w * 0.5f, h * 1.0f, w * 1.2f)
    for (s in stars) {
        val tw = if (Look.less) 1f else 0.7f + 0.3f * sin(t * 0.6f + s.ph)
        drawCircle(Color.White.copy(alpha = s.a * tw), s.r * density, Offset(s.x * w, s.y * h))
    }
}

// ---------------------------------------------------------------- Saturn

/**
 * Saturn, drawn in code in the same light as Mochi's figure: a see-through planet (a glowing rim, a turning wireframe
 * and a cloud of points on its surface, nearer points brighter) inside thin rings of light, the back half of each ring
 * fainter behind the planet. [state]: 0 phone off Tailscale (grey, still), 1 on Tailscale but the server isn't
 * answering (amber, slow), 2 connected (blue and violet; the planet turns and lights run round the rings).
 */
@Composable
private fun Saturn(state: Int, time: State<Float>, modifier: Modifier) {
    Canvas(modifier) {
        val t = time.value
        val w = size.width
        val cx = w / 2
        val cy = size.height / 2
        val ctr = Offset(cx, cy)
        val pr = w * 0.24f
        val on = state == 2
        val a = when (state) { 2 -> Color(0xFFFFB27A); 1 -> Color(0xFFE6B877); else -> Color(0xFF7D84A0) }   // main light
        val b = when (state) { 2 -> Color(0xFFB59CFF); 1 -> Color(0xFFB98A5A); else -> Color(0xFF5A6078) }   // second tone
        val k = when (state) { 2 -> 1f; 1 -> 0.65f; else -> 0.4f }
        val spin = when (state) { 2 -> t * 0.5f; 1 -> t * 0.12f; else -> 0f }
        val d = density
        // a soft halo, only when there is a connection
        if (state > 0) drawCircle(Brush.radialGradient(listOf(a.copy(alpha = 0.22f * k), Color.Transparent), ctr, w * 0.5f), w * 0.5f, ctr)
        val rw = w * 0.47f
        val rh = w * 0.12f
        val rings = floatArrayOf(0.66f, 0.74f, 0.82f, 0.95f)
        fun ring(front: Boolean) {
            val start = if (front) 0f else 180f
            val dim = if (front) 1f else 0.4f
            rings.forEachIndexed { i, sc ->
                val tl = Offset(cx - rw * sc, cy - rh * sc)
                val sz = Size(rw * 2 * sc, rh * 2 * sc)
                drawArc((if (i % 2 == 0) a else b).copy(alpha = (0.30f + 0.12f * i) * k * dim), start, 180f, false, tl, sz,
                    style = Stroke(width = (if (i == 2) 1.6f else 0.9f) * d))
                // lights running round the ring (each ring at its own speed)
                if (on) for (j in 0 until 2) {
                    val ang = ((t * (38f - i * 6f) + j * 180f + i * 47f) % 360f + 360f) % 360f
                    val inFront = ang < 180f
                    if (inFront != front) continue
                    val r = (ang / 180f * PI).toFloat()
                    val p = Offset(cx + rw * sc * cos(r), cy + rh * sc * sin(r))
                    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f * dim), Color.Transparent), p, 4f * d), 4f * d, p)
                    drawCircle(Color.White.copy(alpha = 0.9f * dim), 0.9f * d, p)
                }
            }
        }
        rotate(-22f, ctr) {
            ring(false)
            // the planet: a faint body, wireframe lines that turn, points on the surface, a bright rim
            drawCircle(Brush.radialGradient(listOf(a.copy(alpha = 0.10f * k), b.copy(alpha = 0.16f * k), Color(0xE01A0F1F)),
                Offset(cx - pr * 0.3f, cy - pr * 0.35f), pr * 1.5f), pr, ctr)
            for (i in 1..3) {   // latitude lines
                val y = pr * (i - 2) * 0.48f
                val rx = sqrt(max(0f, pr * pr - y * y))
                drawOval(a.copy(alpha = 0.22f * k), Offset(cx - rx, cy + y - rx * 0.16f), Size(rx * 2, rx * 0.32f), style = Stroke(width = 0.7f * d))
            }
            for (i in 0 until 3) {   // longitude lines: their width follows the turn
                val ph = spin + i * (PI.toFloat() / 3f)
                val rx = abs(cos(ph)) * pr
                if (rx > 0.5f) drawOval(b.copy(alpha = 0.26f * k), Offset(cx - rx, cy - pr), Size(rx * 2, pr * 2), style = Stroke(width = 0.7f * d))
            }
            for (p in saturnPts) {   // points: turned with the planet, nearer ones brighter and bigger
                val x = p[0] * cos(spin) + p[2] * sin(spin)
                val z = -p[0] * sin(spin) + p[2] * cos(spin)
                val f = (z + 1f) / 2f
                drawCircle((if (p[1] > 0) a else b).copy(alpha = (0.12f + 0.7f * f) * k), (0.45f + 0.6f * f) * d, Offset(cx + x * pr, cy + p[1] * pr))
            }
            drawCircle(Brush.sweepGradient(listOf(a.copy(alpha = 0.9f * k), b.copy(alpha = 0.35f * k), a.copy(alpha = 0.15f * k),
                b.copy(alpha = 0.5f * k), a.copy(alpha = 0.9f * k)), ctr), pr, ctr, style = Stroke(width = 1.2f * d))
            ring(true)
        }
    }
}

/** Points spread evenly over a sphere (Fibonacci), for Saturn's surface. */
private val saturnPts: List<FloatArray> by lazy {
    val n = 70
    List(n) { i ->
        val y = 1f - 2f * (i + 0.5f) / n
        val r = sqrt(1f - y * y)
        val th = i * 2.39996f
        floatArrayOf(r * cos(th), y, r * sin(th))
    }
}

private class Mote(val rx: Float, val ry: Float, val sp: Float, val ph: Float, val r: Float)

private val motes: List<Mote> by lazy {
    val rnd = Random(3)
    List(40) { Mote(0.28f + rnd.nextFloat() * 0.62f, 0.2f + rnd.nextFloat() * 0.7f, (0.04f + rnd.nextFloat() * 0.1f) * (if (rnd.nextBoolean()) 1 else -1),
        rnd.nextFloat() * 6.28f, 0.6f + rnd.nextFloat() * 1.1f) }
}

private fun bez(a: Offset, c: Offset, b: Offset, f: Float): Offset {
    val g = 1 - f
    return Offset(g * g * a.x + 2 * g * f * c.x + f * f * b.x, g * g * a.y + 2 * g * f * c.y + f * f * b.y)
}

/** A node on Home: one of Mochi's abilities ([lane] = the activity feed's lane) or one of its agents. */
internal class HNode(val id: String, val label: String, val color: Color, val lane: String? = null, val agent: Agents.Agent? = null)

/** What Mochi actually works with, by how often it is used (2026-12-03 feed: Claude, phone, server, memory, web, GitHub). */
internal val LANE_NODES = listOf(
    HNode("brain", "Claude", Color(0xFFB59CFF), "brain"),
    HNode("phone", "Phone", Color(0xFFFFB86B), "phone"),
    HNode("server", "Server", Color(0xFF9CE37F), "server"),
    HNode("memory", "Memory", Color(0xFF7FE3D9), "memory"),
    HNode("web", "Web", Color(0xFF6FB6FF), "web"),
    HNode("github", "GitHub", Color(0xFFDADCF0), "github"),
)

/** Light travelling along a link: Mochi reaching out to an ability or agent, an agent using a tool or asking another
 *  agent, or a result coming back. [back] = the dimmer return flow. */
private class Pulse(val from: String, val to: String, val at: Long, val color: Color, val back: Boolean)

private const val FLY_MS = 900L
private const val LIT_MS = 7_000L

/** Abilities on an inner ring, agents on an outer one turning the other way; both drift slowly. */
private fun ringPos(i: Int, n: Int, outer: Boolean, t: Float, w: Float, h: Float): Offset {
    val ang = 2 * PI.toFloat() * i / max(1, n) - PI.toFloat() / 2f + (if (outer) PI.toFloat() / max(1, n) else 0f) +
        t * 0.02f * (if (outer) -1 else 1)
    val rx = w * (if (outer) 0.43f else 0.31f)
    val ry = h * (if (outer) 0.42f else 0.27f)
    return Offset(w / 2 + cos(ang) * rx, h * 0.5f + sin(ang) * ry)
}

/** Which node an activity event belongs to, and where its light comes from. */
private fun route(e: Doing.Event, team: List<Agents.Agent>): Pair<String, String>? {
    val agentOf = { n: String -> team.firstOrNull { it.name.equals(n, true) || it.display.equals(n, true) } }
    if (e.who.startsWith("Helper: ")) {
        val me = agentOf(e.who.removePrefix("Helper: ")) ?: return null
        // an agent asking another agent
        team.firstOrNull { it.name != me.name && e.text.contains(it.display, ignoreCase = true) }?.let { return "a:" + me.name to "a:" + it.name }
        val lane = LANE_NODES.firstOrNull { it.lane == e.lane }
        return if (lane != null) "a:" + me.name to lane.id else "core" to "a:" + me.name
    }
    if (e.lane == "helper") {
        val who = team.firstOrNull { e.text.contains(it.display, ignoreCase = true) } ?: return null
        return "core" to "a:" + who.name
    }
    val lane = LANE_NODES.firstOrNull { it.lane == e.lane } ?: return null
    return "core" to lane.id
}

/** 0 idle, 1 listening, 2 talking, 3 muted / resting. */
@Composable
private fun Scene(team: List<Agents.Agent>, now: Long, connected: Boolean, mode: Int, mochiWorking: Boolean,
                  time: State<Float>, onAgent: (Agents.Agent) -> Unit, onLane: (HNode) -> Unit, onMochi: () -> Unit, modifier: Modifier,
                  needs: Int = 0, onYou: () -> Unit = {}, caller: String? = null) {
    // an agent December was passed to on a call (Samir…): its node leaves the orbit, comes up beside Mochi, glows
    var lastCaller by remember { mutableStateOf<String?>(null) }
    if (caller != null) lastCaller = caller
    val callerK by animateFloatAsState(if (caller != null) 1f else 0f, tween(900), label = "caller")
    val callerId = lastCaller?.let { "a:$it" }
    val dim by animateFloatAsState(if (connected) 1f else 0.35f, tween(1200), label = "dim")
    val sceneCtx = LocalContext.current
    val inter = remember { runCatching { sceneCtx.resources.getFont(app.mochi.phone.R.font.inter) }.getOrNull() }
    val label = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; inter?.let { typeface = android.graphics.Typeface.create(it, 500, false) } } }
    val initial = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; inter?.let { typeface = android.graphics.Typeface.create(it, 700, false) } ?: run { isFakeBoldText = true } } }
    val agentNodes = remember(team) { team.map { HNode("a:" + it.name, it.display, it.color, agent = it) } }
    // agents on a long job keep a steady glow between their events (checked once a second, not every frame)
    val busyAgents = team.filter { Agents.working(it.name, now) }.map { "a:" + it.name }.toSet() +
        // and abilities used in the last 45 s (a long Claude step sends few events)
        Doing.events.filter { now - it.at < Doing.BUSY_MS && it.text != "Finished replying" }
            .mapNotNull { e -> LANE_NODES.firstOrNull { it.lane == e.lane }?.id }.toSet()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // the light show follows the activity feed: each new event sends a pulse; a node stays lit a few seconds after
    val pulses = remember { ArrayList<Pulse>() }
    val links = remember { ArrayList<Pulse>() }
    val lit = remember { HashMap<String, Long>() }
    // keyed on the newest event's id, not the count: the feed keeps 600, so once full its size never changes
    var seenId by remember { mutableStateOf<String?>(null) }
    val newest = Doing.events.lastOrNull()?.id
    LaunchedEffect(newest, team) {
        val nowMs = System.currentTimeMillis()
        val list = Doing.events.toList()
        val firstLook = seenId == null
        val from = if (firstLook) list.size else list.indexOfLast { it.id == seenId }.let { if (it < 0) list.indexOfFirst { e -> nowMs - e.at < 5_000 }.let { j -> if (j < 0) list.size else j } else it + 1 }
        // on first look, what happened in the last seconds is shown as lit, without replaying old pulses
        if (firstLook) list.filter { nowMs - it.at < LIT_MS }.forEach { e -> route(e, team)?.let { (_, to) -> lit[to] = e.at } }
        for (e in list.subList(from.coerceIn(0, list.size), list.size)) {
            val (src, to) = route(e, team) ?: continue
            val col = (LANE_NODES.firstOrNull { it.id == to } ?: agentNodes.firstOrNull { it.id == to })?.color ?: Color.White
            val back = e.kind == "line"
            pulses += if (back) Pulse(to, src, nowMs, col, true) else Pulse(src, to, nowMs, col, false)
            links.removeAll { (it.from == src && it.to == to) || (it.from == to && it.to == src) }
            links += Pulse(src, to, nowMs, col, back)
            lit[to] = nowMs + FLY_MS
            if (src != "core") lit[src] = nowMs else if (!back) { FigureState.flashAt = nowMs; FigureState.tint = col.toArgb() }
        }
        while (pulses.size > 24) pulses.removeAt(0)
        while (links.size > 16) links.removeAt(0)
        seenId = list.lastOrNull()?.id ?: ""
    }
    fun positions(t: Float, w: Float, h: Float): Map<String, Offset> {
        val m = HashMap<String, Offset>()
        LANE_NODES.forEachIndexed { i, n -> m[n.id] = ringPos(i, LANE_NODES.size, false, t, w, h) }
        agentNodes.forEachIndexed { i, n -> m[n.id] = ringPos(i, agentNodes.size, true, t, w, h) }
        if (callerId != null && callerK > 0f) m[callerId]?.let { o ->
            val spot = Offset(w * 0.80f, h * 0.15f)
            m[callerId] = Offset(o.x + (spot.x - o.x) * callerK, o.y + (spot.y - o.y) * callerK)
        }
        return m
    }
    // what a screen reader says for the whole map (it is drawn, so it has no parts of its own)
    val nowMsA = System.currentTimeMillis()
    val working = (LANE_NODES + agentNodes).filter { (lit[it.id] ?: 0L) > nowMsA - LIT_MS }.map { it.label }
    val summary = "Mochi with " + LANE_NODES.joinToString { it.label } +
        (if (agentNodes.isNotEmpty()) ", and agents " + agentNodes.joinToString { it.label } else "") +
        (if (working.isNotEmpty()) ". Working now: " + working.joinToString() else ". Nothing working now") +
        (if (needs > 0) ". $needs things need you" else "") + ". Tap a light for details; pinch to zoom; drag to turn."
    Canvas(modifier.semantics { contentDescription = summary }.pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ ->
            FigureState.dragYaw += pan.x * 0.008f
            FigureState.zoom = (FigureState.zoom * zoom).coerceIn(1f, 4.5f)
            FigureState.touchedAt = System.currentTimeMillis()
        }
    }.pointerInput(team, connected, needs) {
        detectTapGestures { p ->
            val pos = positions(time.value, size.width.toFloat(), size.height.toFloat())
            val hit = pos.entries.minByOrNull { (it.value - p).getDistance() }?.takeIf { (it.value - p).getDistance() < 34f * density }?.key
            val onFigure = kotlin.math.abs(p.x - size.width / 2f) < size.width * 0.30f && kotlin.math.abs(p.y - size.height / 2f) < size.height * 0.30f
            val you = Offset(size.width / 2f, 20f * density)
            if (hit != null || onFigure || (needs > 0 && (you - p).getDistance() < 34f * density))
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            when {
                needs > 0 && (you - p).getDistance() < 34f * density -> onYou()
                hit != null && hit.startsWith("a:") -> agentNodes.firstOrNull { it.id == hit }?.agent?.let(onAgent)
                hit != null -> LANE_NODES.firstOrNull { it.id == hit }?.let(onLane)
                onFigure -> onMochi()
            }
        }
    }) {
        val t = time.value
        val nowMs = System.currentTimeMillis()
        val w = this.size.width
        val h = this.size.height
        val d = this.density
        val fig = h * 0.58f
        val cx = w / 2
        val core = Offset(cx, h * 0.5f + (0.27f - FigureState.focus()) * fig * FigureState.zoom)
        val pos = positions(t, w, h)
        fun posOf(id: String) = if (id == "core") core else pos[id] ?: core
        fun litK(id: String): Float {
            if (id == callerId && callerK > 0f) return callerK
            val steady = if (id in busyAgents) 0.45f else 0f
            val at = lit[id] ?: return steady
            val age = nowMs - at
            return maxOf(steady, if (age < 0) 0f else (1f - age / LIT_MS.toFloat()).coerceIn(0f, 1f))
        }
        fun ctrl(a: Offset, b: Offset) = Offset((a.x + b.x) / 2f + (a.y - b.y) * 0.18f, (a.y + b.y) / 2f - (b.x - a.x) * 0.18f)

        // drifting motes: more of them the more Mochi has been doing (December: "nodes increasing as our things increase")
        val moteCount = (16 + Doing.events.count { nowMs - it.at < 6 * 3_600_000L } / 15).coerceAtMost(motes.size)
        for (m in motes.take(moteCount)) {
            val a = t * m.sp + m.ph
            val p = Offset(cx + cos(a) * m.rx * w * 0.5f, h * 0.5f + sin(a * 1.3f) * m.ry * h * 0.5f)
            drawCircle(Color(0xFFFFD9BD).copy(alpha = (0.12f + 0.18f * (0.5f + 0.5f * sin(t * 0.8f + m.ph))) * dim), m.r * d, p)
        }

        val all = LANE_NODES + agentNodes
        fun bend(from: String, to: String, a: Offset, b: Offset) =
            if (from == "core") ctrl(a, b) else if (to == "core") ctrl(b, a) else Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f - 30f * d)

        // the lines: drawn only where something reached out (Mochi to an ability or agent, an agent to another or to
        // memory…), bright as the light arrives, then fading over a few seconds
        if (connected) {
            links.removeAll { nowMs - it.at > LIT_MS }
            for (l in links) {
                val f = ((nowMs - l.at) / LIT_MS.toFloat()).coerceIn(0f, 1f)
                val grow = ((nowMs - l.at) / FLY_MS.toFloat()).coerceIn(0f, 1f)   // the line is drawn behind the light
                val a = posOf(l.from)
                val b = posOf(l.to)
                val c = bend(l.from, l.to, a, b)
                val path = Path()
                val steps = 24
                for (q in 0..(steps * grow).toInt().coerceAtLeast(1)) {
                    val pt = bez(a, c, b, (q / steps.toFloat()).coerceAtMost(grow))
                    if (q == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                }
                val k = (1f - f) * (1f - f)
                drawPath(path, l.color.copy(alpha = 0.16f * k), style = Stroke(width = 6f * d))
                drawPath(path, l.color.copy(alpha = 0.7f * k), style = Stroke(width = 1.4f * d))
            }
        }

        // on a call with an agent: a live line between Mochi and the agent, light flowing both ways
        if (connected && callerId != null && callerK > 0.05f) {
            val a = core
            val b = posOf(callerId)
            val col = agentNodes.firstOrNull { it.id == callerId }?.color ?: Color.White
            val c = ctrl(a, b)
            val path = Path().apply { moveTo(a.x, a.y); quadraticTo(c.x, c.y, b.x, b.y) }
            drawPath(path, col.copy(alpha = 0.18f * callerK), style = Stroke(width = 6f * d))
            drawPath(path, col.copy(alpha = 0.6f * callerK), style = Stroke(width = 1.4f * d))
            for (k in 0 until 3) {
                val f = (t * 0.5f + k / 3f) % 1f
                val q = bez(a, c, b, if (mode == 2) 1f - f else f)   // the agent talking: light comes from it
                drawCircle(col.copy(alpha = 0.4f * callerK), 5f * d, q)
                drawCircle(Color.White.copy(alpha = 0.9f * callerK), 1.8f * d, q)
            }
        }

        // the pulses: a bright head with a fading tail, along the curve
        if (connected) {
            pulses.removeAll { nowMs - it.at > FLY_MS + 200 }
            for (p in pulses) {
                val f = ((nowMs - p.at) / FLY_MS.toFloat()).coerceIn(0f, 1f)
                val a = posOf(p.from)
                val b = posOf(p.to)
                val c = bend(p.from, p.to, a, b)
                val ease = f * f * (3 - 2 * f)
                for (k in 6 downTo 0) {
                    val ff = (ease - k * 0.035f).coerceIn(0f, 1f)
                    val q = bez(a, c, b, ff)
                    val fade = 1f - k / 7f
                    drawCircle(p.color.copy(alpha = (if (p.back) 0.25f else 0.4f) * fade), (6f - k * 0.5f) * d, q)
                }
                val head = bez(a, c, b, ease)
                drawCircle(Color.White.copy(alpha = if (p.back) 0.55f else 0.95f), (if (p.back) 1.8f else 2.6f) * d, head)
            }
        }

        // listening / talking: a ring that spreads from the chest
        val onAgent = callerId != null && caller != null
        if (connected && mode in 1..2) for (k in 0 until (if (mode == 2) 2 else 1)) {
            val f = (t * (if (mode == 2) 0.55f else 0.3f) + k * 0.5f) % 1f
            if (onAgent) {
                val o = posOf(callerId!!)
                val col = agentNodes.firstOrNull { it.id == callerId }?.color ?: Color(0xFFFFB27A)
                drawCircle(col.copy(alpha = (1f - f) * 0.5f), (22f + 50f * f) * d, o, style = Stroke(width = 1.5f * d))
            } else drawCircle(Color(0xFFFFB27A).copy(alpha = (1f - f) * 0.30f), fig * FigureState.zoom * (0.05f + 0.32f * f), core,
                style = Stroke(width = 1.5f * d))
        }

        // you: when something waits for December, a gold node at the top pulses and light flows up to it from Mochi
        if (needs > 0) {
            val you = Offset(cx, 20f * d)
            val gold = Color(0xFFFFD166)
            val c2 = Offset(cx + 40f * d, (core.y + you.y) / 2f)
            val path = Path().apply { moveTo(core.x, core.y); quadraticTo(c2.x, c2.y, you.x, you.y) }
            drawPath(path, gold.copy(alpha = 0.35f * dim), style = Stroke(width = 1.4f * d))
            for (k in 0 until 2) {
                val f = (t * 0.45f + k * 0.5f) % 1f
                val q = bez(core, c2, you, f)
                drawCircle(gold.copy(alpha = 0.35f), 6f * d, q)
                drawCircle(Color.White, 2.2f * d, q)
            }
            val beat = 0.5f + 0.5f * sin(t * 3f)
            drawCircle(Brush.radialGradient(listOf(gold.copy(alpha = 0.5f), Color.Transparent), you, 34f * d), 34f * d, you)
            drawCircle(Color(0xFF241528), 15f * d, you)
            drawCircle(gold, 15f * d, you, style = Stroke(width = 2f * d))
            drawCircle(gold.copy(alpha = (1f - beat) * 0.6f), (19f + 10f * beat) * d, you, style = Stroke(width = 1f * d))
            initial.color = android.graphics.Color.WHITE
            initial.textSize = 13f * d
            drawIntoCanvas { it.nativeCanvas.drawText(needs.toString(), you.x, you.y + 4.6f * d, initial) }
            label.color = gold.toArgb()
            label.textSize = 11f * d
            drawIntoCanvas { it.nativeCanvas.drawText("needs you", you.x, you.y + 30f * d, label) }
        }

        // the nodes: a glass disc with its colour round the edge, lit while it works, its name under it
        label.textSize = 11f * d
        initial.textSize = 13f * d
        for (n in all) {
            val o = pos[n.id] ?: continue
            val k = if (connected) litK(n.id) else 0f
            val isAgent = n.agent != null
            val r = (if (isAgent) 16f else 13f) * d * (if (n.id == callerId) 1f + 0.6f * callerK else 1f)
            val beat = 0.5f + 0.5f * sin(t * 4f)
            val halo = r * (2.6f + 1.6f * k)
            drawCircle(Brush.radialGradient(listOf(n.color.copy(alpha = (0.10f + 0.65f * k) * dim), n.color.copy(alpha = 0.15f * k * dim), Color.Transparent), o, halo), halo, o)
            drawCircle(Color(0xFF241528).copy(alpha = 0.78f), r, o)
            drawCircle(n.color.copy(alpha = (0.10f + 0.30f * k) * dim), r, o)
            drawCircle(n.color.copy(alpha = (0.45f + 0.55f * k) * dim), r, o, style = Stroke(width = (1.2f + 1.2f * k) * d))
            if (k > 0.05f) drawCircle(n.color.copy(alpha = k * (1f - beat) * 0.6f), r + (4f + 10f * beat) * d, o, style = Stroke(width = 1f * d))
            if (isAgent) {
                initial.color = Color.White.copy(alpha = (0.75f + 0.25f * k) * dim).toArgb()
                drawIntoCanvas { it.nativeCanvas.drawText(n.label.take(1).uppercase(), o.x, o.y + 4.6f * d, initial) }
            } else drawCircle(n.color.copy(alpha = (0.6f + 0.4f * k) * dim), (2.6f + 1.6f * k) * d, o)
            label.color = Color.White.copy(alpha = (0.55f + 0.4f * k) * dim).toArgb()
            val name = if (n.id == callerId && caller != null) n.label + (if (mode == 2) " · talking" else " · on the call") else n.label
            drawIntoCanvas { it.nativeCanvas.drawText(name, o.x, o.y + r + 13f * d, label) }
        }
    }
}

private fun Color.toArgb(): Int = android.graphics.Color.argb((alpha * 255).toInt().coerceIn(0, 255), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

// ---------------------------------------------------------------- the screen

/** Another page's Talk button: go Home and start the call there (Home is where calls happen now). */
internal object HomeTalk { @Volatile var pending = false }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CosmosScreen(go: (String) -> Unit) {
    val ctx = LocalContext.current
    CompositionLocalProvider(LocalMochi provides DarkColors) { CosmosBody(go, ctx) }
}

/** Home's popups and buttons: near-solid deep navy, so text reads clearly over the moving scene. */
private val SHEET_BG = Color(0xF5221426)

private enum class Sheet { None, Server, Mochi, Agent, Lane }

@Composable
private fun CosmosBody(go: (String) -> Unit, ctx: android.content.Context) {
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    val time = remember { mutableFloatStateOf(0f) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tail by remember { mutableStateOf<String?>(tailnetIp()) }
    var tailAt by remember { mutableLongStateOf(0L) }
    var ringUp by remember { mutableStateOf(RingService.connected) }
    var onCall by remember { mutableStateOf(Call.active) }
    var muted by remember { mutableStateOf(false) }
    var micOff by remember { mutableStateOf(false) }
    var callAgent by remember { mutableStateOf<String?>(null) }
    var frozen by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf("speaker") }
    var freezeTapAt by remember { mutableLongStateOf(0L) }
    var talking by remember { mutableStateOf(false) }
    var resting by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var team by remember { mutableStateOf(Agents.cached(ctx)) }
    var needs by remember { mutableIntStateOf(0) }
    var update by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(Sheet.None) }
    var lastSheet by remember { mutableStateOf(Sheet.None) }
    var picked by remember { mutableStateOf<Agents.Agent?>(null) }
    var lane by remember { mutableStateOf<HNode?>(null) }
    var ask by remember { mutableStateOf("") }
    var tokens by remember { mutableStateOf<Map<String, Doing.Tokens>>(emptyMap()) }
    // the server's answer: only asked for while the Saturn sheet is open
    var probing by remember { mutableStateOf(false) }
    var probeMs by remember { mutableLongStateOf(-1L) }
    var probeFailed by remember { mutableStateOf(false) }
    val configured = Mochi.configured(ctx)

    // the sky's clock (30 frames a second at most), only while the screen is showing
    WhileVisible {
        var last = 0L
        var beat = 0L
        while (true) androidx.compose.runtime.withFrameMillis { ms ->
            // when all is quiet the node layer moves every other beat, like the 3D figure under it (battery)
            beat++
            val quiet = System.currentTimeMillis() - FigureState.touchedAt > 10_000 &&
                System.currentTimeMillis() - FigureState.flashAt > 10_000 && !Call.active && FigureState.energy <= 0.5f
            if (!quiet || beat % 2 == 0L) { last = ms; time.floatValue = ms / 1000f }
        }
    }
    // the phone's own state: local looks, no network
    WhileVisible {
        while (true) {
            now = System.currentTimeMillis()
            if (now - tailAt > 5_000 || sheet == Sheet.Server) { tail = tailnetIp(); tailAt = now }
            ringUp = RingService.connected
            onCall = Call.active; muted = Call.muted || Call.frozen; micOff = Call.muted; frozen = Call.frozen; callAgent = if (Call.active) Call.agent else null
            sound = when { Call.silent -> "silent"; Call.speaker -> "speaker"; else -> "earpiece" }; talking = Call.talking(); resting = Call.resting; status = Call.status
            delay(if (Call.active) 300 else 1_500)
        }
    }
    // what the home needs once per visit (and what needs December once a minute while connected)
    WhileVisible(configured) {
        if (!configured) return@WhileVisible
        io(this, { Doing.backfill(ctx) }) {}
        io(this, { Agents.load(ctx) }) { team = it }
        io(this, { Updater.available(ctx) }) { update = it != null }
        delay(2_000) // the ring connection comes up just after the screen
        while (true) {
            if (RingService.connected) io(this, { Mochi.approvals(ctx).size }) { needs = it }
            delay(60_000)
        }
    }

    val connected = ringUp
    // the screen stays on while a call is on Home (2026-12-13, December: "when in call dont make the screen go off")
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(onCall) {
        view.keepScreenOn = onCall
        onDispose { view.keepScreenOn = false }
    }
    // an approval during a call pops up on the call screen (2026-12-13): Approve, Not now, a typed answer, or close
    // (closed ones stay in Today's list, as before)
    var callAsk by remember { mutableStateOf<JSONObject?>(null) }
    var closedAsks by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(onCall, configured) {
        while (onCall && configured) {
            if (RingService.connected) io(scope, { Mochi.approvals(ctx) }) { list ->
                needs = list.size
                callAsk = list.firstOrNull { it.optString("approve_url").isNotEmpty() && it.optString("id") !in closedAsks }
            }
            delay(3_000)
        }
        callAsk = null
    }
    val saturn = if (connected) 2 else if (tail != null) 1 else 0
    val mochiWorking = connected && Doing.busy(now)
    val mode = when { !onCall -> 0; muted || resting -> 3; talking -> 2; else -> 1 }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) ctx.startForegroundService(Intent(ctx, CallService::class.java))
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    fun talk() {
        if (!configured || Call.active) return
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            ctx.startForegroundService(Intent(ctx, CallService::class.java))
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
    // another page's Talk (or a chat's call button) asked for a call: start it each time Home comes on screen
    WhileVisible { if (HomeTalk.pending) { HomeTalk.pending = false; talk() } }
    fun openServer() {
        sheet = Sheet.Server; probeFailed = false; probeMs = -1
        if (tail == null && !connected) return // the phone isn't on Tailscale: nothing to ask
        probing = true
        io(scope, { Doing.today(ctx) }) { tokens = it }
        io(scope, { Mochi.ramLabel(ctx) }) {}
        io(scope, { val t0 = System.nanoTime(); ServerStatus.load(ctx); (System.nanoTime() - t0) / 1_000_000 },
            { probing = false; probeFailed = true }) { probing = false; probeMs = it }
    }
    fun openAgent(a: Agents.Agent) { picked = a; sheet = Sheet.Agent }

    // the zoom December chose is kept for next time
    androidx.compose.runtime.DisposableEffect(Unit) {
        val prefs = ctx.getSharedPreferences("mochi", android.content.Context.MODE_PRIVATE)
        FigureState.zoom = prefs.getFloat("figure_zoom", 2.4f).coerceIn(1f, 4.5f)
        onDispose { prefs.edit().putFloat("figure_zoom", FigureState.zoom).apply() }
    }
    WhileVisible {
        try { kotlinx.coroutines.awaitCancellation() }
        finally { ctx.getSharedPreferences("mochi", android.content.Context.MODE_PRIVATE).edit().putFloat("figure_zoom", FigureState.zoom).apply() }
    }

    // what the 3D figure shows follows what Mochi is doing
    SideEffect {
        FigureState.energy = when { !connected -> 0.3f; mode == 2 -> 1.6f; mochiWorking -> 1.2f; mode == 1 -> 0.8f; mode == 3 -> 0.4f; else -> 0.5f }
        FigureState.glow = if (!connected) 0.15f else if (mode == 3 || callAgent != null) 0.5f else 1f
        if (callAgent != null) FigureState.energy = 0.5f   // the agent is the one talking: Mochi rests
        FigureState.lite = Look.less
    }

    Box(Modifier.fillMaxSize()) {
        // the plain galaxy: only seen if the phone can't draw the 3D figure (then it twinkles itself)
        Canvas(Modifier.fillMaxSize()) { sky(if (FigureState.failed) time.value else 0f) }
        FigureGL(Modifier.fillMaxSize())
        val sceneTop by androidx.compose.animation.core.animateDpAsState(if (onCall) 44.dp else 56.dp, tween(600), label = "top")
        val sceneBottom by androidx.compose.animation.core.animateDpAsState(if (onCall) 300.dp else 236.dp, tween(600), label = "bottom")
        Scene(team, now, connected, mode, mochiWorking, time, onAgent = ::openAgent, onLane = { lane = it; sheet = Sheet.Lane }, onMochi = { if (connected) sheet = Sheet.Mochi else openServer() }, needs = needs, onYou = { go("today") }, caller = callAgent,
            modifier = Modifier.fillMaxSize().systemBarsPadding().padding(top = sceneTop, bottom = sceneBottom).onGloballyPositioned {
                val r = it.boundsInRoot(); FigureState.cx = r.center.x; FigureState.cy = r.center.y; FigureState.fig = r.height * 0.58f
            })

        // the first visits: how to use the scene, shown for a few seconds, three times at most
        var hint by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val p = ctx.getSharedPreferences("mochi", android.content.Context.MODE_PRIVATE)
            val seen = p.getInt("home_hint", 0)
            if (seen < 3) { p.edit().putInt("home_hint", seen + 1).apply(); delay(1_200); hint = true; delay(7_000); hint = false }
        }
        androidx.compose.animation.AnimatedVisibility(hint, Modifier.align(Alignment.Center),
            enter = androidx.compose.animation.fadeIn(tween(500)), exit = androidx.compose.animation.fadeOut(tween(800))) {
            Text("Pinch to zoom · drag to turn · tap a light", style = Type.small, color = c.ink,
                modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0x991A0F1F)).padding(horizontal = Space.m, vertical = Space.s))
        }

        // top: Saturn, and on the right what needs you + settings
        Row(Modifier.fillMaxWidth().systemBarsPadding().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            // tap: the connection; double tap: the other home (2026-12-13)
            Box(Modifier.size(60.dp).clip(CircleShape).combinedClickable(role = Role.Button, onDoubleClick = { go("today") }) { openServer() }
                .semantics { contentDescription = when (saturn) { 2 -> "Connection: connected. Tap for details"; 1 -> "Connection: server not reachable. Tap for details"; else -> "Connection: not connected. Tap for details" } }) {
                Saturn(saturn, time, Modifier.fillMaxSize())
            }
            Box(Modifier.weight(1f))
            if (needs > 0 || update) {
                Text(buildString { if (needs > 0) append("$needs need you"); if (needs > 0 && update) append(" · "); if (update) append("Update ready") },
                    style = Type.small.copy(fontWeight = Type.strong), color = c.ink,
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(c.needs.copy(alpha = 0.22f))
                        .border(1.dp, c.needs.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                        .clickable(role = Role.Button) { go("today") }.padding(horizontal = Space.m, vertical = 10.dp))
                Box(Modifier.size(Space.s))
            }
            ProfileButton { go("settings") }
        }

        callAsk?.let { a -> if (onCall) CallApproval(a, onClose = { closedAsks = closedAsks + a.optString("id"); callAsk = null },
            onDone = { closedAsks = closedAsks + a.optString("id"); callAsk = null; RingService.clearApprovalNotice(ctx) }) }

        if (!onCall) {
            // bottom: what Mochi did last (tap for the work map), then the ask bar: type and send, or the mic to talk
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().systemBarsPadding().imePadding().padding(horizontal = Space.l, vertical = Space.s),
                verticalArrangement = Arrangement.spacedBy(Space.s)) {
                val recent = Doing.events.filter { it.kind == "step" && now - it.at < 30 * 60_000L }.takeLast(2).reversed()
                if (recent.isNotEmpty() && configured) {
                    Glass(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), padding = Space.m, spacing = 6.dp, onClick = { sheet = Sheet.Mochi }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(if (mochiWorking) c.live else c.muted))
                            Text("  LIVE ACTIVITY", style = Type.small.copy(fontWeight = Type.strong), color = c.muted, modifier = Modifier.weight(1f))
                            Text("View all ›", style = Type.small, color = c.muted)
                        }
                        // the request Mochi is on now, with a light that runs along a bar while it works
                        val work = if (connected) liveWork(now) else null
                        if (work != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                Text(work.ask, style = Type.small.copy(fontWeight = Type.strong), color = c.ink, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(if (work.stuck) "quiet for ${secs(work.quietMs)}" else secs(now - work.startedAt), style = Type.small,
                                    color = if (work.stuck) c.stuck else c.muted)
                            }
                            val run = androidx.compose.animation.core.rememberInfiniteTransition(label = "bar")
                            val x by run.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
                                tween(1600, easing = androidx.compose.animation.core.LinearEasing)), label = "x")
                            val barCol = if (work.stuck) c.stuck else c.live
                            Canvas(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))) {
                                drawRect(barCol.copy(alpha = 0.15f))
                                if (!work.stuck) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, barCol, Color.Transparent),
                                    size.width * (x - 0.3f), size.width * (x + 0.3f)))
                            }
                        }
                        recent.forEach { e ->
                            val col = LANE_NODES.firstOrNull { it.lane == e.lane }?.color ?: c.live
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                Box(Modifier.size(22.dp).clip(CircleShape).background(col.copy(alpha = 0.18f)).border(1.dp, col.copy(alpha = 0.7f), CircleShape))
                                Text((if (e.who.startsWith("Helper: ")) Agents.display(e.who.removePrefix("Helper: "), team) + ": " else "") + e.text,
                                    style = Type.small, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(DateUtils.getRelativeTimeSpanString(e.at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString(),
                                    style = Type.small, color = c.muted)
                            }
                        }
                    }
                } else {
                    Text(if (!configured) "Set up Mochi in Settings" else greeting(), style = Type.title, color = c.ink.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
                // one-tap asks, while the bar is empty
                if (ask.isEmpty() && connected) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    listOf("What did I miss?", "Plan my day", "Server health", "Reminders").forEach { q ->
                        Text(q, style = Type.small.copy(fontWeight = Type.strong), color = c.ink,
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).glassCard(c, RoundedCornerShape(16.dp))
                                .clickable(role = Role.Button) {
                                    if (q == "Reminders") go("reminders") else MainActivity.openChat(ctx, text = q, send = true)
                                }.padding(horizontal = Space.m, vertical = Space.s))
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(SHEET_BG).border(1.dp, c.line, CircleShape)
                    .clickable(role = Role.Button) { go("today") }.semantics { contentDescription = "Today: what needs you, chats, updates" },
                    contentAlignment = Alignment.Center) { LineIcon(Icons2.Home, c.ink, 22.dp) }
                Glass(Modifier.weight(1f), shape = RoundedCornerShape(32.dp), padding = 6.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Box(Modifier.padding(start = Space.m).size(10.dp).clip(CircleShape).background(Brush.radialGradient(listOf(Color.White, c.coral))))
                        Box(Modifier.weight(1f).padding(vertical = Space.m)) {
                            if (ask.isEmpty()) Text(if (connected) "Ask Mochi anything…" else "Not connected: tap Saturn", style = Type.body, color = c.muted)
                            BasicTextField(ask, { ask = it }, textStyle = Type.body.copy(color = c.ink), cursorBrush = SolidColor(c.ink), maxLines = 4,
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                                    imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = {
                                    if (ask.isNotBlank()) { MainActivity.openChat(ctx, text = ask.trim(), send = true); ask = "" }
                                }),
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Ask Mochi" })
                        }
                        val sendIt = ask.isNotBlank()
                        Box(Modifier.size(48.dp).clip(CircleShape).background(app.mochi.phone.ui.AccentBrush)
                            .clickable(role = Role.Button) {
                                if (sendIt) { MainActivity.openChat(ctx, text = ask.trim(), send = true); ask = "" } else talk()
                            }.semantics { contentDescription = if (sendIt) "Send" else "Talk to Mochi" }, contentAlignment = Alignment.Center) {
                            LineIcon(if (sendIt) Icons2.Send else Icons2.Mic, Color.White, 22.dp)
                        }
                    }
                }
                }
            }
        } else {
            // on a call: the last few things said, each marked with who said it (You / Mochi / the agent), then the bar
            Column(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 112.dp, start = Space.l, end = Space.l).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val lines = Call.said.filter { it.role != "system" && it.text.isNotBlank() }.takeLast(3)
                val them = callAgent?.let { Agents.display(it, team) } ?: "Mochi"
                lines.forEachIndexed { i, l -> CallLine(if (l.role == "user") "You" else them, l.text, l.role == "user", i == lines.lastIndex) }
                val secs = ((now - Call.startedAtMs) / 1000).coerceAtLeast(0)
                Text((callAgent?.let { "With $them · " } ?: "") + "%d:%02d".format(secs / 60, secs % 60) + (if (status.isNotBlank()) " · $status" else ""),
                    style = Type.small.copy(fontFeatureSettings = "tnum"), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = Space.xs))
            }
            Glass(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(horizontal = Space.l, vertical = Space.s).fillMaxWidth(),
                shape = RoundedCornerShape(36.dp), padding = 8.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    // the same four as the old call screen: Mute, Freeze, Speaker → Earpiece → Text only, End
                    BarItem(if (micOff) "Unmute" else "Mute", if (micOff) Icons2.MicOff else Icons2.Mic,
                        if (micOff) c.ink else c.field, if (micOff) c.bg else c.ink) {
                        Call.muted = !Call.muted; micOff = Call.muted
                    }
                    // resting (a silence nobody asked for) wakes; a freeze December asked for unfreezes. A second tap
                    // within a second is the same press (2026-11-22: Mochi said "I'm here" twice)
                    val freezeLabel = when { resting -> "Wake"; frozen -> "Unfreeze"; else -> "Freeze" }
                    BarItem(freezeLabel, Icons2.Snow, if (frozen) c.blueInk else c.field, if (frozen) c.bg else c.ink) {
                        val t = System.currentTimeMillis()
                        if (t - freezeTapAt >= 1_000) {
                            freezeTapAt = t
                            if (Call.frozen) Call.unfreeze() else Call.freezeNow()
                            frozen = Call.frozen
                        }
                    }
                    BarItem(when (sound) { "silent" -> "Text only"; "speaker" -> "Speaker"; else -> "Earpiece" },
                        when (sound) { "silent" -> Icons2.Muted; "speaker" -> Icons2.Speaker; else -> Icons2.Earpiece },
                        if (sound == "silent") c.ink else c.field, if (sound == "silent") c.bg else c.ink) {
                        when (sound) {
                            "speaker" -> Call.setSpeaker(false)
                            "earpiece" -> Call.silent = true
                            else -> { Call.silent = false; Call.setSpeaker(true) }
                        }
                        sound = when { Call.silent -> "silent"; Call.speaker -> "speaker"; else -> "earpiece" }
                    }
                    BarItem("End", Icons2.HangUp, app.mochi.phone.ui.EndRed, Color.White) { Call.end() }
                }
            }
        }

        // sheets: they fade and rise in, and fade out (the last one stays drawn while it leaves)
        if (sheet != Sheet.None) lastSheet = sheet
        androidx.compose.animation.AnimatedVisibility(sheet == Sheet.Server, Modifier.fillMaxSize(),
            enter = androidx.compose.animation.fadeIn(tween(180)) + androidx.compose.animation.slideInVertically(tween(260)) { it / 12 },
            exit = androidx.compose.animation.fadeOut(tween(150))) {
          Box(Modifier.fillMaxSize()) {
            val shown = lastSheet

            Box(Modifier.fillMaxSize().background(Color(0xA6000000)).clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null) { sheet = Sheet.None })
            when (shown) {
                Sheet.Server -> Box(Modifier.align(Alignment.TopStart).systemBarsPadding().padding(top = 68.dp, start = Space.l, end = Space.l)) {
                    ServerSheet(tail, connected, probing, probeMs, probeFailed, tokens, onCall, ::openServer, go) { sheet = Sheet.None }
                }
                else -> {}
            }
        
          }
        }
        when (sheet) {
            Sheet.Mochi -> LogSheet("Mochi", c.coral, if (!connected) "not connected" else if (mochiWorking) "working" else "ready",
                connected, team, { logCore() }) { sheet = Sheet.None }
            Sheet.Agent -> picked?.let { a ->
                LogSheet(a.display, a.color, if (connected && Agents.working(a.name, now)) "working" else "resting", connected, team,
                    { logAgent(a.name) }, subtitle = a.role, open = { sheet = Sheet.None; AgentsActivity.open(ctx, a.name) }) { sheet = Sheet.None }
            }
            Sheet.Lane -> lane?.let { n ->
                LogSheet(n.label, n.color, if (connected && Doing.events.lastOrNull { it.lane == n.lane && it.kind == "step" }?.let { now - it.at < Doing.BUSY_MS } == true) "in use" else "idle",
                    connected, team, { logLane(n.lane ?: "") }) { sheet = Sheet.None }
            }
            else -> {}
        }
    }
}

@Composable
private fun BarItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, bg: Color, tint: Color, onClick: () -> Unit) {
    val c = LocalMochi.current
    Column(Modifier.clip(RoundedCornerShape(28.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.xs, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) { LineIcon(icon, tint, 24.dp) }
        Text(label, style = Type.small, color = c.muted)
    }
}

// ---------------------------------------------------------------- sheets

@Composable
private fun Line(label: String, value: String, phase: Phase? = null) {
    val c = LocalMochi.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        if (phase != null) StateDot(phase, 16.dp)
        Text(label, style = Type.small, color = c.muted, modifier = Modifier.weight(1f))
        Text(value, style = Type.small.copy(fontWeight = Type.strong), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ServerSheet(tail: String?, connected: Boolean, probing: Boolean, ms: Long, failed: Boolean, tokens: Map<String, Doing.Tokens>,
                        onCall: Boolean, again: () -> Unit, go: (String) -> Unit, close: () -> Unit) {
    val c = LocalMochi.current
    val ctx = LocalContext.current
    Glass(Modifier.fillMaxWidth(), tint = SHEET_BG, spacing = Space.s) {
        val phase = when { connected -> Phase.Done; tail != null -> Phase.Stuck; else -> Phase.Off }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            StateDot(phase)
            Text(when { connected -> "Connected"; tail != null -> "Phone is on Tailscale, server not reachable"; else -> "Phone is not on Tailscale" },
                style = Type.title, color = c.ink, modifier = Modifier.weight(1f))
        }
        Line("Phone on Tailscale", if (tail != null) "yes · $tail" else "no", if (tail != null) Phase.Done else Phase.Off)
        Line("Server", Mochi.host(ctx).substringBefore('.').ifBlank { "not set" }, if (connected) Phase.Done else if (tail != null) Phase.Stuck else Phase.Off)
        when {
            tail == null && !connected -> Text("Turn Tailscale on in the Tailscale app, then open this again.", style = Type.small, color = c.muted)
            probing -> Text("Checking the server…", style = Type.small, color = c.muted)
            failed -> Text("The server didn't answer. It may be off, restarting or out of reach from this network.", style = Type.small, color = c.danger)
            ms >= 0 -> {
                Line("Answered in", "$ms ms")
                if (ServerStatus.ram >= 0) Line("Memory (RAM) used", "${ServerStatus.ram}%")
                if (ServerStatus.disk >= 0) Line("Storage used", "${ServerStatus.disk}% · ${"%.0f".format(ServerStatus.freeGb)} GB free")
                val sv = ServerStatus.services
                if (sv.isNotEmpty()) {
                    val up = sv.count { it.state == "active" }
                    val bad = sv.filter { it.state == "failed" }
                    Line("Services running", "$up of ${sv.size}", if (bad.isEmpty()) Phase.Done else Phase.Stuck)
                    if (bad.isNotEmpty()) Text("Failed: " + bad.joinToString { it.name }, style = Type.small, color = c.danger)
                }
                // who is logged in to the server over SSH (moved here from the other home, 2026-12-06)
                val logins = Mochi.lastLogins
                val strangers = logins.count { !it.optBoolean("yours") }
                Line("Logged in over SSH", if (logins.isEmpty()) "nobody" else "${logins.size}", if (strangers > 0) Phase.Stuck else Phase.Done)
                logins.forEach { l ->
                    val since = l.optString("since").split(" ").getOrNull(2)?.take(5) ?: ""
                    Text("${l.optString("user")} from ${l.optString("from")}${if (since.isNotEmpty()) " since $since" else ""}" +
                        if (l.optBoolean("yours")) "" else "  (NOT one of your devices)",
                        style = Type.small, color = if (l.optBoolean("yours")) c.muted else c.danger)
                }
            }
        }
        // today's model use (also moved here from the other home)
        val gemini = Doing.geminiToday(ctx) + (if (onCall) Call.geminiTokens else 0)
        tokens.entries.filter { it.value.total > 0 }.sortedByDescending { it.value.total }.forEach { (m, t) ->
            Line("${m.replaceFirstChar { it.uppercase() }} today", "${Doing.fmt(t.total)} tokens")
        }
        if (gemini > 0) Line("Gemini voice today", "≈${Doing.fmt(gemini)} tokens")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (tail != null || connected) Pill("Check again", false, Modifier.weight(1f)) { again() }
            // the other home (greeting, what needs you, chats): also reachable here during a call
            Pill("Switch home", true, Modifier.weight(1f)) { close(); go("today") }
        }
    }
}

/** One thing said on a call, as a plain row (2026-12-06: rows, not chat bubbles): who said it in a short column on the
 *  left (Mochi orange, You white), the words beside it. Older rows are dimmer and shorter; the newest may run longer. */
@Composable
private fun CallLine(who: String, text: String, mine: Boolean, newest: Boolean) {
    val c = LocalMochi.current
    Row(Modifier.fillMaxWidth().alpha(if (newest) 1f else 0.55f), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(who, style = Type.small.copy(fontSize = 13.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold), maxLines = 1,
            color = if (mine) c.muted else Color(0xFFFFB27A), modifier = Modifier.width(64.dp))
        Text(text, style = Type.body.copy(fontSize = 16.sp, lineHeight = 23.sp), color = c.ink,
            maxLines = if (newest) 5 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

/** The "you" button, the same on both homes, top right: a person in a glass circle; opens Settings. */
@Composable
internal fun ProfileButton(onClick: () -> Unit) {
    val c = LocalMochi.current
    Box(Modifier.size(48.dp).clip(CircleShape).glassCard(c, CircleShape).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "You and settings" }, contentAlignment = Alignment.Center) { LineIcon(Icons2.Person, c.ink, 22.dp) }
}

// ---------------------------------------------------------------- a node's log

/** One row of a log: a step, the lines that happened inside it, and the request it was for. */
private class LogRow(val step: Doing.Event, val lines: List<Doing.Event>, val ask: String?)

private fun rowsOf(tasks: List<Doing.TaskView>): List<LogRow> =
    tasks.flatMap { t -> t.steps.map { LogRow(it.step, it.lines, t.task?.text) } }.sortedByDescending { it.step.at }

/** Everything Mochi did, newest first. */
private fun logCore(): List<LogRow> = rowsOf(Doing.tasks())

/** Everything one agent did. */
private fun logAgent(name: String): List<LogRow> = rowsOf(Agents.tasks(name))

/** Everything done with one ability (Claude, Phone, Server…). */
private fun logLane(lane: String): List<LogRow> {
    val all = Doing.events.toList()
    val lines = all.filter { it.kind == "line" }.groupBy { it.step }
    val asks = all.filter { it.kind == "task" }.associate { it.id to it.text }
    return all.filter { it.kind == "step" && it.lane == lane }.map { LogRow(it, lines[it.id].orEmpty(), asks[it.task]) }
        .sortedByDescending { it.step.at }
}

/**
 * A node's whole log as a bottom sheet (2026-12-06: no buttons, only what was done). It opens half way; drag or scroll up
 * for all of it. Each row is one step in a line or two with a ▸ on the left; a tap opens it to the full text, the request
 * it was for, and every line inside it (the server is asked for the step's lines it kept that the phone didn't).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun LogSheet(title: String, color: Color, state: String, connected: Boolean, team: List<Agents.Agent>, rows: () -> List<LogRow>,
                     subtitle: String = "", open: (() -> Unit)? = null, close: () -> Unit) {
    val c = LocalMochi.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = androidx.compose.material3.rememberModalBottomSheetState()
    @Suppress("UNUSED_VARIABLE") val changes = Doing.events.size   // read here, so the log follows the feed live
    val list = rows()
    val opened = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    val more = remember { androidx.compose.runtime.mutableStateMapOf<String, List<Doing.Event>>() }
    val day = java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM")
    val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    fun dayOf(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    fun timeOf(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(clock)
    // statusBarsPadding: pulled all the way up, the sheet stops below the clock and battery line (2026-12-06)
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = close, sheetState = sheetState, containerColor = Color(0xFA1E1223),
        modifier = Modifier.statusBarsPadding(),
        contentColor = c.ink, scrimColor = Color(0x8C000000), shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(40.dp, 4.dp).clip(CircleShape).background(c.line)) }) {
        // the head: its light, its name, what it's doing, how many steps
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(color))
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.display, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(state, subtitle, "${list.size} step${if (list.size == 1) "" else "s"}").filter { it.isNotBlank() }.joinToString(" · "),
                    style = Type.small, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // an agent's own page (its jobs, schedule, chat), top right of the sheet
            if (open != null) Box(Modifier.size(44.dp).clip(CircleShape).glassCard(c, CircleShape).clickable(role = Role.Button, onClick = open)
                .semantics { contentDescription = "Open $title's page" }, contentAlignment = Alignment.Center) { LineIcon(Icons2.Open, c.ink, 20.dp) }
        }
        if (list.isEmpty()) {
            Text(if (connected) "Nothing done here yet." else "Not connected: what was done shows once the phone reaches the server.",
                style = Type.body, color = c.muted, modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.xl))
            Spacer(Modifier.height(Space.xxl))
            return@ModalBottomSheet
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = Space.l, end = Space.l, bottom = Space.xxl)) {
            list.forEachIndexed { i, r ->
                val d = dayOf(r.step.at)
                if (i == 0 || dayOf(list[i - 1].step.at) != d) item(key = "day:$d") {
                    val today = java.time.LocalDate.now()
                    Text(when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> d.format(day) }.uppercase(),
                        style = Type.small.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp), color = c.muted,
                        modifier = Modifier.padding(start = Space.s, top = Space.l, bottom = Space.xs))
                }
                item(key = r.step.id) {
                    val isOpen = opened[r.step.id] == true
                    val turn by animateFloatAsState(if (isOpen) 90f else 0f, tween(180), label = "chev")
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (isOpen) Color(0x14FFFFFF) else Color.Transparent)
                        .clickable(role = Role.Button) {
                            opened[r.step.id] = !isOpen
                            if (!isOpen && connected && r.step.id !in more && r.step.id.matches(Regex("[0-9a-f]{1,32}")))
                                io(scope, { Doing.step(ctx, r.step.id).filter { it.kind == "line" } }) { more[r.step.id] = it }
                        }.padding(horizontal = Space.s, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            Box(Modifier.padding(top = 2.dp).size(18.dp).rotate(turn), contentAlignment = Alignment.Center) {
                                Text("›", style = Type.title.copy(lineHeight = 18.sp), color = color)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(r.step.text, style = Type.body, color = c.ink, maxLines = if (isOpen) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                                val by = if (r.step.who.startsWith("Helper: ")) Agents.display(r.step.who.removePrefix("Helper: "), team) else ""
                                Text(listOf(timeOf(r.step.at), by, if (r.lines.isNotEmpty()) "${r.lines.size} inside" else "").filter { it.isNotBlank() }.joinToString(" · "),
                                    style = Type.small.copy(fontFeatureSettings = "tnum"), color = c.muted)
                            }
                        }
                        androidx.compose.animation.AnimatedVisibility(isOpen) {
                            Column(Modifier.fillMaxWidth().padding(start = 26.dp, top = Space.s), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                r.ask?.takeIf { it.isNotBlank() && it != r.step.text }?.let { LogField("Asked", it) }
                                r.step.detail.takeIf { it.isNotBlank() }?.let { LogField("Detail", it) }
                                r.step.repo.takeIf { it.isNotBlank() }?.let { LogField("Project", it) }
                                r.step.model.takeIf { it.isNotBlank() }?.let { LogField("Model", it) }
                                val inside = (more[r.step.id] ?: r.lines).sortedBy { it.at }
                                if (inside.isNotEmpty()) {
                                    Text("WHAT HAPPENED", style = Type.small.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp), color = c.muted)
                                    inside.forEach { l ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                            Text(timeOf(l.at), style = Type.small.copy(fontFeatureSettings = "tnum"), color = c.muted)
                                            Column(Modifier.weight(1f)) {
                                                Text(l.text, style = Type.small, color = c.ink)
                                                if (l.detail.isNotBlank()) Text(l.detail, style = Type.small, color = c.muted)
                                            }
                                        }
                                    }
                                } else if (r.step.detail.isBlank() && r.ask.isNullOrBlank())
                                    Text("Nothing more was recorded for this step.", style = Type.small, color = c.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogField(label: String, value: String) {
    val c = LocalMochi.current
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label.uppercase(), style = Type.small.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp), color = c.muted)
        Text(value, style = Type.small, color = c.ink)
    }
}


/** An approval while December is on a call, over the call screen: Approve, Not now, a typed answer into the call's
 *  chat, or close (it stays in Today's list). An email or post to someone else needs a second tap on Approve. */
@Composable
private fun BoxScope.CallApproval(a: JSONObject, onClose: () -> Unit, onDone: () -> Unit) {
    val c = LocalMochi.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(a.optString("id")) { mutableStateOf(false) }
    var sure by remember(a.optString("id")) { mutableStateOf(false) }
    var typed by remember(a.optString("id")) { mutableStateOf("") }
    var failed by remember(a.optString("id")) { mutableStateOf("") }
    val outward = a.optString("kind") in setOf("mail", "linkedin")
    fun decide(allow: Boolean) {
        busy = true
        io(scope, { Mochi.decideApproval(ctx, a.optString("approve_url"), allow) }, { busy = false; failed = "Didn't go through: try again" }) { busy = false; onDone() }
    }
    Glass(Modifier.align(Alignment.TopCenter).systemBarsPadding().padding(top = 76.dp, start = Space.l, end = Space.l).fillMaxWidth(),
        tint = c.needs.copy(alpha = 0.22f), padding = Space.m) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(when (a.optString("kind")) { "mail" -> "EMAIL"; "linkedin" -> "LINKEDIN POST"; "browse" -> "BROWSER"; "decision" -> "DECISION"; else -> "APPROVAL" },
                style = Type.small.copy(fontWeight = Type.strong), color = c.muted, modifier = Modifier.weight(1f))
            Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button) { onClose() }
                .semantics { contentDescription = "Close: it stays in Today" }, contentAlignment = Alignment.Center) {
                Text("✕", style = Type.body, color = c.ink)
            }
        }
        Text(a.optString("title", "Approval"), style = Type.title, color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (a.optString("text").isNotBlank()) Text(a.optString("text"), style = Type.small, color = c.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (failed.isNotEmpty()) Text(failed, style = Type.small, color = c.danger)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Pill(if (busy) "…" else if (outward && sure) "Tap again to send" else "Approve", true, Modifier.weight(1f)) {
                if (busy) return@Pill
                if (outward && !sure) sure = true else decide(true)
            }
            Pill("Not now", false, Modifier.weight(1f)) { if (!busy) decide(false) }
        }
        // a typed answer goes into the call's chat, where Mochi and the voice see it
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Box(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(Color(0x33000000)).padding(horizontal = Space.m, vertical = 10.dp)) {
                if (typed.isEmpty()) Text("Type an answer…", style = Type.small, color = c.muted)
                BasicTextField(typed, { typed = it }, textStyle = Type.small.copy(color = c.ink), cursorBrush = SolidColor(c.ink), maxLines = 3,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Type an answer" })
            }
            val thread = Call.thread
            if (typed.isNotBlank() && thread != null) Box(Modifier.size(40.dp).clip(CircleShape).background(app.mochi.phone.ui.AccentBrush)
                .clickable(role = Role.Button) {
                    val text = typed.trim(); typed = ""
                    io(scope, { Mochi.send(ctx, thread, text) }, { failed = "Didn't send: try again"; typed = text }) {}
                }.semantics { contentDescription = "Send" }, contentAlignment = Alignment.Center) {
                LineIcon(Icons2.Send, Color.White, 18.dp)
            }
        }
    }
}
