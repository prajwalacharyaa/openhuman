package app.mochi.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.FloatingNav
import app.mochi.phone.ui.Field
import app.mochi.phone.ui.Glass
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Phase
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.RoundButton
import app.mochi.phone.ui.SectionLabel
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.StateDot
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.WhileVisible
import app.mochi.phone.ui.color
import app.mochi.phone.ui.io
import app.mochi.phone.ui.wallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Maps (2026-12-03): Mochi's work, memory, helpers and server as maps December can pan, zoom and tap, each node with
 * its state in words, and every map also as a list. Work = the request Mochi is on, step by step (finished steps
 * fold into one, a slider replays it, a stuck step is red). Memory = what Mochi remembers around a topic. Agents =
 * Mochi and its helpers, and the jobs on a schedule. Server = what runs, and what sleeps until it is opened. Projects
 * = the code maps that were here before. Everything shown is data the server really reported; a thing it didn't
 * report isn't drawn.
 */

/** The topic the Memory map is centred on (the command bar sets it before opening Maps > Memory). */
internal object MapsState {
    var topic by mutableStateOf("")
}

/** What the server says runs and ran (mochi-ring GET /stats, from mochi-status-write): read every 15 s on this screen. */
internal object ServerStatus {
    class Service(val name: String, val state: String, val onDemand: Boolean, val memMb: Int)
    class Job(val name: String, val owner: String, val state: String, val last: Long, val next: Long)

    var ram by mutableIntStateOf(-1)
    var disk by mutableIntStateOf(-1)
    var freeGb by mutableStateOf(0.0)
    var services by mutableStateOf<List<Service>>(emptyList())
    var jobs by mutableStateOf<List<Job>>(emptyList())
    var at by mutableLongStateOf(0L)

    /** Blocking. */
    fun load(c: Context) {
        val o = Doing.get(c, "/stats")
        if (!o.has("ram")) return
        val sv = o.optJSONArray("services")
        val jb = o.optJSONArray("jobs")
        ram = o.optInt("ram", -1)
        disk = o.optInt("disk", -1)
        freeGb = o.optDouble("disk_free_gb", 0.0)
        services = if (sv == null) emptyList() else (0 until sv.length()).mapNotNull { sv.optJSONObject(it) }.map {
            Service(it.optString("name"), it.optString("state"), it.optBoolean("on_demand"), it.optInt("mem_mb"))
        }
        jobs = if (jb == null) emptyList() else (0 until jb.length()).mapNotNull { jb.optJSONObject(it) }.map {
            Job(it.optString("name"), it.optString("owner"), it.optString("state"), it.optLong("last"), it.optLong("next"))
        }
        at = System.currentTimeMillis()
    }
}

private val TABS = listOf("work" to "Work", "memory" to "Memory", "agents" to "Agents", "server" to "Server", "projects" to "Projects")

@Composable
internal fun MapsHub(view: String, go: (String) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var asList by remember { mutableStateOf(false) }
    var team by remember { mutableStateOf(Agents.cached(ctx)) }
    WhileVisible { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
    WhileVisible {
        while (true) {
            io(scope, { ServerStatus.load(ctx) }) {}
            io(scope, { Agents.load(ctx) }) { team = it }
            io(scope, { Doing.backfill(ctx) }) {}
            delay(15_000)
        }
    }
    Box(Modifier.fillMaxSize().wallpaper(c)) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = Space.l).padding(bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                RoundButton(Icons2.Back, "Back", c.field, c.ink, 44.dp, onBack)
                Text("Maps", style = Type.display, color = c.ink, modifier = Modifier.weight(1f))
                if (view != "projects") Text(if (asList) "Show map" else "Show as list", style = Type.small.copy(fontWeight = Type.strong),
                    color = c.ink, modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) { asList = !asList }
                        .heightIn(min = 44.dp).padding(horizontal = Space.m, vertical = 12.dp))
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                for ((key, label) in TABS) Pill(label, view == key, height = 40.dp, tab = true) { go("maps:$key") }
            }
            if (!RingService.connected) {
                Glass(tint = c.stuck.copy(alpha = 0.16f), padding = Space.m) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        StateDot(Phase.Stuck)
                        Text("Not connected: is Tailscale on? Showing what I last saw" +
                            (if (ServerStatus.at > 0) " (${DateUtils.getRelativeTimeSpanString(ServerStatus.at)})" else "") + ".",
                            style = Type.small, color = c.ink)
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (view) {
                    "memory" -> MemoryView(asList)
                    "agents" -> AgentsView(asList, team, now)
                    "server" -> ServerView(asList, now)
                    "projects" -> ProjectsView()
                    else -> WorkView(asList, now)
                }
            }
        }
        FloatingNav("maps", go = go, talk = { HomeTalk.pending = true; go("home") },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(horizontal = Space.xl, vertical = Space.m).fillMaxWidth())
    }
}

