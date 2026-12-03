package app.mochi.phone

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
    drawRect(Brush.verticalGradient(listOf(Color(0xFF04050D), Color(0xFF0A0A1F), Color(0xFF07060F))))
    val w = size.width
    val h = size.height
    val k = if (Look.less) 0.5f else 1f
    fun neb(c: Color, x: Float, y: Float, r: Float) =
        drawRect(Brush.radialGradient(listOf(c.copy(alpha = c.alpha * k), Color.Transparent), Offset(x, y), r))
    neb(Color(0x2A5B3CC4), w * 0.85f, h * 0.22f, w * 1.1f)
    neb(Color(0x22204C9E), w * 0.10f, h * 0.70f, w * 1.0f)
    neb(Color(0x143A1F6B), w * 0.5f, h * 1.0f, w * 1.2f)
    for (s in stars) {
        val tw = if (Look.less) 1f else 0.7f + 0.3f * sin(t * 0.6f + s.ph)
        drawCircle(Color.White.copy(alpha = s.a * tw), s.r * density, Offset(s.x * w, s.y * h))
    }
}

// ---------------------------------------------------------------- Saturn

/**
 * Saturn drawn in code: a lit sphere with soft cloud bands and a shadow on its far side, thin rings in bands with a gap
 * between them (the ring in front crosses the planet and casts a shadow on it), a hair of atmosphere at the edge.
 * [state]: 0 phone off Tailscale (slate, dark), 1 on Tailscale but the server isn't answering (muted), 2 connected
 * (warm light, the rings shine and a bright arc travels round them).
 */
@Composable
private fun Saturn(state: Int, time: State<Float>, modifier: Modifier) {
    Canvas(modifier) {
        val t = time.value
        val w = size.width
        val cx = w / 2
        val cy = size.height / 2
        val ctr = Offset(cx, cy)
        val pr = w * 0.235f
        val on = state == 2
        if (state > 0) {
            val a = if (on) 0.30f else 0.10f
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFFC98A).copy(alpha = a), Color.Transparent), ctr, w * 0.62f), w * 0.62f, ctr)
        }
        val lightC = when (state) { 2 -> Color(0xFFF6E6C8); 1 -> Color(0xFFCBBFA8); else -> Color(0xFFB4BBD0) }
        val midC = when (state) { 2 -> Color(0xFFD7AE78); 1 -> Color(0xFF8F8068); else -> Color(0xFF666D86) }
        val darkC = when (state) { 2 -> Color(0xFF5A402E); 1 -> Color(0xFF3A3228); else -> Color(0xFF222636) }
        val ringC = when (state) { 2 -> Color(0xFFEAD5AB); 1 -> Color(0xFFB09C7C); else -> Color(0xFF8A90A6) }
        val ringK = when (state) { 2 -> 1f; 1 -> 0.6f; else -> 0.4f }
        val rw = w * 0.47f
        val rh = w * 0.115f
        // ring bands: how far out (share of the outer ring), line width, brightness; the gap sits at 0.9
        val bands = arrayOf(floatArrayOf(0.64f, 1.6f, 0.22f), floatArrayOf(0.70f, 2.4f, 0.50f), floatArrayOf(0.76f, 3.2f, 0.78f),
            floatArrayOf(0.82f, 3.2f, 0.70f), floatArrayOf(0.87f, 2.0f, 0.55f), floatArrayOf(0.945f, 2.6f, 0.55f), floatArrayOf(0.985f, 1.2f, 0.35f))
        val phase = (t * 120f) % 360f
        fun ring(front: Boolean) {
            val start = if (front) 0f else 180f
            for (bd in bands) {
                val sc = bd[0]
                val tl = Offset(cx - rw * sc, cy - rh * sc)
                val sz = Size(rw * 2 * sc, rh * 2 * sc)
                drawArc(ringC.copy(alpha = bd[2] * ringK), start, 180f, false, tl, sz, style = Stroke(width = bd[1] * density))
                if (on) for (i in 0 until 18) {
                    val a0 = start + i * 10f
                    val d = ((a0 - phase) % 360f + 360f) % 360f
                    val br = max(0f, 1f - d / 100f)
                    if (br > 0.03f) drawArc(Color(0xFFFFF4D8).copy(alpha = br * 0.9f * bd[2]), a0, 11f, false, tl, sz, style = Stroke(width = bd[1] * 1.3f * density))
                }
            }
        }
        rotate(-24f, ctr) {
            ring(false)
            // the sphere
            drawCircle(Brush.radialGradient(listOf(lightC, midC, darkC), Offset(cx - pr * 0.4f, cy - pr * 0.45f), pr * 1.9f), pr, ctr)
            val disc = Path().apply { addOval(androidx.compose.ui.geometry.Rect(ctr, pr)) }
            clipPath(disc) {
                // cloud bands: soft horizontal stripes in the plane of the rings
                val stripes = arrayOf(floatArrayOf(-0.72f, 0.16f, 0.16f), floatArrayOf(-0.48f, 0.12f, -0.10f), floatArrayOf(-0.30f, 0.20f, 0.14f),
                    floatArrayOf(-0.02f, 0.10f, -0.14f), floatArrayOf(0.18f, 0.22f, 0.12f), floatArrayOf(0.48f, 0.14f, -0.12f), floatArrayOf(0.70f, 0.18f, 0.10f))
                for (st in stripes) {
                    val y = cy + st[0] * pr
                    val hh = st[1] * pr
                    val tone = if (st[2] > 0) Color(0xFFFFF0D4).copy(alpha = st[2] * 0.6f) else Color(0xFF6B4A2C).copy(alpha = -st[2] * 1.2f)
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, tone, Color.Transparent), y - hh, y + hh), Offset(cx - pr, y - hh), Size(pr * 2, hh * 2))
                }
                // night side: dark toward the lower right
                drawRect(Brush.linearGradient(listOf(Color.Transparent, Color(0xCC05060D)), Offset(cx - pr * 0.2f, cy - pr * 0.6f), Offset(cx + pr * 1.1f, cy + pr * 0.9f)),
                    Offset(cx - pr, cy - pr), Size(pr * 2, pr * 2))
                // the shadow the front ring throws on the planet
                drawOval(Color(0x66000000), Offset(cx - rw * 0.8f, cy + pr * 0.18f - rh * 0.8f * 0.55f), Size(rw * 1.6f, rh * 1.6f * 0.55f), style = Stroke(width = 2.2f * density))
            }
            // a hair of atmosphere at the edge
            drawCircle(Brush.radialGradient(listOf(Color.Transparent, lightC.copy(alpha = if (on) 0.35f else 0.18f)), ctr, pr * 1.0f), pr, ctr)
            drawCircle(lightC.copy(alpha = 0.35f * ringK), pr, ctr, style = Stroke(width = 0.8f * density))
            ring(true)
        }
    }
}

