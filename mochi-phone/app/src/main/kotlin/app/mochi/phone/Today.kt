package app.mochi.phone

import app.mochi.phone.ui.glassCard
import androidx.compose.ui.unit.sp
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
    var fixList by remember { mutableStateOf(fixes(ctx)) }
    var busy by remember { mutableStateOf(setOf<String>()) }
    var update by remember { mutableStateOf<JSONObject?>(null) }
    var updating by remember { mutableStateOf(-1f) }
    var updateError by remember { mutableStateOf("") }
    var onCall by remember { mutableStateOf(Call.active) }
    var muted by remember { mutableStateOf(Call.muted) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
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
        io(scope, { Mochi.ramLabel(ctx) }) { ram = it }   // keeps the login list fresh (the red warning above)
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
                        ProfileButton { go("settings") }
                    }
                    // the greeting on one line, as on the canvas, then today in English and in Nepali (Bikram Sambat)
                    Column(Modifier.padding(top = Space.s), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(greeting().substringBefore(','), style = Type.display.copy(fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.8).sp),
                            color = c.ink, maxLines = 1, softWrap = false)
                        val today = java.time.LocalDate.now()
                        Text(today.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy")), style = Type.body, color = c.muted)
                        NepaliDate.label(today)?.let { Text(it, style = Type.body, color = c.muted) }
                        // RAM, storage, tokens and logins are in Home's Saturn popup (2026-12-06). A login from a device
                        // that isn't December's still shows here, in red: that one can't wait for a tap.
                        val strangers = Mochi.lastLogins.count { !it.optBoolean("yours") }
                        if (strangers > 0 && RingService.connected) Text("⚠ $strangers unknown login${if (strangers > 1) "s" else ""} on the server: tap Saturn on Home",
                            style = Type.small, color = c.danger)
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

                    // ---- 1. updates and approvals: whatever arrives lands here (2026-12-06) ----
                    val fresh = notes.take(unread.coerceAtMost(3))
                    val needCount = approvals.size + (if (hiringWaiting > 0) 1 else 0)
                    SectionLabel(when {
                        needCount > 0 && fresh.isNotEmpty() -> "Approvals · $needCount  ·  New · ${fresh.size}"
                        needCount > 0 -> "Approvals · $needCount"
                        fresh.isNotEmpty() -> "Updates · ${fresh.size} new"
                        else -> "Updates and approvals"
                    }, action = if (unread > 0) "Inbox ›" else null, onAction = { go("inbox") })
                    if (needCount == 0 && fresh.isEmpty()) {
                        Glass(padding = Space.m) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                StateDot(Phase.Done)
                                Text(if (reachFailed && configured) "Can't check right now" else "All clear: nothing new, nothing to approve",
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
                        Glass(tint = c.needs.copy(alpha = 0.14f), onClick = if (isPost || replyThread.isNotEmpty()) ({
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
                        Glass(tint = c.needs.copy(alpha = 0.14f), onClick = { AgentsActivity.open(ctx, hr?.name) }) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                StateDot(Phase.Needs)
                                Text("${hr?.display ?: "SY"}: $hiringWaiting to approve", style = Type.title, color = c.ink, modifier = Modifier.weight(1f))
                                Text("Open ›", style = Type.small, color = c.muted)
                            }
                        }
                    }

                    // the newest notices (updates) under the approvals
                    if (fresh.isNotEmpty()) Glass(padding = Space.s, spacing = 0.dp, onClick = { go("inbox") }) {
                        fresh.forEach { n ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = Space.s),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(c.coral))
                                Column(Modifier.weight(1f)) {
                                    Text(n.optString("title").ifBlank { "Notice" }, style = Type.body.copy(fontWeight = Type.strong), color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    n.optString("body").takeIf { it.isNotBlank() && it != n.optString("title") }?.let {
                                        Text(it, style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Text(DateUtils.getRelativeTimeSpanString(n.optLong("at")).toString(), style = Type.small, color = c.muted)
                            }
                        }
                    }

                    // ---- 2. the places, as cards ----
                    SectionLabel("Yours")
                    val latestChat = chats.firstOrNull()
                    val working = team.count { Agents.working(it.name, now) }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        PlaceCard("Inbox", Icons2.Bell, c.coral, Modifier.weight(1f),
                            if (unread > 0) "$unread new" else if (notes.isNotEmpty()) "${notes.size} notices" else "Nothing yet",
                            notes.firstOrNull()?.optString("title")) { go("inbox") }
                        PlaceCard("Memory", Icons2.Memory, Color(0xFFB59CFF), Modifier.weight(1f),
                            "What Mochi knows", "Search, the log, uploads") { go("memory") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        PlaceCard("Chats", Icons2.Chat, Color(0xFF7FE3D9), Modifier.weight(1f),
                            latestChat?.let { ago(it.optString("lastMessageAt")).ifBlank { "Latest chat" } } ?: "Start a chat",
                            latestChat?.optString("title")?.ifBlank { null }) { go("chats") }
                        PlaceCard("Agents", Icons2.Person, Color(0xFFFF4F8B), Modifier.weight(1f),
                            if (working > 0) "$working working" else "${team.size} on the team",
                            team.take(4).joinToString(", ") { it.display }.ifBlank { null }) { AgentsActivity.open(ctx, null) }
                    }

                    // ---- 3. everything else, one tap each ----
                    SectionLabel("More")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        PlaceTag("Decision room", Color(0xFFFFB27A)) { AppNav.open(ctx, "room", "") }
                        PlaceTag("Browser", Color(0xFF6FB6FF)) { go("browser") }
                        PlaceTag("Portfolio", Color(0xFF7FE3D9)) { AppNav.open(ctx, "trading", "") }
                        PlaceTag("Books", Color(0xFFB59CFF)) { AppNav.open(ctx, "books", "") }
                        PlaceTag("GitHub", Color(0xFFDADCF0)) {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/prajwalacharyaa")))
                        }
                        PlaceTag("Reminders", Color(0xFFFFD166)) { go("reminders") }
                        PlaceTag("Phone abilities", Color(0xFF9CE37F)) { AppNav.open(ctx, "abilities", "") }
                        PlaceTag("Settings", Color(0xFFFFFFFF)) { go("settings") }
                    }
                    Spacer(Modifier.height(150.dp))
                }
            }
        }
        // the bar, one row: Home · Talk · Chats, or on a call Back to call · Mute · End
        FloatingNav("today", go = go, talk = { HomeTalk.pending = true; go("home") },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = Space.xl, vertical = Space.m).fillMaxWidth(),
            onCall = onCall, muted = muted,
            mute = { if (Call.frozen) Call.unfreeze() else Call.muted = !Call.muted; muted = Call.muted || Call.frozen },
            end = { Call.end(); onCall = false })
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

/** A place on the other home: its icon in a soft circle of its colour, its name, and one or two lines of what's there. */
@Composable
private fun PlaceCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tone: Color, modifier: Modifier,
                     line1: String, line2: String?, onClick: () -> Unit) {
    val c = LocalMochi.current
    Glass(modifier.heightIn(min = 132.dp), padding = Space.l, spacing = 6.dp, onClick = onClick) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(tone.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
            LineIcon(icon, tone, 20.dp)
        }
        Text(title, style = Type.title, color = c.ink, modifier = Modifier.padding(top = 4.dp))
        Text(line1, style = Type.small.copy(fontWeight = Type.strong), color = c.ink.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        line2?.let { Text(it, style = Type.small, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** A small glass tag with a coloured dot: one tap opens that place. */
@Composable
private fun PlaceTag(label: String, dot: Color, onClick: () -> Unit) {
    val c = LocalMochi.current
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.heightIn(min = 44.dp).clip(shape).glassCard(c, shape).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Text(label, style = Type.body.copy(fontWeight = Type.strong), color = c.ink)
        Text("›", style = Type.body, color = c.muted)
    }
}