@Composable
private fun EmptyGlass(text: String) {
    val c = LocalMochi.current
    Glass(Modifier.fillMaxWidth()) { Text(text, style = Type.body, color = c.muted) }
}

private fun laneLabel(e: Doing.Event): String = when (e.lane) {
    "voice" -> "Voice"
    "brain" -> "Claude"
    "memory" -> "Memory"
    "web" -> "Web"
    "server" -> "Server"
    "phone" -> "Phone"
    "github" -> "GitHub"
    "live" -> "Live"
    else -> e.who.removePrefix("Helper: ").ifBlank { "Mochi" }
}

private fun laneX(lane: String) = when (lane) {
    "voice", "phone" -> 125f
    "brain", "helper" -> 180f
    else -> 235f
}

// ---------------------------------------------------------------------------------------------------------- Work

@Composable
private fun WorkView(asList: Boolean, now: Long) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    val tasks = Doing.tasks()
    var picked by remember { mutableStateOf<String?>(null) }
    var folded by remember { mutableStateOf(true) }
    var upTo by remember { mutableIntStateOf(Int.MAX_VALUE) }
    var selected by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<Doing.StepView?>(null) }
    fun tid(t: Doing.TaskView) = t.task?.id ?: t.steps.firstOrNull()?.step?.task ?: ""
    val t = tasks.firstOrNull { tid(it) == picked } ?: tasks.firstOrNull()
    if (t == null) {
        EmptyGlass("Nothing has run yet. When Mochi works on something it shows up here, step by step.")
        return
    }
    val steps = t.steps
    val upToV = minOf(upTo, steps.size)
    val replaying = upTo < steps.size
    val shown = steps.take(upToV)
    val liveNow = !t.finished && !replaying
    val stuck = liveNow && now - t.at > STUCK_MS
    val foldN = if (folded && shown.size > 3) shown.size - 2 else 0
    val visible = shown.drop(foldN)
    val ask = t.task?.text?.takeIf { it.isNotBlank() } ?: "Mochi at work"
    val thread = t.task?.thread?.takeIf { it.isNotBlank() }
    val nodes = ArrayList<GNode>()
    val edges = ArrayList<GEdge>()
    var row = 0
    fun nextY(): Float { val v = 48f + row * 92f; row++; return v }
    nodes += GNode("ask", "You asked", ask.take(80), 180f, nextY(), Phase.Done, detail = ask)
    var prev = "ask"
    if (foldN > 0) {
        nodes += GNode("fold", "$foldN steps done", "finished fine", 180f, nextY(), Phase.Done,
            actions = listOf(GAct("Unfold", true) { folded = false }))
        edges += GEdge(prev, "fold")
        prev = "fold"
    }
    visible.forEachIndexed { i, sv ->
        val e = sv.step
        val isLast = foldN + i == shown.size - 1
        val phase = if (isLast && (liveNow || replaying)) (if (stuck) Phase.Stuck else Phase.Live) else Phase.Done
        val acts = ArrayList<GAct>()
        acts += GAct("Details", true) { opened = sv }
        if (isLast && liveNow && thread != null) acts += GAct("Stop") { io(scope, { Mochi.cancel(ctx, thread) }) {} }
        val id = "s${e.id}"
        nodes += GNode(id, laneLabel(e), e.text.take(70), laneX(e.lane), nextY(), phase, w = 210f,
            detail = (listOf(e.detail).filter { it.isNotBlank() && it != e.text } + sv.lines.takeLast(3).map { "› " + it.text }).joinToString("\n"),
            actions = acts.take(2))
        edges += GEdge(prev, id, live = phase == Phase.Live || phase == Phase.Stuck)
        prev = id
    }
    val answered = t.finished && !replaying
    nodes += GNode("answer", if (answered) "Answered" else "Answer", if (answered) "told you" else "comes when the work finishes",
        180f, nextY(), if (answered) Phase.Done else Phase.Wait)
    edges += GEdge(prev, "answer", dashed = !answered)
    val contentH = 48f + row * 92f

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            tasks.take(6).forEach { tk ->
                val id = tid(tk)
                Pill((tk.task?.text ?: "Mochi at work").take(18), id == tid(t), height = 36.dp, tab = true) {
                    picked = id; upTo = Int.MAX_VALUE; selected = null
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(when {
                replaying -> "Replay: step $upToV of ${steps.size}"
                stuck -> "Stuck: nothing new for ${secs(now - t.at)}"
                liveNow -> "Live · ${secs(now - (t.task?.at ?: t.at))}"
                else -> "Finished"
            }, style = Type.small.copy(fontWeight = Type.strong), color = if (stuck) c.stuck else c.ink, modifier = Modifier.weight(1f))
            Pill(if (folded) "Show every step" else "Fold finished steps", false, height = 36.dp) { folded = !folded }
        }
        if (steps.size > 1) Slider(value = upToV.toFloat(), valueRange = 0f..steps.size.toFloat(), steps = steps.size - 1,
            onValueChange = { v -> val r = v.roundToInt(); upTo = if (r >= steps.size) Int.MAX_VALUE else r },
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (asList) Column(Modifier.verticalScroll(rememberScrollState())) { GraphList(nodes, selected, { selected = it }) }
            else GraphCanvas(nodes, edges, selected, { selected = it }, 360f, contentH, Modifier.fillMaxSize())
        }
        NodePanel(nodes.firstOrNull { it.id == selected }, "Tap a step to see what happened. Drag the slider to replay it.")
    }
    opened?.let { StepSheet(it) { opened = null } }
}