private class Mote(val rx: Float, val ry: Float, val sp: Float, val ph: Float, val r: Float)

private val motes: List<Mote> by lazy {
    val rnd = Random(3)
    List(60) { Mote(0.28f + rnd.nextFloat() * 0.62f, 0.2f + rnd.nextFloat() * 0.7f, (0.04f + rnd.nextFloat() * 0.1f) * (if (rnd.nextBoolean()) 1 else -1),
        rnd.nextFloat() * 6.28f, 0.6f + rnd.nextFloat() * 1.3f) }
}

private fun bez(a: Offset, c: Offset, b: Offset, f: Float): Offset {
    val g = 1 - f
    return Offset(g * g * a.x + 2 * g * f * c.x + f * f * b.x, g * g * a.y + 2 * g * f * c.y + f * f * b.y)
}

/** Where the agent lights sit: around the figure, drifting slowly. */
private fun nodeAt(i: Int, n: Int, t: Float, w: Float, h: Float): Offset {
    val outer = n > 6 && i % 2 == 1
    val ang = 2 * PI.toFloat() * i / max(1, n) - PI.toFloat() / 2f + t * 0.025f * (if (outer) -1 else 1)
    val rx = w * (if (outer) 0.42f else 0.36f)
    val ry = h * (if (outer) 0.40f else 0.32f)
    return Offset(w / 2 + cos(ang) * rx, h * 0.5f + sin(ang) * ry)
}

