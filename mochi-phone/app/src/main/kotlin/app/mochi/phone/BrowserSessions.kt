package app.mochi.phone

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.Glass
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Phase
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.StateDot
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.WhileVisible
import app.mochi.phone.ui.glassCard
import app.mochi.phone.ui.io
import app.mochi.phone.ui.wallpaper
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Mochi's browser (2026-12-06): the browser sessions running on the server, one row each. A tap opens the session live
 * in the app; ↗ opens the same live page in the phone's own browser (Chrome); ✕ closes the session after a yes, like
 * force-closing a tab. The server runs one session at a time today, so the list is that one or "No sessions running".
 */
@Composable
internal fun BrowserSessionsScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    var ending by remember { mutableStateOf<JSONObject?>(null) }
    var watchers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var unwatching by remember { mutableStateOf<String?>(null) }
    fun list(o: JSONObject) = o.optJSONArray("watchers")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
    // the list, every 2 s while this page is open
    WhileVisible {
        while (true) {
            io(this, { LiveBrowser.get(ctx, "/live/status") }, { error = "Can't reach the server: is Tailscale on?" }) { st ->
                error = ""
                // 2026-12-12: the laptop's browser too (it stays open there after a task): a row of its own, Close only
                val lap = st.optJSONObject("laptop")?.takeIf { st.optString("where") != "laptop" || !st.optBoolean("active") }
                    ?.put("kind", "laptop")
                sessions = listOfNotNull(st.takeIf { it.optBoolean("active") }, lap)
            }
            io(this, { LiveBrowser.get(ctx, "/live/watchers") }, { }) { watchers = list(it) }
            delay(2_000)
        }
    }
    Column(Modifier.fillMaxSize().wallpaper(c).systemBarsPadding().padding(horizontal = Space.l)) {
        Row(Modifier.fillMaxWidth().padding(vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            Text("Mochi's browser", style = Type.display, color = c.ink, modifier = Modifier.weight(1f))
            Box(Modifier.size(44.dp).clip(CircleShape).glassCard(c, CircleShape).clickable(role = Role.Button, onClick = close)
                .semantics { contentDescription = "Close" }, contentAlignment = Alignment.Center) { LineIcon(Icons2.Close, c.ink, 20.dp) }
        }
        when {
            error.isNotEmpty() -> Text(error, style = Type.body, color = c.danger, modifier = Modifier.padding(vertical = Space.l))
            sessions == null -> Text("Looking…", style = Type.body, color = c.muted, modifier = Modifier.padding(vertical = Space.l))
            sessions!!.isEmpty() -> Glass(Modifier.fillMaxWidth().padding(top = Space.s)) {
                Text("No sessions running", style = Type.title, color = c.ink)
                Text("When Mochi browses (after you approve it), the session shows here live.", style = Type.small, color = c.muted)
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(top = Space.s)) {
                sessions!!.forEach { s -> SessionRow(s, open = { LiveBrowser.open(ctx) },
                    outside = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LiveBrowser.pageUrl(ctx)))) },
                    end = { ending = s }) }
            }
        }
        // the pages Mochi checks for something new (mochi-browse watcher-add): plain code on the server, no AI
        if (watchers.isNotEmpty()) {
            Text("WATCHING", style = Type.small.copy(fontWeight = Type.strong), color = c.muted,
                modifier = Modifier.padding(top = Space.l, bottom = Space.s))
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                watchers.forEach { w ->
                    Glass(Modifier.fillMaxWidth(), padding = Space.m) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            StateDot(if (w.optString("error").isNotBlank()) Phase.Needs else Phase.Live)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(w.optString("name"), style = Type.title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val last = w.optLong("last_check").takeIf { it > 0 }?.let {
                                    java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(it * 1000)) }
                                Text(listOf("every ${w.optInt("every")} min",
                                    if (w.optString("then") == "call") "calls you" else "tells you",
                                    last?.let { "checked $it" } ?: "not checked yet",
                                    w.optString("error")).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = Type.small, color = if (w.optString("error").isNotBlank()) c.danger else c.muted,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            RowButton(Icons2.Open, "Open the page", c.ink) {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(w.optString("url"))))
                            }
                            RowButton(Icons2.Close, "Stop watching", c.danger) { unwatching = w.optString("name") }
                        }
                    }
                }
            }
        }
    }
    unwatching?.let { name ->
        AlertDialog(onDismissRequest = { unwatching = null },
            title = { Text("Stop watching $name?") },
            text = { Text("Mochi stops checking this page for new things.") },
            confirmButton = { TextButton({
                unwatching = null
                io(scope, { LiveBrowser.post(ctx, "/live/watchers", JSONObject().put("remove", name)) },
                    { error = "Couldn't stop it: ${Room.friendly(it)}" }) { watchers = list(it) }
            }) { Text("Stop", color = c.danger) } },
            dismissButton = { TextButton({ unwatching = null }) { Text("Keep it") } })
    }
    ending?.let { s ->
        AlertDialog(onDismissRequest = { ending = null },
            title = { Text("Close this session?") },
            text = { Text(if (s.optString("kind") == "laptop") "Mochi's browser on your laptop closes now, every tab (its logins stay saved)."
                else "Mochi's browser on ${s.optString("site").ifBlank { "this page" }} closes now, whatever it was doing.") },
            confirmButton = { TextButton({
                ending = null
                val path = if (s.optString("kind") == "laptop") "/live/laptop-close" else "/live/stop"
                io(scope, { LiveBrowser.post(ctx, path) }, { error = "Couldn't close it: ${Room.friendly(it)}" }) { sessions = sessions?.filter { it !== s } }
            }) { Text("Close it", color = c.danger) } },
            dismissButton = { TextButton({ ending = null }) { Text("Keep it") } })
    }
}