// -------------------------------------------------------------------------------------------------------- Memory

@Composable
private fun MemoryView(asList: Boolean) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(MapsState.topic) }
    var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(query) {
        delay(if (query.isEmpty()) 0 else 450)
        loading = true
        val r = withContext(Dispatchers.IO) { runCatching { Mochi.memories(ctx, query.trim(), listOf("learning")) } }
        loading = false
        r.onSuccess { items = it.items.take(10); error = "" }.onFailure { error = "Can't reach memory: ${Room.friendly(it)}" }
    }
    val pos = fan(items.size, top = 150f)
    val nodes = ArrayList<GNode>()
    val edges = ArrayList<GEdge>()
    nodes += GNode("hub", if (query.isBlank()) "Newest" else query.trim().take(20),
        if (loading) "searching…" else "${items.size} memories", 180f, 66f, if (loading) Phase.Live else Phase.Done, big = true, w = 200f,
        detail = if (query.isBlank()) "What Mochi learned most recently." else "What Mochi remembers about this.")
    items.forEachIndexed { i, m ->
        val text = m.optString("text").replace('\n', ' ').trim()
        val kind = m.optString("kind").ifBlank { "memory" }
        val at = m.optJSONObject("meta")?.optString("observed_at").orEmpty()
        val id = "m$i"
        nodes += GNode(id, text.take(28).ifBlank { kind }, listOf(kind, ago(at)).filter { it.isNotBlank() }.joinToString(" · "),
            pos[i].first, pos[i].second, Phase.Done, w = 150f, detail = text.take(600),
            actions = listOf(GAct("Forget") { forgetting = m }, GAct("Around this", true) { query = text.take(40); selected = null }))
        edges += GEdge("hub", id)
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Field(query, { query = it; selected = null }, "Search what Mochi remembers", Modifier.fillMaxWidth(), singleLine = true)
        if (error.isNotEmpty()) Text(error, style = Type.small, color = c.danger)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!loading && items.isEmpty() && error.isEmpty()) EmptyGlass("Nothing remembered about this.")
            else if (asList) Column(Modifier.verticalScroll(rememberScrollState())) { GraphList(nodes, selected, { selected = it }) }
            else GraphCanvas(nodes, edges, selected, { selected = it }, 360f, fanHeight(items.size, 150f), Modifier.fillMaxSize())
        }
        NodePanel(nodes.firstOrNull { it.id == selected }, "Tap a memory to read it. “Around this” re-centres the map on it.")
    }
    forgetting?.let { m ->
        AlertDialog(onDismissRequest = { forgetting = null }, title = { Text("Forget this?") },
            text = { Text(m.optString("text").take(240)) },
            confirmButton = {
                TextButton({
                    val gone = m.optString("id")
                    forgetting = null
                    io(scope, { Mochi.forget(ctx, listOf(gone)) }, { error = "Couldn't forget: ${Room.friendly(it)}" }) {
                        items = items.filter { x -> x.optString("id") != gone }; selected = null
                    }
                }) { Text("Forget") }
            },
            dismissButton = { TextButton({ forgetting = null }) { Text("Cancel") } })
    }
}