/** 0 idle, 1 listening, 2 talking, 3 muted / resting. */
@Composable
private fun Scene(team: List<Agents.Agent>, now: Long, connected: Boolean, mode: Int, mochiWorking: Boolean,
                  time: State<Float>, onAgent: (Agents.Agent) -> Unit, onMochi: () -> Unit, modifier: Modifier) {
    val glowTarget = when {
        !connected -> 0.16f
        mode == 3 -> 0.5f
        else -> 1f
    }
    val glow by animateFloatAsState(glowTarget, tween(1200), label = "glow")
    val dim by animateFloatAsState(if (connected) 1f else 0.35f, tween(1200), label = "dim")
    val label = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    val busy = team.map { Agents.working(it.name, now) }
    Canvas(modifier.pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ ->
            FigureState.dragYaw += pan.x * 0.008f
            FigureState.zoom = (FigureState.zoom * zoom).coerceIn(1f, 4.5f)
            FigureState.touchedAt = System.currentTimeMillis()
        }
    }.pointerInput(team, connected) {
        detectTapGestures { p ->
            val t = time.value
            val d = density
            var hit: Agents.Agent? = null
            var bestD = 30f * d
            team.forEachIndexed { i, a ->
                val o = nodeAt(i, team.size, t, size.width.toFloat(), size.height.toFloat())
                val dd = (o - p).getDistance()
                if (dd < bestD) { bestD = dd; hit = a }
            }
            val onFigure = kotlin.math.abs(p.x - size.width / 2f) < size.width * 0.32f && kotlin.math.abs(p.y - size.height / 2f) < size.height * 0.34f
            when {
                hit != null -> onAgent(hit!!)
                onFigure -> onMochi()
            }
        }
    }) {
        val t = time.value
        val w = size.width
        val h = size.height
        val d = this.density
        val fig = h * 0.58f
        val cx = w / 2
        val top = h * 0.5f - fig / 2

        // motes: little lights drifting around
        val count = min(60, 14 + team.size * 4)
        for (i in 0 until count) {
            val m = motes[i]
            val a = t * m.sp + m.ph
            val p = Offset(cx + cos(a) * m.rx * w * 0.5f, h * 0.5f + sin(a * 1.3f) * m.ry * h * 0.5f)
            drawCircle(Color(0xFFBFD8FF).copy(alpha = (0.18f + 0.22f * (0.5f + 0.5f * sin(t * 0.8f + m.ph))) * dim), m.r * d, p)
        }

        // links: faint always, lit and flowing while an agent works
        val pos = team.indices.map { nodeAt(it, team.size, t, w, h) }
        val core = Offset(cx, h * 0.5f + (0.27f - FigureState.focus()) * fig * FigureState.zoom)
        team.forEachIndexed { i, a ->
            val o = pos[i]
            val mid = Offset((o.x + core.x) / 2f + (o.y - core.y) * 0.12f, (o.y + core.y) / 2f - (o.x - core.x) * 0.12f)
            val path = Path().apply { moveTo(o.x, o.y); quadraticTo(mid.x, mid.y, core.x, core.y) }
            val on = connected && busy[i]
            drawPath(path, a.color.copy(alpha = if (on) 0.55f else 0.10f * dim), style = Stroke(width = (if (on) 1.8f else 1f) * d))
            if (on) for (k in 0 until 3) {
                val f = (t * 0.5f + k / 3f) % 1f
                val q = bez(o, mid, core, f)
                drawCircle(a.color.copy(alpha = 0.28f), 6f * d, q)
                drawCircle(Color.White.copy(alpha = 0.9f), 2.2f * d, q)
            }
        }
        // agents talking to each other: a lit link between two working agents
        for (i in team.indices) for (j in i + 1 until team.size) {
            val both = connected && busy[i] && busy[j]
            if (!both && j != i + 1) continue
            val a = pos[i]
            val c = pos[j]
            drawLine(if (both) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.04f * dim), a, c, strokeWidth = (if (both) 1.4f else 0.8f) * d)
            if (both) for (k in 0 until 2) {
                val f = (t * 0.6f + k / 2f) % 1f
                drawCircle(Color.White.copy(alpha = 0.9f), 2f * d, Offset(a.x + (c.x - a.x) * f, a.y + (c.y - a.y) * f))
            }
        }

        // listening / talking: a ring that spreads from the chest
        if (connected && mode in 1..2) for (k in 0 until (if (mode == 2) 2 else 1)) {
            val f = (t * (if (mode == 2) 0.55f else 0.3f) + k * 0.5f) % 1f
            drawCircle(Color(0xFF9CD2FF).copy(alpha = (1f - f) * 0.30f), fig * FigureState.zoom * (0.05f + 0.32f * f), core,
                style = Stroke(width = 1.5f * d))
        }

        // the agents: glowing lights with their names
        label.textSize = 11f * d
        team.forEachIndexed { i, a ->
            val o = pos[i]
            val on = connected && busy[i]
            val pulse = 0.5f + 0.5f * sin(t * 3f + i)
            drawCircle(Brush.radialGradient(listOf(a.color.copy(alpha = (if (on) 0.5f else 0.16f) * dim), Color.Transparent), o, 26f * d), 26f * d, o)
            drawCircle(a.color.copy(alpha = (if (on) 1f else 0.7f) * dim), (if (on) 6.5f + 1.5f * pulse else 5f) * d, o)
            drawCircle(Color.White.copy(alpha = (if (on) 0.9f else 0.45f) * dim), 2.4f * d, o)
            if (on) drawCircle(a.color.copy(alpha = (1f - pulse) * 0.5f), (8f + 12f * pulse) * d, o, style = Stroke(width = 1.2f * d))
            label.color = Color.White.copy(alpha = (if (on) 0.95f else 0.6f) * dim).toArgb()
            drawIntoCanvas { it.nativeCanvas.drawText(a.display, o.x, o.y + 22f * d, label) }
        }
    }
}

