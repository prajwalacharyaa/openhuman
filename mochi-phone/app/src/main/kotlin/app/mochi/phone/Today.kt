package app.mochi.phone

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.Chip
import app.mochi.phone.ui.FloatingNav
import app.mochi.phone.ui.Glass
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Phase
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.Refreshable
import app.mochi.phone.ui.RoundButton
import app.mochi.phone.ui.SectionLabel
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.StateDot
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.WhileVisible
import app.mochi.phone.ui.io
import app.mochi.phone.ui.rail
import app.mochi.phone.ui.wallpaper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Today (2026-12-03): the home screen answers three questions in this order. What needs me (approvals and questions,
 * each answerable on its card); what is happening (the work in progress as a small flow, in plain words, with a
 * stuck state when nothing has moved); what happened (notices since December last looked). Below: the latest chat.
 * One command bar on top finds or asks anything; Settings is the avatar. A swipe never approves anything: Approve is
 * always a button, and a post or an email asks once more.
 */

/** A request Mochi is working on now, worked out from the activity feed (Doing). */
internal class LiveWork(val ask: String, val startedAt: Long, val quietMs: Long, val stuck: Boolean, val done: Int,
                        val current: String?, val thread: String?)

internal fun liveWork(now: Long): LiveWork? {
    val t = Doing.tasks().firstOrNull { !it.finished && now - it.at < 20 * 60_000L } ?: return null
    val started = t.task?.at ?: t.steps.firstOrNull()?.step?.at ?: t.at
    val quiet = now - t.at
    return LiveWork(t.task?.text?.takeIf { it.isNotBlank() } ?: "Mochi at work", started, quiet, quiet > STUCK_MS,
        maxOf(0, t.steps.size - 1), t.steps.lastOrNull()?.step?.text, t.task?.thread?.takeIf { it.isNotBlank() })
}

/** No step for this long while a request is open: say so (Claude's limit, a stuck helper). */
internal const val STUCK_MS = 150_000L

internal fun secs(ms: Long): String {
    val s = ms / 1000
    return if (s < 90) "$s s" else "${s / 60} min"
}