@Composable
private fun SessionRow(s: JSONObject, open: () -> Unit, outside: () -> Unit, end: () -> Unit) {
    val c = LocalMochi.current
    if (s.optString("kind") == "laptop") return LaptopRow(s, end)
    val pending = s.optString("status") == "pending"
    val laptop = s.optString("where") == "laptop"   // no live view of the laptop's browser: Close only
    val yours = s.optString("turn").isNotBlank()
    Glass(Modifier.fillMaxWidth(), padding = Space.m, onClick = if (pending || laptop) null else open) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            StateDot(when { pending -> Phase.Needs; yours -> Phase.Needs; else -> Phase.Live })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.optString("site").ifBlank { s.optString("purpose").ifBlank { "Mochi's browser" } }, style = Type.title, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val left = s.optInt("left_s")
                Text(listOf(
                    when { pending -> "waiting for your approval"; yours -> "your turn: " + s.optString("ask").ifBlank { "take over" }; else -> "Mochi is browsing" },
                    s.optString("purpose").takeIf { it.isNotBlank() && it != s.optString("site") } ?: "",
                    if (left > 0) "${left / 60} min left" else "").filter { it.isNotBlank() }.joinToString(" · "),
                    style = Type.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!pending && !laptop) RowButton(Icons2.Open, "Open in your phone's browser", c.ink, outside)
            RowButton(Icons2.Close, "Close this session", c.danger, end)
        }
    }
}

/** Mochi's browser on the laptop, open with no task (or December's after "open X for me"): its tabs, and Close. */
@Composable
private fun LaptopRow(s: JSONObject, end: () -> Unit) {
    val c = LocalMochi.current
    val tabs = s.optJSONArray("tabs")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
    Glass(Modifier.fillMaxWidth(), padding = Space.m) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            StateDot(Phase.Live)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Laptop browser", style = Type.title, color = c.ink, maxLines = 1)
                Text(listOf(if (s.optBoolean("mochi")) "Mochi is using it" else if (s.optBoolean("visible")) "open on your laptop" else "open, hidden",
                    if (tabs.size == 1) "1 tab" else "${tabs.size} tabs").joinToString(" · "), style = Type.small, color = c.muted)
                tabs.forEach { t ->
                    Text(t.optString("title").ifBlank { t.optString("url") }, style = Type.small, color = c.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            RowButton(Icons2.Close, "Close the laptop browser", c.danger, end)
        }
    }
}

@Composable
private fun RowButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    val c = LocalMochi.current
    Box(Modifier.size(44.dp).clip(CircleShape).background(c.field).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { LineIcon(icon, tint, 20.dp) }
}