private fun Color.toArgb(): Int = android.graphics.Color.argb((alpha * 255).toInt().coerceIn(0, 255), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

// ---------------------------------------------------------------- the screen

@Composable
internal fun CosmosScreen(go: (String) -> Unit) {
    val ctx = LocalContext.current
    CompositionLocalProvider(LocalMochi provides DarkColors) { CosmosBody(go, ctx) }
}

private enum class Sheet { None, Server, Mochi, Agent }

@Composable
private fun CosmosBody(go: (String) -> Unit, ctx: android.content.Context) {
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    val time = remember { mutableFloatStateOf(0f) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tail by remember { mutableStateOf<String?>(null) }
    var ringUp by remember { mutableStateOf(RingService.connected) }
    var onCall by remember { mutableStateOf(Call.active) }
    var muted by remember { mutableStateOf(false) }
    var talking by remember { mutableStateOf(false) }
    var resting by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var team by remember { mutableStateOf(Agents.cached(ctx)) }
    var needs by remember { mutableIntStateOf(0) }
    var update by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(Sheet.None) }
    var picked by remember { mutableStateOf<Agents.Agent?>(null) }
    var tokens by remember { mutableStateOf<Map<String, Doing.Tokens>>(emptyMap()) }
    // the server's answer: only asked for while the Saturn sheet is open
    var probing by remember { mutableStateOf(false) }
    var probeMs by remember { mutableLongStateOf(-1L) }
    var probeFailed by remember { mutableStateOf(false) }
    val configured = Mochi.configured(ctx)

    // the sky's clock (30 frames a second at most), only while the screen is showing
    WhileVisible {
        var last = 0L
        while (true) androidx.compose.runtime.withFrameMillis { ms -> last = ms; time.floatValue = ms / 1000f }
    }
    // the phone's own state: local looks, no network
    WhileVisible {
        while (true) {
            now = System.currentTimeMillis()
            tail = tailnetIp(); ringUp = RingService.connected
            onCall = Call.active; muted = Call.muted || Call.frozen; talking = Call.talking(); resting = Call.resting; status = Call.status
            delay(if (Call.active) 300 else 1_500)
        }
    }
    // what the home needs once per visit (and what needs December once a minute while connected)
    WhileVisible(configured) {
        if (!configured) return@WhileVisible
        io(this, { Doing.backfill(ctx) }) {}
        io(this, { Agents.load(ctx) }) { team = it }
        io(this, { Updater.available(ctx) }) { update = it != null }
        while (true) {
            if (RingService.connected) io(this, { Mochi.approvals(ctx).size }) { needs = it }
            delay(60_000)
        }
    }

    val connected = ringUp
    val saturn = if (connected) 2 else if (tail != null) 1 else 0
    val mochiWorking = connected && Doing.busy(now)
    val mode = when { !onCall -> 0; muted || resting -> 3; talking -> 2; else -> 1 }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) ctx.startForegroundService(Intent(ctx, CallService::class.java))
    }
    fun talk() {
        if (!configured || Call.active) return
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            ctx.startForegroundService(Intent(ctx, CallService::class.java))
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun openServer() {
        sheet = Sheet.Server; probeFailed = false; probeMs = -1
        if (tail == null && !connected) return // the phone isn't on Tailscale: nothing to ask
        probing = true
        io(scope, { val t0 = System.nanoTime(); ServerStatus.load(ctx); (System.nanoTime() - t0) / 1_000_000 },
            { probing = false; probeFailed = true }) { probing = false; probeMs = it }
    }
    fun openAgent(a: Agents.Agent) {
        picked = a; sheet = Sheet.Agent
        io(scope, { Doing.today(ctx) }) { tokens = it }
    }

    // what the 3D figure shows follows what Mochi is doing
    SideEffect {
        FigureState.energy = when { !connected -> 0.3f; mode == 2 -> 1.6f; mochiWorking -> 1.2f; mode == 1 -> 0.8f; mode == 3 -> 0.4f; else -> 0.5f }
        FigureState.glow = if (!connected) 0.15f else if (mode == 3) 0.5f else 1f
        FigureState.lite = Look.less
    }

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) { sky(0f) } // only seen if the phone can't do 3D
        FigureGL(Modifier.fillMaxSize())
        Scene(team, now, connected, mode, mochiWorking, time, onAgent = ::openAgent, onMochi = { sheet = Sheet.Mochi },
            modifier = Modifier.fillMaxSize().systemBarsPadding().padding(top = 64.dp, bottom = 120.dp).onGloballyPositioned {
                val r = it.boundsInRoot(); FigureState.cx = r.center.x; FigureState.cy = r.center.y; FigureState.fig = r.height * 0.58f
            })

        // top: Saturn, and on the right what needs you + settings
        Row(Modifier.fillMaxWidth().systemBarsPadding().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(60.dp).clip(CircleShape).clickable(role = Role.Button) { openServer() }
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
            Box(Modifier.size(44.dp).clip(CircleShape).background(c.field).border(1.dp, c.line, CircleShape)
                .clickable(role = Role.Button) { go("settings") }.semantics { contentDescription = "You and settings" },
                contentAlignment = Alignment.Center) { Text("D", style = Type.title, color = c.ink) }
        }

        // words: the greeting, or what is being said on the call
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 124.dp, start = Space.xl, end = Space.xl).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (!onCall) {
                Text(if (!configured) "Set up Mochi in Settings" else greeting(), style = Type.title, color = c.ink.copy(alpha = 0.85f), textAlign = TextAlign.Center)
                if (configured) Text(if (connected) "Tap the mic to talk" else "Not connected", style = Type.small, color = c.muted)
            } else {
                val lines = Call.said.filter { it.role != "system" && it.text.isNotBlank() }.takeLast(2)
                lines.forEach { l ->
                    Text(l.text, style = Type.body, color = if (l.role == "user") c.muted else c.ink, textAlign = TextAlign.Center,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Text(status, style = Type.small, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        // bottom: the mic; on a call, Mute and End
        Glass(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(horizontal = Space.l, vertical = Space.s).fillMaxWidth(),
            shape = RoundedCornerShape(36.dp), padding = 8.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                if (!onCall) {
                    BarItem("Today", Icons2.Home, c.field, c.ink) { go("today") }
                    Box(Modifier.size(64.dp).clip(CircleShape).background(c.coral).clickable(role = Role.Button) { talk() }
                        .semantics { contentDescription = "Talk to Mochi" }, contentAlignment = Alignment.Center) {
                        LineIcon(Icons2.Mic, Color.White, 28.dp)
                    }
                    BarItem("Maps", Icons2.Map, c.field, c.ink) { go("maps") }
                } else {
                    BarItem(if (muted) "Unmute" else "Mute", if (muted) Icons2.MicOff else Icons2.Mic,
                        if (muted) c.danger else c.field, if (muted) Color.White else c.ink) {
                        if (Call.frozen) Call.unfreeze() else Call.muted = !Call.muted
                    }
                    BarItem("End", Icons2.HangUp, c.danger, Color.White) { Call.end() }
                }
            }
        }

        // sheets
        if (sheet != Sheet.None) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null) { sheet = Sheet.None })
            when (sheet) {
                Sheet.Server -> Box(Modifier.align(Alignment.TopStart).systemBarsPadding().padding(top = 68.dp, start = Space.l, end = Space.l)) {
                    ServerSheet(tail, connected, probing, probeMs, probeFailed, ::openServer) { sheet = Sheet.None }
                }
                Sheet.Mochi -> Box(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 104.dp, start = Space.l, end = Space.l)) {
                    MochiSheet(now, connected, go) { sheet = Sheet.None }
                }
                Sheet.Agent -> picked?.let { a ->
                    Box(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 104.dp, start = Space.l, end = Space.l)) {
                        AgentSheet(a, now, tokens[a.name], connected) { sheet = Sheet.None }
                    }
                }
                else -> {}
            }
        }
    }
}

