package app.mochi.phone

import app.mochi.phone.ui.glassCard

import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.Color

import app.mochi.phone.ui.Orb

import androidx.compose.foundation.shape.CircleShape

import androidx.compose.ui.geometry.Offset

import androidx.compose.ui.draw.drawBehind

import androidx.compose.foundation.border

import androidx.compose.ui.graphics.Brush

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.Field
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.wallpaper
import app.mochi.phone.ui.MarkdownText
import app.mochi.phone.ui.Mascot
import app.mochi.phone.ui.MochiTheme
import app.mochi.phone.ui.Mood
import app.mochi.phone.ui.RoundButton
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.StopButton
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.io
import app.mochi.phone.ui.WhileVisible
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * A conversation with Mochi: the same thread the calls and the desktop app use. Replies stream in live (with what
 * Mochi is doing), formatted; Stop cancels a reply; photos and files can be attached; Quick / Normal / Deep picks
 * the model (Normal lets Mochi decide). Opened from Home, a notification, the "New chat" shortcut or Share.
 */
/** Messages added to the chat at a time as December scrolls up. */
private const val PAGE = 40

class ChatActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val fresh = savedInstanceState == null
        val newChat = fresh && (intent.getBooleanExtra(EXTRA_NEW, false) || intent.action == ACTION_NEW_CHAT ||
            intent.action == Intent.ACTION_SEND)
        val text = if (fresh) intent.getStringExtra(EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_TEXT) else null
        val sendNow = fresh && intent.getBooleanExtra(EXTRA_SEND, false)
        @Suppress("DEPRECATION")
        val shared = if (fresh) intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) else null
        val thread = intent.getStringExtra(EXTRA_THREAD)
        val agent = intent.getStringExtra(EXTRA_AGENT)
        setContent { MochiTheme { ChatScreen(thread, newChat, text, sendNow, shared, agent) { finish() } } }
    }

    companion object {
        const val EXTRA_NEW = "new"
        const val EXTRA_THREAD = "thread"
        const val EXTRA_TEXT = "text"
        const val EXTRA_SEND = "send"
        /** A chat with one of Mochi's agents ("mark"): its newest chat, or a new one. */
        const val EXTRA_AGENT = "agent"

        fun openAgent(c: android.content.Context, agent: String, new: Boolean = false) =
            c.startActivity(Intent(c, ChatActivity::class.java).putExtra(EXTRA_AGENT, agent).putExtra(EXTRA_NEW, new))
        const val ACTION_NEW_CHAT = "app.mochi.phone.NEW_CHAT"
        /** The prefix mochi-ask adds for Claude; not something December said. */
        val VOICE_ASK_NOTE = Regex("""^\(Asked on a voice call[^)]*\)\s*""")
        val ATTACHMENT = Regex("""\[(ATTACHMENT|IMAGE|FILE):[^\]]*]""")
    }
}

/** One thing Mochi did while answering. */
data class Step(val label: String, val done: Boolean)

/** A message written while Mochi was still answering: sent by itself, in order, when the answer is done. */
data class Queued(val text: String, val files: List<Attachment>)