private fun needLabel(a: JSONObject) = when (a.optString("kind")) {
    "call" -> if (a.optString("result") == "declined") "Declined call" else "Missed call"
    "linkedin" -> "LinkedIn post"
    "mail" -> "Email"
    "decision" -> "Decision"
    "browse" -> "Browser"
    else -> "Waiting for you"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodayScreen(go: (String) -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var configured by remember { mutableStateOf(Mochi.configured(ctx)) }
    var approvals by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var chats by remember { mutableStateOf<List<JSONObject>>(Mochi.cachedThreads(ctx).take(3)) }
    var unread by remember { mutableStateOf(Mochi.unreadInbox(ctx)) }
    var notes by remember { mutableStateOf(Mochi.inbox(ctx)) }
    var ram by remember { mutableStateOf("") }
    var showLogins by remember { mutableStateOf(false) }
    var fixList by remember { mutableStateOf(fixes(ctx)) }
    var busy by remember { mutableStateOf(setOf<String>()) }
    var update by remember { mutableStateOf<JSONObject?>(null) }
    var updating by remember { mutableStateOf(-1f) }
    var updateError by remember { mutableStateOf("") }
    var onCall by remember { mutableStateOf(Call.active) }
    var muted by remember { mutableStateOf(Call.muted) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tokens by remember { mutableStateOf<Map<String, Doing.Tokens>>(emptyMap()) }
    var team by remember { mutableStateOf(Agents.cached(ctx)) }
    var hiringWaiting by remember { mutableStateOf(0) }
    var showAllNeeds by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<JSONObject?>(null) }
    var reachFailed by remember { mutableStateOf(false) }
    var asOf by remember { mutableLongStateOf(0L) }
    var updateCheckedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { io(scope, { Doing.backfill(ctx) }) {} }
    WhileVisible {
        while (true) { onCall = Call.active; muted = Call.muted || Call.frozen; now = System.currentTimeMillis(); delay(1_000) }
    }

    fun refresh() {
        if (!Mochi.configured(ctx)) return
        io(scope, { Mochi.approvals(ctx) }, { reachFailed = true }) { approvals = it; reachFailed = false; asOf = System.currentTimeMillis() }
        io(scope, { Mochi.threads(ctx).take(3) }) { chats = it }
        io(scope, { Mochi.ramLabel(ctx) }) { ram = it }
        io(scope, { Doing.today(ctx) }) { tokens = it }
        io(scope, { Agents.load(ctx) }) { team = it }
        io(scope, { Agents.board(ctx).first.count { it.optString("status") == "waiting" } }) { hiringWaiting = it }
        unread = Mochi.unreadInbox(ctx)
        notes = Mochi.inbox(ctx)
        fixList = fixes(ctx)
        // a new app version is rare: look every 30 min, not on every refresh
        if (updating < 0 && System.currentTimeMillis() - updateCheckedAt > 30 * 60_000L) {
            updateCheckedAt = System.currentTimeMillis()
            io(scope, { Updater.available(ctx) }) { update = it }
        }
    }
    WhileVisible(configured) {
        while (true) { refresh(); delay(10_000) }
    }

    fun decide(a: JSONObject, allow: Boolean) {
        val id = a.optString("id")
        busy = busy + id
        io(scope, { Mochi.decideApproval(ctx, a.optString("approve_url"), allow) }, { busy = busy - id }) {
            busy = busy - id; RingService.clearApprovalNotice(ctx); refresh()
        }
    }

    val work = liveWork(now)
    val hr = team.firstOrNull { it.hr }
    Box(Modifier.fillMaxSize().wallpaper(c)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Refreshable({ refresh() }, Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.l),
                    verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Spacer(Modifier.height(Space.xs))
                    // the command bar and you
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Glass(Modifier.weight(1f), shape = RoundedCornerShape(26.dp), padding = 0.dp, onClick = { go("command") }) {
                            Row(Modifier.heightIn(min = 52.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                LineIcon(Icons2.Search, c.ink, 20.dp)
                                Text("Ask or find anything", style = Type.body, color = c.muted, modifier = Modifier.weight(1f))
                                LineIcon(Icons2.Mic, c.muted, 20.dp)
                            }
                        }
                        Box(Modifier.size(52.dp).clip(CircleShape).background(c.ink)
                            .clickable(role = Role.Button) { go("settings") }.semantics { contentDescription = "You and settings" },
                            contentAlignment = Alignment.Center) {
                            Text("D", style = Type.title, color = c.bg)
                        }
                    }
                    // greeting, the day, and how the server is
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    app.mochi.phone.ui.Orb(Modifier.size(52.dp), busy = work != null)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(greeting(), style = Type.display, color = c.ink)
                        Text(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM")),
                            style = Type.small, color = c.muted)
                        val stranger = Mochi.lastLogins.any { !it.optBoolean("yours") }
                        Text(when {
                            !configured -> "Set up Mochi to start"
                            RingService.connected -> listOf("Connected", ram).filter { it.isNotEmpty() }.joinToString(" · ")
                            else -> "Not connected"
                        }, style = Type.small, color = if (stranger && RingService.connected) c.danger else c.muted,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { showLogins = !showLogins }
                                .heightIn(min = 32.dp).padding(vertical = 6.dp))
                        // tap the line: who is logged in to the server over SSH, from which device, since when
                        if (showLogins && RingService.connected) {
                            if (Mochi.lastLogins.isEmpty()) Text("Nobody is logged in over SSH.", style = Type.small, color = c.muted)
                            Mochi.lastLogins.forEach { l ->
                                val since = l.optString("since").split(" ").getOrNull(2)?.take(5) ?: ""
                                Text("${l.optString("user")} from ${l.optString("from")}${if (since.isNotEmpty()) " since $since" else ""}" +
                                    if (l.optBoolean("yours")) "" else "  (NOT one of your devices)",
                                    style = Type.small, color = if (l.optBoolean("yours")) c.muted else c.danger)
                            }
                        }
                        val gemini = Doing.geminiToday(ctx) + (if (onCall) Call.geminiTokens else 0)
                        val used = tokens.entries.filter { it.value.total > 0 }.sortedByDescending { it.value.total }
                            .map { "${it.key.replaceFirstChar { ch -> ch.uppercase() }} ${Doing.fmt(it.value.total)}" } +
                            (if (gemini > 0) listOf("Gemini ≈${Doing.fmt(gemini)}") else emptyList())
                        if (used.isNotEmpty()) Text("Today: " + used.joinToString(" · "), style = Type.small, color = c.muted)
                    }
                    }
                    if (configured && !RingService.connected) {
                        Glass(tint = c.stuck.copy(alpha = 0.16f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                StateDot(Phase.Stuck)
                                Column(Modifier.weight(1f)) {
                                    Text("Not connected", style = Type.body.copy(fontWeight = Type.strong), color = c.ink)
                                    Text("Is Tailscale on? What you see may be old" +
                                        (if (asOf > 0) " (as of ${DateUtils.getRelativeTimeSpanString(asOf)})" else "") + ".",
                                        style = Type.small, color = c.muted)
                                }
                            }
                        }
                    }
                    if (!configured) SetupCard { configured = true }
                    for (f in fixList) {
                        Text(f.label, style = Type.small.copy(fontWeight = Type.strong), color = c.amberInk,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.amberBg)
                                .clickable(role = Role.Button) { ctx.startActivity(f.intent) }.padding(Space.l))
                    }
                    // Mochi's server browser is open (or Mochi needs December in it): a tap shows the page live
                    BrowsingStrip()
                    // a new version of this app, from the server over Tailscale
                    update?.let { u ->
                        Glass(tint = c.blueBg) {
                            Text("Update ready", style = Type.small.copy(fontWeight = Type.strong), color = c.blueInk)
                            Text("Mochi version ${u.optInt("version")} · ${u.optLong("size") / 1_000_000} MB", style = Type.title, color = c.ink)
                            if (updating >= 0) LinearProgressIndicator(progress = { updating }, modifier = Modifier.fillMaxWidth(),
                                color = c.blueInk, trackColor = c.field)
                            if (updateError.isNotEmpty()) Text(updateError, style = Type.small, color = c.danger)
                            if (!Updater.allowed(ctx)) Text("First allow Mochi to install updates (once), then tap Update.",
                                style = Type.small, color = c.muted)
                            Pill(if (updating >= 0) "Downloading…" else "Update", true, Modifier.fillMaxWidth()) {
                                if (updating >= 0) return@Pill
                                if (!Updater.allowed(ctx)) { ctx.startActivity(Updater.allowIntent(ctx)); return@Pill }
                                updating = 0f; updateError = ""
                                io(scope, { Updater.install(ctx, u) { p -> scope.launch { updating = p } } },
                                    { updating = -1f; updateError = "Update failed: ${Room.friendly(it)}" }) { updating = -1f }
                            }
                        }
                    }

                    // ---- 1. what needs me ----
                    val needCount = approvals.size + (if (hiringWaiting > 0) 1 else 0)
                    SectionLabel(if (needCount > 0) "Needs you · $needCount" else "Needs you")
                    if (needCount == 0) {
                        Glass(Modifier.rail(c.ok), padding = Space.m) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                StateDot(Phase.Done)
                                Text(if (reachFailed && configured) "Can't check right now" else "Nothing needs you",
                                    style = Type.body, color = c.muted)
                            }
                        }
                    }
                    for (a in (if (showAllNeeds) approvals else approvals.take(3))) {
                        val id = a.optString("id")
                        val approve = a.optString("approve_url")
                        val isCall = approve.isEmpty()
                        val replyThread = a.optString("thread_id")
                        val isPost = a.optString("kind") == "linkedin"
                        val outward = isPost || a.optString("kind") == "mail"
                        val off = id in busy
                        Glass(Modifier.rail(c.needs), tint = c.needs.copy(alpha = 0.14f), onClick = if (isPost || replyThread.isNotEmpty()) ({
                            if (isPost) ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(approve)))
                            else MainActivity.openChat(ctx, replyThread)
                        }) else null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                StateDot(Phase.Needs)
                                Text(needLabel(a), style = Type.small.copy(fontWeight = Type.strong), color = c.ink, modifier = Modifier.weight(1f))
                                a.optLong("at").takeIf { it > 0 }?.let {
                                    Text(DateUtils.getRelativeTimeSpanString(it * 1000).toString(), style = Type.small, color = c.muted)
                                }
                            }
                            Text(if (isCall) a.optString("question") else a.optString("title", "Approval"),
                                style = Type.title, color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (!isCall && a.optString("text").isNotBlank()) Text(a.optString("text"), style = Type.small,
                                color = c.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (isPost) Text("Tap to read the whole post", style = Type.small, color = c.amberInk)
                            else if (replyThread.isNotEmpty()) Text("Tap to answer by typing", style = Type.small, color = c.amberInk)
                            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                if (isCall) {
                                    Pill("Call back", true, Modifier.weight(1f)) {
                                        ctx.startActivity(Intent(ctx, CallActivity::class.java)
                                            .putExtra(CallActivity.EXTRA_CALL, a.toString()).putExtra(CallActivity.EXTRA_ANSWER, true))
                                    }
                                    Pill("Dismiss", false, Modifier.weight(1f)) {
                                        busy = busy + id
                                        io(scope, { Mochi.dismissCall(ctx, id) }, { busy = busy - id }) { busy = busy - id; refresh() }
                                    }
                                } else {
                                    Pill(if (off) "…" else "Approve", true, Modifier.weight(1f)) {
                                        if (off) return@Pill
                                        if (outward) confirm = a else decide(a, true)
                                    }
                                    Pill("Not now", false, Modifier.weight(1f)) { if (!off) decide(a, false) }
                                }
                            }
                        }
                    }
                    if (approvals.size > 3 && !showAllNeeds) {
                        Text("+${approvals.size - 3} more ›", style = Type.small.copy(fontWeight = Type.strong), color = c.muted,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { showAllNeeds = true }
                                .heightIn(min = 44.dp).padding(horizontal = Space.s, vertical = 12.dp))
                    }
                    if (hiringWaiting > 0) {
                        Glass(Modifier.rail(c.needs), tint = c.needs.copy(alpha = 0.14f), onClick = { AgentsActivity.open(ctx, hr?.name) }) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                StateDot(Phase.Needs)
                                Text("${hr?.display ?: "SY"}: $hiringWaiting to approve", style = Type.title, color = c.ink, modifier = Modifier.weight(1f))
                                Text("Open ›", style = Type.small, color = c.muted)
                            }
                        }
                    }

                    // ---- 2. what is happening ----
                    SectionLabel("Now", action = if (work != null) "Flow ›" else null, onAction = { go("maps:work") })
                    if (work == null) {
                        val agent = team.firstOrNull { Agents.working(it.name, now) }
                        Glass(Modifier.rail(if (agent != null) c.live else c.muted), padding = Space.m, onClick = if (agent != null) ({ go("maps:work") }) else null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                StateDot(if (agent != null) Phase.Live else Phase.Off)
                                Text(if (agent != null) "${agent.display} is working" else "Nothing running right now",
                                    style = Type.body, color = c.muted)
                            }
                        }
                    } else {
                        val thread = work.thread
                        Glass(Modifier.rail(if (work.stuck) c.stuck else c.live), tint = if (work.stuck) c.stuck.copy(alpha = 0.16f) else Color.Transparent, onClick = { go("maps:work") }) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                StateDot(if (work.stuck) Phase.Stuck else Phase.Live)
                                Text(work.ask, style = Type.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f))
                                Text(secs(now - work.startedAt), style = Type.small, color = c.muted)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                if (work.done > 0) Chip("${work.done} done ✓", c.greenBg, c.greenInk)
                                work.current?.let { Chip(it.take(34), if (work.stuck) c.stuck.copy(alpha = 0.2f) else c.amberBg,
                                    if (work.stuck) c.stuck else c.amberInk) }
                                Chip("answer", c.field, c.muted)
                            }
                            if (work.stuck) Text("Nothing new for ${secs(work.quietMs)}: Claude may be out of time, or a helper is stuck.",
                                style = Type.small, color = c.stuck)
                            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                if (thread != null) Pill("Stop", false, Modifier.weight(1f)) { io(scope, { Mochi.cancel(ctx, thread) }) {} }
                                Pill("Watch", true, Modifier.weight(1f)) { go("maps:work") }
                            }
                        }
                    }

                    // ---- 3. what happened ----
                    if (notes.isNotEmpty()) {
                        SectionLabel(if (unread > 0) "Since you looked · $unread new" else "Recently", action = "Inbox ›", onAction = { go("inbox") })
                        Glass(Modifier.rail(c.ok), padding = Space.s, spacing = 0.dp) {
                            notes.take(3).forEach { n ->
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.s),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                    StateDot(Phase.Done, 16.dp)
                                    Text(n.optString("title").ifBlank { n.optString("body") }, style = Type.body, color = c.ink, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(DateUtils.getRelativeTimeSpanString(n.optLong("at")).toString(), style = Type.small, color = c.muted)
                                }
                            }
                            if (notes.size > 3) Text("${notes.size - 3} more in the Inbox ›", style = Type.small, color = c.muted,
                                modifier = Modifier.padding(horizontal = Space.s, vertical = Space.s))
                        }
                    }

                    // ---- the latest chats, as the last nodes on the page's rail ----
                    SectionLabel("Chats", action = "All chats ›", onAction = { go("chats") })
                    if (chats.isEmpty()) Glass(Modifier.rail(c.violetInk, last = true), onClick = { MainActivity.openChat(ctx, new = true) }) {
                        Text("Start a chat", style = Type.body.copy(fontWeight = Type.strong), color = c.ink)
                    }
                    chats.forEachIndexed { i, t ->
                        val owner = Mochi.agentOf(t)
                        val agent = owner?.let { o -> team.firstOrNull { it.name == o } }
                        Glass(Modifier.rail(agent?.color ?: c.violetInk, last = i == chats.size - 1), padding = Space.m,
                            onClick = { MainActivity.openChat(ctx, t.optString("id")) }) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                app.mochi.phone.ui.Mascot(Modifier.size(34.dp), look = agent?.look, label = agent?.display ?: "Mochi")
                                Column(Modifier.weight(1f)) {
                                    Text(t.optString("title").ifBlank { "Conversation" }, style = Type.body.copy(fontWeight = Type.strong),
                                        color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text((agent?.display?.let { "$it · " } ?: "") + ago(t.optString("lastMessageAt")), style = Type.small, color = c.muted)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(150.dp))
                }
            }
        }
        // the bar: a call in progress above it, then Today · Talk · Maps
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = Space.xl, vertical = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.s)) {
            if (onCall) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Box(Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp)).background(Color(0xFF2E9D5B))
                        .clickable(role = Role.Button) { go("home") }
                        .semantics { contentDescription = "Back to the call" }, contentAlignment = Alignment.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            LineIcon(Icons2.Phone, Color.White)
                            Text("Back to call", style = Type.title, color = Color.White)
                        }
                    }
                    RoundButton(if (muted) Icons2.MicOff else Icons2.Mic, if (muted) "Unmute" else "Mute",
                        if (muted) c.ink else c.field, if (muted) c.bg else c.ink, 52.dp) {
                        if (Call.frozen) Call.unfreeze() else Call.muted = !Call.muted
                        muted = Call.muted || Call.frozen
                    }
                    RoundButton(Icons2.HangUp, "Hang up", c.danger, Color.White, 52.dp) { Call.end(); onCall = false }
                }
            }
            FloatingNav("today", go = go, talk = { HomeTalk.pending = true; go("home") }, modifier = Modifier.fillMaxWidth())
        }
    }

    // an email or a post asks once more: it goes out to other people
    confirm?.let { a ->
        val post = a.optString("kind") == "linkedin"
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (post) "Post to LinkedIn now?" else "Send this email now?") },
            text = { Text(a.optString("text").take(400).ifBlank { a.optString("title") }) },
            confirmButton = { TextButton({ confirm = null; decide(a, true) }) { Text(if (post) "Post it" else "Send it") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } })
    }
}