@Composable
private fun BarItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, bg: Color, tint: Color, onClick: () -> Unit) {
    val c = LocalMochi.current
    Column(Modifier.clip(RoundedCornerShape(28.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.l, vertical = 4.dp),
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
private fun ServerSheet(tail: String?, connected: Boolean, probing: Boolean, ms: Long, failed: Boolean, again: () -> Unit, close: () -> Unit) {
    val c = LocalMochi.current
    val ctx = LocalContext.current
    Glass(Modifier.fillMaxWidth(), spacing = Space.s) {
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
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (tail != null || connected) Pill("Check again", false, Modifier.weight(1f)) { again() }
            Pill("Close", true, Modifier.weight(1f)) { close() }
        }
    }
}

@Composable
private fun StepList(steps: List<Doing.StepView>, now: Long) {
    val c = LocalMochi.current
    steps.forEach { s ->
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("•", style = Type.small, color = c.muted)
            Text(s.step.text, style = Type.small, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(DateUtils.getRelativeTimeSpanString(s.step.at, now, DateUtils.SECOND_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString(),
                style = Type.small, color = c.muted)
        }
    }
}

@Composable
private fun MochiSheet(now: Long, connected: Boolean, go: (String) -> Unit, close: () -> Unit) {
    val c = LocalMochi.current
    val work = if (connected) liveWork(now) else null
    val last = Doing.tasks().lastOrNull()
    Glass(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            StateDot(when { !connected -> Phase.Off; work?.stuck == true -> Phase.Stuck; work != null -> Phase.Live; else -> Phase.Wait })
            Text("Mochi", style = Type.title, color = c.ink, modifier = Modifier.weight(1f))
            Text(when { !connected -> "not connected"; work?.stuck == true -> "quiet for ${secs(work.quietMs)}"; work != null -> "working"; else -> "ready" },
                style = Type.small.copy(fontWeight = Type.strong), color = c.muted)
        }
        if (work != null) {
            Text(work.ask, style = Type.body, color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
            work.current?.let { Text("Now: $it", style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        } else Text(if (connected) "Nothing in progress." else "Mochi's server isn't reachable. Tap Saturn to see why.", style = Type.body, color = c.muted)
        if (last != null && last.steps.isNotEmpty()) {
            Text("LATEST STEPS", style = Type.small.copy(fontWeight = Type.strong), color = c.muted)
            StepList(last.steps.takeLast(4), now)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Pill("Open work map", false, Modifier.weight(1f)) { close(); go("maps:work") }
            Pill("Close", true, Modifier.weight(1f)) { close() }
        }
    }
}

@Composable
private fun AgentSheet(a: Agents.Agent, now: Long, tokens: Doing.Tokens?, connected: Boolean, close: () -> Unit) {
    val c = LocalMochi.current
    val ctx = LocalContext.current
    val on = connected && Agents.working(a.name, now)
    val latest = Agents.latest(a.name)
    val job = Agents.tasks(a.name).lastOrNull()
    Glass(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(a.color))
            Text(a.display, style = Type.title, color = c.ink)
            Text(a.role, style = Type.small, color = c.muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            StateDot(if (on) Phase.Live else Phase.Wait, 18.dp)
            Text(if (on) "working" else "resting", style = Type.small.copy(fontWeight = Type.strong), color = c.muted)
        }
        Text(when {
            on && latest != null -> latest.text
            latest != null -> "Last: ${latest.text}"
            else -> "No work yet today."
        }, style = Type.body, color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
        job?.task?.text?.takeIf { it.isNotBlank() }?.let { Text("Job: $it", style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        if (job != null && job.steps.isNotEmpty()) StepList(job.steps.takeLast(4), now)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (a.model.isNotBlank()) Chip(a.model, c.blueBg, c.blueInk)
            tokens?.takeIf { it.total > 0 }?.let { Chip("${Doing.fmt(it.total)} tokens today", c.violetBg, c.violetInk) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Pill("Open ${a.display}", false, Modifier.weight(1f)) { close(); AgentsActivity.open(ctx, a.name) }
            Pill("Close", true, Modifier.weight(1f)) { close() }
        }
    }
}