// --------------------------------------------------------------------------------------------------------- Agents

private fun jobPhase(j: ServerStatus.Job) = when (j.state) {
    "ok" -> Phase.Done
    "failed" -> Phase.Stuck
    "running" -> Phase.Live
    else -> Phase.Wait
}

@Composable
private fun JobsCard(jobs: List<ServerStatus.Job>, now: Long) {
    val c = LocalMochi.current
    if (jobs.isEmpty()) {
        EmptyGlass("The server hasn't said what runs on a schedule yet (is Tailscale on?).")
        return
    }
    Glass(Modifier.fillMaxWidth(), padding = Space.s, spacing = 0.dp) {
        jobs.sortedBy { if (it.next > 0) it.next else Long.MAX_VALUE }.forEach { j ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.s),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                StateDot(jobPhase(j))
                Column(Modifier.weight(1f)) {
                    Text(j.name, style = Type.body.copy(fontWeight = Type.strong), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(j.owner + " · " + when {
                        j.state == "failed" -> "failed last time"
                        j.last > 0 -> "ran " + DateUtils.getRelativeTimeSpanString(j.last * 1000, now, DateUtils.MINUTE_IN_MILLIS)
                        else -> "not run yet"
                    }, style = Type.small, color = if (j.state == "failed") c.stuck else c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (j.next > 0) Text(DateUtils.getRelativeTimeSpanString(j.next * 1000, now, DateUtils.MINUTE_IN_MILLIS).toString(),
                    style = Type.small, color = c.muted)
            }
        }
    }
}

@Composable
private fun AgentsView(asList: Boolean, team: List<Agents.Agent>, now: Long) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    var selected by remember { mutableStateOf<String?>(null) }
    val mochiBusy = Doing.busy(now)
    val nodes = ArrayList<GNode>()
    val edges = ArrayList<GEdge>()
    nodes += GNode("mochi", "Mochi", if (mochiBusy) "working" else "routes the work", 180f, 175f,
        if (mochiBusy) Phase.Live else Phase.Done, big = true, w = 170f,
        detail = "Takes what you ask, does it, or hands it to the right helper.",
        actions = listOf(GAct("Open a chat", true) { MainActivity.openChat(ctx) }))
    team.forEachIndexed { i, a ->
        val ang = -PI / 2 + i * 2 * PI / maxOf(team.size, 1)
        val x = (180 + 112 * cos(ang)).toFloat()
        val y = (175 + 125 * sin(ang)).toFloat()
        val working = Agents.working(a.name, now)
        val last = Agents.latest(a.name)?.text
        val id = "a${a.name}"
        nodes += GNode(id, a.display, if (working) (last ?: "working") else a.role.ifBlank { "resting" }, x, y,
            if (working) Phase.Live else Phase.Off, w = 125f,
            detail = a.description.ifBlank { a.role }, actions = listOf(GAct("Open", true) { AgentsActivity.open(ctx, a.name) }))
        edges += GEdge("mochi", id, live = working, dashed = !working)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        if (asList) GraphList(nodes, selected, { selected = it })
        else Box(Modifier.fillMaxWidth().height(350.dp)) {
            GraphCanvas(nodes, edges, selected, { selected = it }, 360f, 350f, Modifier.fillMaxSize())
        }
        NodePanel(nodes.firstOrNull { it.id == selected }, "Tap a helper to see what it is doing.")
        SectionLabel("On a schedule")
        JobsCard(ServerStatus.jobs.filter { it.owner != "Server" }, now)
        Spacer(Modifier.height(Space.l))
    }
}

