package app.mochi.phone

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mochi.phone.ui.Glass
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.wallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One row in the command bar: what it is, what it's called, and what tapping does. */
private class Hit(val tag: String, val bg: Color, val ink: Color, val title: String, val sub: String, val verb: String,
                  val words: String, val run: () -> Unit)

/**
 * The command bar (2026-12-03): one box that finds live work, places in the app, helpers, scheduled jobs and memories,
 * and asks Mochi anything. Every screen that used to need its own tile (Memory, Inbox, Reminders, Books, Room…) is
 * here, so Today can stay small.
 */
@Composable
internal fun CommandScreen(go: (String) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    var q by remember { mutableStateOf("") }
    var mem by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var memLoading by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(150); runCatching { focus.requestFocus() } }
    LaunchedEffect(q) {
        mem = emptyList()
        if (q.trim().length < 3) return@LaunchedEffect
        delay(500)
        memLoading = true
        val r = withContext(Dispatchers.IO) { runCatching { Mochi.memories(ctx, q.trim(), listOf("learning")) } }
        memLoading = false
        r.onSuccess { mem = it.items.take(3) }
    }

    fun ask() {
        if (q.isBlank()) MainActivity.openChat(ctx, new = true) else MainActivity.openChat(ctx, new = true, text = q.trim(), send = true)
    }
    fun open(cls: Class<*>) = ctx.startActivity(Intent(ctx, cls))

    val all = ArrayList<Hit>()
    liveWork(System.currentTimeMillis())?.let {
        all += Hit("LIVE", c.amberBg, c.amberInk, it.ask.take(60), "working · ${secs(System.currentTimeMillis() - it.startedAt)}", "Watch",
            "live working now watch running " + it.ask.lowercase()) { go("maps:work") }
    }
    fun place(title: String, sub: String, verb: String, words: String, run: () -> Unit) {
        all += Hit("GO", c.field, c.ink, title, sub, verb, words, run)
    }
    place("Today", "needs you, now, recently", "Go", "today home needs") { go("home") }
    place("Chats", "all your chats", "Open", "chats conversations messages") { go("chats") }
    place("Memory", "what Mochi knows, the log, uploads", "Open", "memory remember learn forget list") { go("memory") }
    place("Inbox", "notices and reminders that arrived", "Open", "inbox notices notifications") { go("inbox") }
    place("Reminders", "what's set to remind you", "Open", "reminders alarms") { go("reminders") }
    place("Work flow", "the request Mochi is on, step by step", "Open", "work flow steps map task") { go("maps:work") }
    place("Memory map", "what Mochi remembers around a topic", "Open", "memory map graph around") { go("maps:memory") }
    place("Agents map", "helpers and the jobs on a schedule", "Open", "agents helpers team jobs schedule map") { go("maps:agents") }
    place("Server map", "what runs and what sleeps", "Open", "server services ram storage disk map") { go("maps:server") }
    place("Project maps", "how each project's parts connect", "Open", "projects code maps graphify") { go("maps:projects") }
    place("Shares", "portfolio and market", "Open", "shares portfolio market stocks samir trading holdings") { AppNav.open(ctx, "trading", "") }
    place("Books", "your library", "Open", "books library reading") { open(BooksActivity::class.java) }
    place("Room", "business decisions argued out", "Open", "room meeting debate decisions") { open(RoomActivity::class.java) }
    place("What Mochi is doing", "the old detailed view", "Open", "doing activity log tokens") { DoingActivity.open(ctx) }
    place("Phone abilities", "what Mochi may do on the phone", "Open", "abilities phone permissions control") { AppNav.open(ctx, "abilities", "") }
    place("Settings", "calls, chat, security, display", "Open", "settings preferences glass display") { go("settings") }
    Agents.cached(ctx).forEach { a ->
        all += Hit("AGT", c.violetBg, c.violetInk, a.display, a.role.ifBlank { "helper" }, "Open",
            "agent helper ${a.name} ${a.display} ${a.role}") { AgentsActivity.open(ctx, a.name) }
    }
    ServerStatus.jobs.forEach { j ->
        all += Hit("JOB", c.greenBg, c.greenInk, j.name, j.owner + " · scheduled", "See", "job schedule ${j.name} ${j.owner}") {
            go(if (j.owner == "Server") "maps:server" else "maps:agents")
        }
    }

    val words = q.lowercase().split(' ').filter { it.isNotBlank() }
    val hits = (if (words.isEmpty()) all.filter { it.tag == "LIVE" || it.tag == "GO" }
        else all.filter { h -> words.all { w -> (h.title + " " + h.words).lowercase().contains(w) } }).take(12)
    val memHits = mem.map { m ->
        val text = m.optString("text").replace('\n', ' ').trim()
        Hit("MEM", c.blueBg, c.blueInk, text.take(60), m.optString("kind").ifBlank { "memory" }, "Open", "") {
            MapsState.topic = q.trim(); go("maps:memory")
        }
    }

    Box(Modifier.fillMaxSize().wallpaper(c)) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Spacer(Modifier.height(Space.xs))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Glass(Modifier.weight(1f), shape = RoundedCornerShape(26.dp), padding = 0.dp) {
                    Row(Modifier.heightIn(min = 52.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        LineIcon(Icons2.Search, c.ink, 20.dp)
                        Box(Modifier.weight(1f)) {
                            if (q.isEmpty()) Text("Ask or find anything", style = Type.body, color = c.muted)
                            BasicTextField(q, { q = it }, singleLine = true, textStyle = Type.body.copy(color = c.ink),
                                cursorBrush = SolidColor(c.ink),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { ask() }),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Ask or find anything" })
                        }
                        if (q.isNotEmpty()) Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
                            .clickable(role = Role.Button) { q = "" }.semantics { contentDescription = "Clear" }, contentAlignment = Alignment.Center) {
                            LineIcon(Icons2.Close, c.muted, 18.dp)
                        }
                    }
                }
                Text("Cancel", style = Type.body.copy(fontWeight = Type.strong), color = c.ink,
                    modifier = Modifier.clip(RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = onBack)
                        .heightIn(min = 48.dp).padding(horizontal = Space.s, vertical = 12.dp))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Glass(Modifier.fillMaxWidth(), padding = Space.s, spacing = 0.dp) {
                    for (h in hits + memHits) HitRow(h)
                    if (memLoading) Text("Searching memory…", style = Type.small, color = c.muted, modifier = Modifier.padding(Space.m))
                    if (hits.isEmpty() && memHits.isEmpty() && !memLoading) Text("Nothing found: ask Mochi below.", style = Type.small,
                        color = c.muted, modifier = Modifier.padding(Space.m))
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button) { ask() }.padding(horizontal = Space.m, vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF5B8CFF), c.coral))), contentAlignment = Alignment.Center) {
                            LineIcon(Icons2.Send, Color.White, 18.dp)
                        }
                        Text(if (q.isBlank()) "Ask Mochi anything" else "Ask Mochi: “${q.trim()}”", style = Type.body.copy(fontWeight = Type.strong),
                            color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button) { HomeTalk.pending = true; go("home") }.padding(horizontal = Space.m, vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).background(c.field), contentAlignment = Alignment.Center) {
                            LineIcon(Icons2.Mic, c.ink, 18.dp)
                        }
                        Text("Talk to Mochi instead", style = Type.body, color = c.ink, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HitRow(h: Hit) {
    val c = LocalMochi.current
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = h.run)
        .padding(horizontal = Space.m, vertical = Space.s), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(h.bg), contentAlignment = Alignment.Center) {
            Text(h.tag, style = Type.small.copy(fontWeight = Type.strong, fontSize = 11.sp), color = h.ink, maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            Text(h.title, style = Type.body.copy(fontWeight = Type.strong), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(h.sub, style = Type.small, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(h.verb, style = Type.small.copy(fontWeight = Type.strong), color = c.ink,
            modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(c.field).padding(horizontal = Space.m, vertical = 6.dp))
    }
}