/** Plain words for a tool name. */
fun stepLabel(tool: String): String {
    val t = tool.lowercase()
    return when {
        "search" in t && "memory" !in t -> "Searching the web"
        "fetch" in t || "browse" in t -> "Reading a page"
        "memory" in t || "recall" in t -> "Checking memory"
        t == "bash" || "shell" in t -> "Running a command"
        t == "read" || "file_read" in t || t == "grep" || t == "glob" -> "Reading files"
        t == "edit" || t == "write" || "patch" in t -> "Editing files"
        t == "task" || t == "agent" || "subagent" in t -> "Working with a helper"
        t == "skill" -> "Using a skill"
        t.isBlank() -> "Working"
        else -> tool.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

private fun visible(m: JSONObject): Boolean {
    val text = m.optString("content").trim()
    // notes for the voice, not things December said: a call's pick-up note and the recap passed to the next speaker
    return text.isNotEmpty() && !text.startsWith("(December picked up the phone call") &&
        !text.startsWith("(December passed the call over")
}

@Composable
fun ChatScreen(initialThread: String?, newChat: Boolean, initialText: String?, sendNow: Boolean, shared: Uri?,
               initialAgent: String? = null, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    // a chat with one of Mochi's agents (Mark…): it answers as that agent; null for Mochi's own chats
    var agent by remember { mutableStateOf(initialAgent) }
    val agentInfo = remember(agent) { Agents.find(ctx, agent) }
    var thread by remember { mutableStateOf(if (newChat || initialAgent != null) initialThread else initialThread ?: Mochi.thread(ctx)) }
    var title by remember { mutableStateOf("Chat") }
    val messages = remember { mutableStateListOf<JSONObject>() }
    val steps = remember { mutableStateListOf<Step>() }
    val files = remember { mutableStateListOf<Attachment>() }
    var streaming by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val queue = remember { mutableStateListOf<Queued>() }
    var paused by remember { mutableStateOf(false) }          // December pressed Stop: the queue waits for him
    var priority by remember { mutableStateOf<Queued?>(null) } // "Send now": goes out as soon as the current answer is stopped
    var input by remember { mutableStateOf(if (sendNow) "" else initialText.orEmpty()) }
    var mode by remember { mutableStateOf(Mochi.mode(ctx)) }
    var status by remember { mutableStateOf("") }
    var live by remember { mutableStateOf<Live?>(null) }
    var attachMenu by remember { mutableStateOf(false) }
    // a file being read from the phone (preparing) or sent to the server (0..1); null when nothing is going
    var preparing by remember { mutableStateOf(0) }
    var uploading by remember { mutableStateOf<Float?>(null) }
    var uploadNames by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    // the list is laid out bottom-up (newest at the bottom from the first frame, no scroll from the top on open);
    // older messages are added PAGE at a time as December scrolls up toward them
    var shown by remember(thread) { mutableIntStateOf(PAGE) }
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { top ->
            if (top >= list.layoutInfo.totalItemsCount - 3 && shown < messages.size) shown += PAGE
        }
    }
    // the call state isn't Compose state: look again every second (for the Call / Silent button)
    var onThisCall by remember { mutableStateOf(false) }
    var silent by remember { mutableStateOf(Call.silent) }
    WhileVisible(thread) {
        while (true) {
            onThisCall = Call.active && thread != null && Call.thread == thread
            silent = Call.silent
            delay(1_000)
        }
    }

    fun reload() {
        val id = thread ?: return
        io(scope, { Mochi.messages(ctx, id) }, {
            // offline: the messages saved the last time this chat was open, marked so
            if (messages.isEmpty()) {
                val saved = Mochi.cachedMessages(ctx, id)
                messages.addAll((0 until saved.length()).mapNotNull { saved.optJSONObject(it) }.filter(::visible))
            }
            status = if (messages.isEmpty()) "Can't reach Mochi. Is Tailscale on?"
                else "Offline: showing messages saved on this phone. Is Tailscale on?"
        }) { all ->
            val shown = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.filter(::visible)
            messages.clear(); messages.addAll(shown)
            if (status.startsWith("Can't reach") || status.startsWith("Offline")) status = ""
            val last = shown.lastOrNull()
            if (busy && live?.connected != true && last != null && last.optString("sender") != "user") busy = false
        }
    }

    fun send(text: String, attach: List<Attachment> = files.toList(), fromQueue: Boolean = false) {
        val body = Attachments.message(text, attach)
        val id = thread
        if (body.isBlank() || id == null) return
        messages.add(JSONObject().put("id", "local-${System.nanoTime()}").put("sender", "user")
            .put("content", text.ifBlank { "(attachment)" }))
        val sending = attach
        if (!fromQueue) { input = ""; files.clear() }   // a queued one goes out without touching what is being typed now
        busy = true; streaming = ""; steps.clear(); status = ""
        // files: show how much is uploaded (a photo or a PDF can take a while on mobile data)
        if (sending.isNotEmpty()) { uploadNames = sending.joinToString(", ") { it.name }; uploading = 0f }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val onProgress: ((Float) -> Unit)? = if (sending.isEmpty()) null else { p -> main.post { uploading = p } }
        // an agent's chat runs on the agent's own model (quick / deep words still switch it)
        io(scope, { Mochi.send(ctx, id, body, model = if (agent != null) null else Mochi.modelFor(mode), progress = onProgress) },
            { busy = false; uploading = null
                if (fromQueue) { queue.add(0, Queued(text, sending)); paused = true } else files.addAll(sending)
                status = "Not sent: ${Room.friendly(it)}" }) {
            uploading = null
            reload()
        }
    }

    /** Next message out of the queue (the "Send now" one first), only when Mochi isn't busy and December hasn't stopped it. */
    fun drain() {
        if (busy || thread == null) return
        priority?.let { p -> priority = null; send(p.text, p.files, fromQueue = true); return }
        if (paused || queue.isEmpty()) return
        val q = queue.removeAt(0)
        send(q.text, q.files, fromQueue = true)
    }
    fun enqueue(text: String) {
        if (Attachments.message(text, files).isBlank()) return
        queue.add(Queued(text, files.toList())); input = ""; files.clear()
    }
    /** Stop what Mochi is writing and send this one first (the rest of the queue follows after it). */
    fun sendNow(item: Queued) {
        queue.remove(item)
        priority = item
        if (busy) {
            thread?.let { id -> io(scope, { Mochi.cancel(ctx, id) }) { } }   // the cancel's own event ends the run
            scope.launch { delay(4_000); if (priority != null) { busy = false; streaming = ""; steps.clear() } }
        }
    }
    LaunchedEffect(busy, queue.size, paused, priority) { if (!busy) drain() }

    // start or open the conversation
    LaunchedEffect(Unit) {
        val id = thread
        val withAgent = agent
        if (id == null) {
            status = if (withAgent != null) "Opening your chat with ${Agents.display(withAgent, Agents.cached(ctx))}…"
                else "Starting a new conversation…"
            io(scope, {
                // an agent: its newest chat, unless December asked for a new one
                (if (withAgent != null && !newChat) Agents.latestChat(ctx, withAgent) else null) ?: Mochi.newThread(ctx, withAgent)
            }, { status = "Can't reach Mochi. Is Tailscale on?" }) { newId ->
                thread = newId
                if (withAgent == null) Mochi.setThread(ctx, newId) // an agent's chat never becomes Mochi's current one
                status = ""
                if (sendNow && !initialText.isNullOrBlank()) send(initialText)
            }
        } else if (sendNow && !initialText.isNullOrBlank()) send(initialText) // Home's ask bar and one-tap asks: into the open chat
        if (shared != null) io(scope, { Attachments.load(ctx, shared) }) { a -> if (a != null) files.add(a) }
    }

    // live events for this conversation (and a slow re-read for what calls and the desktop add)
    DisposableEffect(thread) {
        val id = thread
        val l = id?.let {
            Live(ctx, it) { name, data ->
                when (name) {
                    "inference_start", "iteration_start" -> busy = true
                    "text_delta" -> if (data.optString("delta_kind", "text") == "text") {
                        busy = true; streaming += data.optString("delta")
                    }
                    "tool_call" -> { busy = true; steps.add(Step(stepLabel(data.optString("tool_name")), false)) }
                    "tool_result" -> {
                        val i = steps.indexOfLast { !it.done }
                        if (i >= 0) steps[i] = steps[i].copy(done = true)
                    }
                    "chat_done" -> { busy = false; streaming = ""; steps.clear(); reload() }
                    "chat_error" -> {
                        busy = false; streaming = ""; steps.clear()
                        val msg = data.optString("message")
                        if (msg.isNotBlank() && !msg.contains("cancel", ignoreCase = true)) status = msg
                        reload()
                    }
                }
            }.also { it.open() }
        }
        live = l
        reload()
        if (id != null) io(scope, { Mochi.threads(ctx).firstOrNull { it.optString("id") == id } }) { t ->
            t?.optString("title")?.takeIf { it.isNotBlank() }?.let { title = it }
            // an existing chat opened from the list: an agent's stays the agent's; Mochi's becomes the current one
            val owner = Mochi.agentOf(t)
            if (owner != null) agent = owner else if (agent == null) Mochi.setThread(ctx, id)
        }
        onDispose { l?.close() }
    }
    // the app has this chat open: a decision Mochi asks in it keeps waiting for December (not auto-chosen)
    // (only while the chat is on screen: in the background it isn't "open")
    WhileVisible(thread) {
        val id = thread ?: return@WhileVisible
        while (true) {
            io(scope, { Mochi.presence(ctx, id) }) {}
            delay(15_000)
        }
    }
    WhileVisible(thread) {
        while (true) {
            // live replies stream in; the reload only catches what doesn't (voice lines, other devices)
            delay(if (live?.connected == true) 30_000 else 6_000)
            if (!busy || live?.connected != true) reload()
        }
    }
    // follow the reply as it streams (item 0 is the bottom: its end shows, even for a long bubble);
    // not while December has scrolled up to read
    LaunchedEffect(messages.size, streaming.length, steps.size, busy) {
        if (!list.isScrollInProgress && list.firstVisibleItemIndex <= 1) list.scrollToItem(0)
    }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        uris.forEach { u ->
            preparing++
            io(scope, { Attachments.load(ctx, u) }, { preparing-- }) { a -> preparing--; if (a != null && files.size < 4) files.add(a) }
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            preparing++
            io(scope, { Attachments.load(ctx, u) }, { preparing--; status = "Couldn't read that file." }) { a ->
                preparing--
                if (a != null) files.add(a) else status = "That file type or size isn't supported."
            }
        }
    }

    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { said ->
            input = if (input.isBlank()) said else "$input $said"
        }
    }
    // TalkBack hears when a reply starts and when it's in (the text itself streams in silently)
    val view = androidx.compose.ui.platform.LocalView.current
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) view.announceForAccessibility("Mochi is replying")
        else if (wasBusy) view.announceForAccessibility("Mochi replied")
        wasBusy = busy
    }

    Column(Modifier.fillMaxSize().wallpaper(c).systemBarsPadding().imePadding()) {
        // header: back, title, Mochi (thinks while working, talks while writing)
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons2.Back, "Back", c.field, c.ink, 44.dp, onBack)
            val withAgent = agent
            Column(Modifier.weight(1f).padding(horizontal = Space.m)) {
                Text(if (withAgent != null) Agents.display(withAgent, listOfNotNull(agentInfo)) else title,
                    style = Type.title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (withAgent != null) Text(agentInfo?.role?.ifBlank { null } ?: "Mochi's agent", style = Type.small,
                    color = agentInfo?.color ?: c.muted, maxLines = 1)
            }
            // the agent's face (a tap: what it's doing), or Mochi's (a tap: what Mochi is doing)
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) {
                if (withAgent != null) AgentsActivity.open(ctx, withAgent) else MainActivity.home(ctx)
            }.semantics { contentDescription = (withAgent?.let { Agents.display(it, listOfNotNull(agentInfo)) } ?: "Mochi") + ": what it is doing" }) {
                Orb(Modifier.fillMaxSize(), busy = busy, speaking = streaming.isNotEmpty(), tint = agentInfo?.color ?: Color(0xFFFF9A52))
            }
        }
        if (status.isNotEmpty()) Text(status, style = Type.small, color = c.danger,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs))

        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
            contentPadding = PaddingValues(Space.l), verticalArrangement = Arrangement.spacedBy(Space.l, Alignment.Bottom)) {
            // bottom-up: the live reply first (lowest), then the newest messages, then older ones as December scrolls up
            if (busy) item("live") { LiveReply(steps, streaming) }
            val recent = messages.takeLast(shown)
            items(recent.size) { i -> Bubble(recent[recent.size - 1 - i]) }
            if (shown < messages.size) item("older") {
                Text("Loading earlier messages…", style = Type.small, color = c.muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = Space.s))
            }
            if (messages.isEmpty() && !busy) item("empty") {
                Column(Modifier.fillMaxWidth().padding(top = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    val withAgent = agent
                    Orb(Modifier.size(110.dp), tint = agentInfo?.color ?: Color(0xFFFF9A52))
                    if (withAgent != null) {
                        val name = Agents.display(withAgent, listOfNotNull(agentInfo))
                        Text("Talk with $name", style = Type.title, color = c.ink)
                        Text(agentInfo?.description?.substringAfter(". ", agentInfo.description)?.take(160)
                            ?: "Ask $name directly.", style = Type.small, color = c.muted,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    } else {
                        Text("What can I do for you?", style = Type.title, color = c.ink)
                        Text("Type, attach a photo or file, or pick Quick or Deep below.", style = Type.small, color = c.muted)
                    }
                }
            }
        }

        // composer: attachments, mode, field, send / stop (all in thumb reach)
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.s)) {
            // a file on its way: getting it ready on the phone, then a bar with how much is sent
            val up = uploading
            if (preparing > 0 || up != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).glassCard(c, RoundedCornerShape(16.dp))
                .padding(horizontal = Space.m, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (up != null) (if (up < 1f) "Uploading $uploadNames… ${(up * 100).toInt()}%" else "Uploaded: Mochi is reading it")
                    else "Getting the file ready…", style = Type.small, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (up != null && up < 1f) androidx.compose.material3.LinearProgressIndicator(progress = { up },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)), color = c.blueInk, trackColor = c.field)
                else androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp)
                    .clip(RoundedCornerShape(2.dp)), color = c.blueInk, trackColor = c.field)
            }
            if (queue.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(if (paused) "Waiting (you stopped the reply): ${queue.size}" else "Queued: ${queue.size}, sent one by one after the answer",
                    style = Type.small, color = c.muted)
                queue.toList().forEach { q ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.field).padding(start = Space.m, top = Space.xs, bottom = Space.xs, end = Space.xs),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Text(q.text.ifBlank { "(attachment)" }, style = Type.small, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Text("Send now", style = Type.small.copy(fontWeight = Type.strong), color = c.blueInk,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { sendNow(q) }.padding(horizontal = Space.s, vertical = Space.xs))
                        RoundButton(Icons2.Close, "Remove from the queue", c.card, c.ink, 44.dp) { queue.remove(q) }
                    }
                }
            }
            if (files.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                items(files.toList()) { a -> AttachmentChip(a) { files.remove(a) } }
            }
            if (agent == null) ModeChips(mode) { mode = it; Mochi.setMode(ctx, it) }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Box {
                    RoundButton(Icons2.Plus, "Attach photo or file", c.field, c.ink) { attachMenu = true }
                    DropdownMenu(attachMenu, { attachMenu = false }) {
                        DropdownMenuItem({ Text("Photo") }, {
                            attachMenu = false
                            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        })
                        DropdownMenuItem({ Text("File (PDF, text, document)") }, {
                            attachMenu = false; pickFile.launch(arrayOf("*/*"))
                        })
                    }
                }
                Field(input, { input = it }, "Message " + (agent?.let { Agents.display(it, listOfNotNull(agentInfo)) } ?: "Mochi"), Modifier.weight(1f)) {
                    // voice typing with the phone's own speech-to-text (English or Nepali: Settings > Chat)
                    if (input.isBlank()) RoundButton(Icons2.Mic, "Speak a message", c.field, c.ink, 40.dp) {
                        val lang = Mochi.dictationLanguage(ctx)
                        runCatching {
                            dictate.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang)
                                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, if (lang.startsWith("ne")) "बोल्नुहोस्" else "Speak your message"))
                        }.onFailure { status = "This phone has no speech-to-text app (Google's voice typing does it)." }
                    }
                }
                if (busy) {
                    StopButton {
                        paused = queue.isNotEmpty()   // stopping means stop: what is queued waits for December
                        thread?.let { id ->
                            io(scope, { Mochi.cancel(ctx, id) }) { busy = false; streaming = ""; steps.clear(); reload() }
                        }
                    }
                    RoundButton(Icons2.Send, "Queue this message: it is sent after the answer", c.ink, c.bg) { enqueue(input) }
                } else {
                    // on this chat's call: Silent (Mochi answers in text only); otherwise: call Mochi in this chat
                    if (agent != null) {
                        // calls with an agent come later; its chat has no call button
                    } else if (onThisCall) {
                        RoundButton(if (silent) Icons2.Muted else Icons2.Speaker,
                            if (silent) "Silent: Mochi answers in text. Tap for voice" else "Mochi talks. Tap for silent",
                            if (silent) c.ink else c.field, if (silent) c.bg else c.ink) {
                            Call.silent = !Call.silent; silent = Call.silent
                        }
                    } else if (thread != null) {
                        RoundButton(Icons2.Phone, "Call Mochi in this chat", c.field, c.ink) {
                            thread?.let { Mochi.setThread(ctx, it) }
                            HomeTalk.pending = true
                            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        }
                    }
                    app.mochi.phone.ui.AccentButton(Icons2.Send, "Send") { paused = false; send(input) }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: JSONObject) {
    val c = LocalMochi.current
    val user = m.optString("sender") == "user"
    val voice = m.optJSONObject("extraMetadata")?.optString("source") == "voice"
    val raw = m.optString("content").trim().replace(ChatActivity.VOICE_ASK_NOTE, "")
    val attached = ChatActivity.ATTACHMENT.findAll(raw).count()
    val picture = if (user) null else pictureId(raw)
    val text = withoutPicture(raw.replace(ChatActivity.ATTACHMENT, "")).trim()
    val note = if (user) c.onUserBubble.copy(alpha = 0.7f) else c.muted
    val ctx = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    // long-press: copy, share or select part of it (2026-11-22: nothing in a chat could be copied)
    if (selecting) androidx.compose.material3.AlertDialog(onDismissRequest = { selecting = false },
        confirmButton = { androidx.compose.material3.TextButton({ selecting = false }) { Text("Done") } },
        title = { Text("Select text", style = Type.title) },
        text = {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(text, style = Type.body, color = c.ink,
                    modifier = Modifier.heightIn(max = 480.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()))
            }
        })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
      Box {
        Column(Modifier.widthIn(max = 320.dp)
            .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = if (user) 22.dp else 6.dp,
                bottomEnd = if (user) 6.dp else 22.dp))
            .combinedClickable(enabled = text.isNotEmpty(), onClickLabel = null, onLongClickLabel = "Copy, share or select",
                onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true },
                onClick = {})
            .then(if (user) Modifier.background(Brush.linearGradient(listOf(Color(0xFF3B4FD8), Color(0xFF6B4FE0))))
                else Modifier.background(Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x14FFFFFF))))
                    .border(1.dp, Brush.verticalGradient(listOf(Color(0x59C9D2FF), Color(0x12FFFFFF))),
                        RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 6.dp, bottomEnd = 22.dp)))
            .padding(horizontal = Space.l, vertical = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (voice) Text("On a call", style = Type.small, color = note)
            if (attached > 0) Text(if (attached == 1) "1 attachment" else "$attached attachments", style = Type.small, color = note)
            if (text.isNotEmpty()) {
                if (user) Text(text, style = Type.body, color = Color.White) else MarkdownText(text, c.ink)
            }
            if (picture != null) ChatPicture(picture)
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Copy") }, {
                menu = false
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                android.widget.Toast.makeText(ctx, "Copied", android.widget.Toast.LENGTH_SHORT).show()
            })
            DropdownMenuItem({ Text("Share") }, {
                menu = false
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text), null))
            })
            DropdownMenuItem({ Text("Select text") }, { menu = false; selecting = true })
        }
      }
    }
}