// --------------------------------------------------------------------------------------------------------- Server

@Composable
private fun ServerView(asList: Boolean, now: Long) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    var selected by remember { mutableStateOf<String?>(null) }
    val svc = ServerStatus.services
    val nodes = ArrayList<GNode>()
    val edges = ArrayList<GEdge>()
    val pos = fan(svc.size, top = 150f)
    nodes += GNode("hub", "Tailscale only", "nothing here is on the internet", 180f, 62f, Phase.Done, big = true, w = 230f,
        detail = "Everything reaches this server through your Tailscale network, and nothing else.")
    svc.forEachIndexed { i, s ->
        val on = s.state == "active"
        val phase = when {
            on && s.onDemand -> Phase.Live
            on -> Phase.Done
            s.onDemand -> Phase.Off
            else -> Phase.Stuck
        }
        val url = when (s.name) {
            "VS Code" -> "https://${Mochi.host(ctx)}:8455"
            "Live preview" -> "https://${Mochi.host(ctx)}:8450"
            else -> null
        }
        val acts = if (url != null) listOf(GAct("Open", true) { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) else emptyList()
        val id = "s$i"
        nodes += GNode(id, s.name, when {
            on -> if (s.memMb > 0) "${s.memMb} MB" else "on"
            s.onDemand -> "asleep · 0 MB"
            else -> s.state
        }, pos[i].first, pos[i].second, phase, w = 150f,
            detail = if (s.onDemand) "Starts when you open it and stops by itself: it uses no memory until then." else "",
            actions = acts)
        edges += GEdge("hub", id, dashed = s.onDemand && !on)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Glass(Modifier.fillMaxWidth(), padding = Space.m) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                Metric("Memory", if (ServerStatus.ram >= 0) "${ServerStatus.ram}% used" else "–", Modifier.weight(1f))
                Metric("Storage", if (ServerStatus.disk >= 0) "${ServerStatus.disk}% · ${ServerStatus.freeGb.roundToInt()} GB free" else "–", Modifier.weight(1.3f))
                Metric("SSH", "${Mochi.lastLogins.size} in", Modifier.weight(0.8f))
            }
        }
        if (svc.isEmpty()) EmptyGlass("The server hasn't reported what runs yet (is Tailscale on?).")
        else if (asList) GraphList(nodes, selected, { selected = it })
        else Box(Modifier.fillMaxWidth().height(minOf(520f, fanHeight(svc.size, 150f)).dp)) {
            GraphCanvas(nodes, edges, selected, { selected = it }, 360f, fanHeight(svc.size, 150f), Modifier.fillMaxSize())
        }
        NodePanel(nodes.firstOrNull { it.id == selected }, "Tap a part to see its state. Dashed ones sleep until you open them.")
        SectionLabel("Server jobs")
        JobsCard(ServerStatus.jobs.filter { it.owner == "Server" }, now)
        Spacer(Modifier.height(Space.l))
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier) {
    val c = LocalMochi.current
    Column(modifier) {
        Text(label, style = Type.small, color = c.muted)
        Text(value, style = Type.body.copy(fontWeight = Type.strong), color = c.ink, maxLines = 2)
    }
}

// ------------------------------------------------------------------------------------------------------- Projects

@Composable
private fun ProjectsView() {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { io(scope, { Mochi.graphs(ctx) }, { error = "Can't reach Mochi. Is Tailscale on?" }) { projects = it } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("How each project's parts connect. Tap one to explore it.", style = Type.small, color = c.muted)
        if (error.isNotEmpty()) Text(error, style = Type.small, color = c.danger)
        if (projects == null && error.isEmpty()) Text("Loading…", style = Type.body, color = c.muted)
        if (projects?.isEmpty() == true) EmptyGlass("No maps yet: Mochi makes one when it first works on a project.")
        projects.orEmpty().forEach { p ->
            Glass(Modifier.fillMaxWidth(), onClick = { MapActivity.open(ctx, p.optString("name")) }) {
                Text(p.optString("name"), style = Type.body.copy(fontWeight = Type.strong), color = c.ink)
                Text("${p.optInt("nodes")} parts · ${p.optInt("edges")} links · updated " +
                    DateUtils.getRelativeTimeSpanString(p.optLong("updated") * 1000), style = Type.small, color = c.muted)
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}