/** The reply being written: what Mochi is doing, then the text so far. */
@Composable
private fun LiveReply(steps: List<Step>, text: String) {
    val c = LocalMochi.current
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        if (steps.isNotEmpty()) StepFlow(steps.takeLast(5))
        Box(Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp)).glassCard(c, RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp))
            .padding(horizontal = Space.l, vertical = Space.m)) {
            if (text.isEmpty()) Text("Thinking…", style = Type.body, color = c.muted)
            else MarkdownText("$text▍", c.ink)
        }
    }
}

/** Mochi's steps on this reply as a small flow of nodes: done ones teal with a tick, the current one pulsing cyan. */
@Composable
private fun StepFlow(steps: List<Step>) {
    val c = LocalMochi.current
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "flow")
    val beat by tr.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1200), androidx.compose.animation.core.RepeatMode.Reverse), label = "b")
    Column(Modifier.padding(start = Space.xs)) {
        steps.forEachIndexed { i, s ->
            val col = if (s.done) c.ok else c.live
            Row(Modifier.heightIn(min = 30.dp).drawBehind {
                val x = 9.dp.toPx()
                if (i > 0) drawLine(c.line, Offset(x, 0f), Offset(x, size.height / 2), 1.5.dp.toPx())
                if (i < steps.size - 1) drawLine(c.line, Offset(x, size.height / 2), Offset(x, size.height), 1.5.dp.toPx())
                val y = size.height / 2
                if (!s.done) drawCircle(col.copy(alpha = 0.35f * beat), (8f + 5f * beat).dp.toPx(), Offset(x, y))
                drawCircle(col, 4.5.dp.toPx(), Offset(x, y))
            }, verticalAlignment = Alignment.CenterVertically) {
                Text(if (s.done) "✓  ${s.label}" else "${s.label}…", style = Type.small, color = if (s.done) c.muted else c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 26.dp))
            }
        }
    }
}

@Composable
private fun ModeChips(mode: String, onPick: (String) -> Unit) {
    val c = LocalMochi.current
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        for ((key, label) in listOf("quick" to "Quick", "normal" to "Normal", "deep" to "Deep")) {
            val on = mode == key
            Box(Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp)).background(if (on) c.ink else c.field)
                .clickable(role = Role.RadioButton) { onPick(key) }
                .semantics { selected = on; contentDescription = "$label mode" }
                .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                Text(label, style = Type.small.copy(fontWeight = if (on) Type.strong else null),
                    color = if (on) c.bg else c.ink)
            }
        }
    }
}

@Composable
private fun AttachmentChip(a: Attachment, onRemove: () -> Unit) {
    val c = LocalMochi.current
    Row(Modifier.clip(RoundedCornerShape(16.dp)).background(c.field).padding(Space.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        val thumb = a.thumb
        if (thumb != null) Image(thumb.asImageBitmap(), a.name, Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)))
        else Text(a.name, style = Type.small, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 140.dp).padding(start = Space.s))
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = onRemove)
            .semantics { contentDescription = "Remove ${a.name}" }, contentAlignment = Alignment.Center) {
            LineIcon(Icons2.Close, c.muted, 16.dp)
        }
    }
}
