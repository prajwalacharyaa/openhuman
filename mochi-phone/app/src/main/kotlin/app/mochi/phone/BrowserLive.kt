package app.mochi.phone

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.wallpaper
import app.mochi.phone.ui.MochiTheme
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.io
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Mochi's browser on the server, live on the phone (2026-11-29): watch what it does, take over to tap and type, and
 * do what only December can (a login, a password) when Mochi asks. Everything goes to the server's approval
 * listener (:8449), which answers only December's own Tailscale login; what December types goes straight into the
 * page there and is never logged, kept, or shown to Mochi's AI (the server enforces that, not this app).
 */
object LiveBrowser {
    /** The last browser state the server sent (the /events "browser" event): drives the home-screen strip. */
    var state by mutableStateOf(JSONObject())

    private fun base(c: Context) = "https://${Mochi.host(c)}:8449"

    private fun call(c: Context, req: Request.Builder): JSONObject =
        Mochi.http.newCall(req.header("Authorization", "Bearer ${Mochi.token(c)}").build()).execute().use { r ->
            val text = r.body?.string() ?: ""
            if (!r.isSuccessful) throw IllegalStateException(
                runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "HTTP ${r.code}")
            runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        }

    fun get(c: Context, path: String) = call(c, Request.Builder().url(base(c) + path))
    fun post(c: Context, path: String, body: JSONObject = JSONObject()) = call(c, Request.Builder().url(base(c) + path)
        .post(body.toString().toRequestBody("application/json".toMediaType())))

    /** The page as it is now, or null (no task, or the picture didn't come). */
    fun frame(c: Context): Bitmap? =
        Mochi.http.newCall(Request.Builder().url(base(c) + "/live/frame")
            .header("Authorization", "Bearer ${Mochi.token(c)}").build()).execute().use { r ->
            if (!r.isSuccessful) null else r.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }

    /** A screenshot Mochi put in a chat, or null (kept 7 days on the server). Blocking. */
    fun picture(c: Context, id: String): ByteArray? =
        Mochi.http.newCall(Request.Builder().url(base(c) + "/live/shot/$id")
            .header("Authorization", "Bearer ${Mochi.token(c)}").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes() else if (r.code == 404) null else throw IllegalStateException("HTTP ${r.code}")
        }

    /** The live page: the same one `mochi-phone show-browser` opens (the server's approval listener, :8449). */
    fun pageUrl(c: Context) = base(c) + "/live"

    fun open(c: Context) = c.startActivity(Intent(c, BrowserLiveActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
}

class BrowserLiveActivity : ComponentActivity() {
    private var web: android.webkit.WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // a login page may be on screen: no screenshots, no picture in the recent-apps list
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            MochiTheme {
                // 2026-12-03: the full live page (the same one a laptop opens: moving picture, tap, type, keyboard,
                // logins) inside the app; the picture view stays as "Simple view", and takes over if the page fails
                var simple by remember { mutableStateOf(false) }
                if (simple) LiveScreen { finish() }
                else LivePage(LiveBrowser.pageUrl(this), { web = it }, { simple = true }) { finish() }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }
}

/**
 * The server's live browser page (`/live` on :8449, December's own Tailscale login only) in a web view that stays on
 * that one address: any other link opens nowhere. No file or content access; nothing from it is kept by the app.
 */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LivePage(url: String, created: (android.webkit.WebView) -> Unit, simple: () -> Unit, close: () -> Unit) {
    val c = LocalMochi.current
    val host = android.net.Uri.parse(url).host
    var failed by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().wallpaper(c).systemBarsPadding()) {
        // back, the site, and the page's layout: phone or laptop (the live page keeps the choice) (2026-12-06)
        val ctx = LocalContext.current
        var web by remember { mutableStateOf<android.webkit.WebView?>(null) }
        var laptop by remember { mutableStateOf(ctx.getSharedPreferences("mochi", Context.MODE_PRIVATE).getBoolean("live_laptop", false)) }
        var site by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { while (true) { runCatching { withContext(Dispatchers.IO) { LiveBrowser.get(ctx, "/live/status") } }
            .getOrNull()?.let { site = it.optString("site").ifBlank { it.optString("purpose") } }; delay(5_000) } }
        fun setView(want: Boolean) {
            laptop = want
            ctx.getSharedPreferences("mochi", Context.MODE_PRIVATE).edit().putBoolean("live_laptop", want).apply()
            web?.evaluateJavascript("try{ if (laptop !== $want) document.getElementById('view').click(); }catch(e){}", null)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            app.mochi.phone.ui.RoundButton(app.mochi.phone.ui.Icons2.Back, "Back", c.field, c.ink, 44.dp) { close() }
            Column(Modifier.weight(1f)) {
                Text(site.ifBlank { "Mochi's browser" }, style = Type.title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Live", style = Type.small, color = c.ok)
            }
            // the layout switch: two halves of one pill
            Row(Modifier.clip(RoundedCornerShape(4.dp)).background(c.field)) {
                listOf(false to "Phone", true to "Laptop").forEach { (v, label) ->
                    Text(label, style = Type.small.copy(fontWeight = Type.strong), color = if (laptop == v) androidx.compose.ui.graphics.Color(0xFF19171C) else c.ink,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(if (laptop == v) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable(role = Role.Button) { setView(v) }.padding(horizontal = 14.dp, vertical = 10.dp))
                }
            }
        }
        if (failed.isNotEmpty()) {
            Text("The live page didn't open ($failed): showing the simple view.", style = Type.small, color = c.muted,
                modifier = Modifier.padding(Space.m))
            LaunchedEffect(failed) { delay(1500); simple() }
        }
        androidx.compose.ui.viewinterop.AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { ctx ->
            android.webkit.WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mediaPlaybackRequiresUserGesture = false
                settings.setSupportMultipleWindows(false)
                webViewClient = object : android.webkit.WebViewClient() {
                    // the layout chosen in the app, applied once the live page is ready
                    override fun onPageFinished(view: android.webkit.WebView, u: String?) {
                        view.evaluateJavascript("try{ if (laptop !== $laptop) document.getElementById('view').click(); }catch(e){}", null)
                    }
                    override fun shouldOverrideUrlLoading(view: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                        req.url.host != host   // only the server's own page; nothing else opens in here
                    override fun onReceivedError(view: android.webkit.WebView, req: android.webkit.WebResourceRequest,
                                                 err: android.webkit.WebResourceError) {
                        if (req.isForMainFrame) failed = err.description?.toString() ?: "no answer"
                    }
                    override fun onReceivedHttpError(view: android.webkit.WebView, req: android.webkit.WebResourceRequest,
                                                     res: android.webkit.WebResourceResponse) {
                        if (req.isForMainFrame && res.statusCode >= 400) failed = "HTTP ${res.statusCode}"
                    }
                }
                created(this); web = this
                loadUrl(if ("?" in url) "$url&app=1" else "$url?app=1")   // the page's compact layout, inside the app
            }
        })
    }
}

@Composable
private fun LiveScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var st by remember { mutableStateOf(JSONObject()) }
    var pic by remember { mutableStateOf<Bitmap?>(null) }
    var note by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var hide by remember { mutableStateOf(true) }
    var keeping by remember { mutableStateOf(false) }
    // the page about every 0.7 s while this screen is open (nothing is fetched otherwise)
    LaunchedEffect(Unit) {
        while (true) {
            val got = withContext(Dispatchers.IO) {
                runCatching { LiveBrowser.get(ctx, "/live/status") to LiveBrowser.frame(ctx) }.getOrNull()
            }
            if (got != null) { st = got.first; got.second?.let { pic = it } }
            if (got != null && !got.first.optBoolean("active")) { note = "Mochi isn't browsing now."; pic = null }
            delay(700)
        }
    }
    val active = st.optBoolean("active")
    val turn = st.optString("turn").takeIf { it.isNotBlank() && it != "null" }
    fun act(path: String, body: JSONObject = JSONObject(), then: () -> Unit = {}) =
        io(scope, { LiveBrowser.post(ctx, path, body) }, { note = it.message ?: "failed" }) { note = ""; then() }

    Column(Modifier.fillMaxSize().wallpaper(c).systemBarsPadding().verticalScroll(rememberScrollState())
        .padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (active) "Mochi's browser · " + st.optString("site").ifBlank { "starting" } else "Mochi's browser",
                    style = Type.title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(st.optString("purpose").ifBlank { note }, style = Type.small, color = c.muted, maxLines = 2)
            }
            TextButton(close) { Text("Close") }
        }
        if (turn == "mochi-asked") Text("Mochi asks: " + st.optString("ask"), style = Type.body,
            color = c.amberInk, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(c.amberBg)
                .padding(Space.m))
        pic?.let { bmp ->
            Image(bmp.asImageBitmap(), "The page in Mochi's browser", contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height).clip(RoundedCornerShape(8.dp))
                    .pointerInput(turn) {
                        detectTapGestures { p ->
                            if (turn == null) { note = "Tap Take over first, then tap the page."; return@detectTapGestures }
                            act("/live/tap", JSONObject().put("x", p.x / size.width).put("y", p.y / size.height))
                        }
                    })
        }
        if (!active) return@Column
        if (turn == null) {
            Pill("Take over", true, Modifier.fillMaxWidth()) { act("/live/turn", JSONObject().put("action", "take")) }
            Text("Watching. Take over to tap and type yourself; Mochi waits until you give it back.",
                style = Type.small, color = c.muted)
        } else {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Type into the page (tap a field first)") },
                visualTransformation = if (hide) PasswordVisualTransformation() else VisualTransformation.None)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Pill("Send", true, Modifier.weight(1f)) {
                    val t = text; text = ""
                    act("/live/type", JSONObject().put("text", t))
                }
                Pill("Send + Enter", false, Modifier.weight(1f)) {
                    val t = text; text = ""
                    act("/live/type", JSONObject().put("text", t).put("enter", true))
                }
                Pill(if (hide) "Show" else "Hide", false, Modifier.weight(0.7f)) { hide = !hide }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                for ((label, key) in listOf("Tab" to "Tab", "⌫" to "Backspace", "Enter" to "Enter")) {
                    Pill(label, false, Modifier.weight(1f)) { act("/live/key", JSONObject().put("key", key)) }
                }
                Pill("↑", false, Modifier.weight(0.7f)) { act("/live/scroll", JSONObject().put("dy", -600)) }
                Pill("↓", false, Modifier.weight(0.7f)) { act("/live/scroll", JSONObject().put("dy", 600)) }
            }
            Pill("Keep this login", false, Modifier.fillMaxWidth()) { keeping = true }
            Pill(if (turn == "mochi-asked") "Done: back to Mochi" else "Give back to Mochi", true, Modifier.fillMaxWidth()) {
                act("/live/turn", JSONObject().put("action", "done"))
            }
            Text("What you type goes straight into the page: the server never logs or keeps it, and Mochi doesn't see it.",
                style = Type.small, color = c.muted)
        }
        Pill("Stop browsing", false, Modifier.fillMaxWidth()) { act("/live/stop") { note = "Stopped." } }
        if (note.isNotBlank()) Text(note, style = Type.small, color = c.danger)
    }
    if (keeping) {
        var name by remember { mutableStateOf(st.optString("site")) }
        AlertDialog(onDismissRequest = { keeping = false },
            title = { Text("Keep this login?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text("The site's login (not your password) is kept on the server, inside the encrypted vault, and put " +
                        "back when Mochi opens this site again.", style = Type.small)
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
                }
            },
            confirmButton = { TextButton({ keeping = false; act("/live/keep", JSONObject().put("name", name)) { note = "Kept." } }) { Text("Keep") } },
            dismissButton = { TextButton({ keeping = false }) { Text("Cancel") } })
    }
}

/** Home screen: shown while Mochi's server browser is open. */
@Composable
fun BrowsingStrip() {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val s = LiveBrowser.state
    if (!s.optBoolean("active")) return
    val asked = s.optString("turn") == "mochi-asked"
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(if (asked) c.amberBg else c.violetBg)
        .clickable(role = Role.Button) { LiveBrowser.open(ctx) }.padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Column(Modifier.weight(1f)) {
            Text(if (asked) "Mochi needs you in the browser" else "Mochi is browsing",
                style = Type.small.copy(fontWeight = Type.strong), color = if (asked) c.amberInk else c.violetInk)
            Text(if (asked) s.optString("ask") else s.optString("site").ifBlank { s.optString("purpose") },
                style = Type.small, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("Watch ›", style = Type.small, color = if (asked) c.amberInk else c.violetInk)
    }
}

/** Settings > Browser: the logins the server browser keeps; rename or remove each, or forget them all. */
@Composable
fun KeptLogins() {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val scope = rememberCoroutineScope()
    var kept by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var note by remember { mutableStateOf("…") }
    var renaming by remember { mutableStateOf<JSONObject?>(null) }
    fun load(got: JSONObject) {
        val a = got.optJSONArray("kept")
        kept = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }
        note = if (kept.isEmpty()) "No logins kept on the server browser." else ""
    }
    fun change(body: JSONObject) = io(scope, { LiveBrowser.post(ctx, "/live/kept", body) }, { note = it.message ?: "failed" }) { load(it) }
    LaunchedEffect(Unit) { io(scope, { LiveBrowser.get(ctx, "/live/kept") }, { note = "Couldn't check: ${it.message}" }) { load(it) } }
    if (note.isNotBlank()) Text(note, style = Type.small, color = c.muted)
    for (k in kept) {
        val site = k.optString("site")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Column(Modifier.weight(1f)) {
                Text(k.optString("name"), style = Type.body, color = c.ink)
                val saved = android.text.format.DateFormat.format("d MMM yyyy", k.optLong("saved") * 1000)
                val ends = k.optLong("expires").takeIf { it > 0 }?.let {
                    " · until " + android.text.format.DateFormat.format("d MMM", it * 1000) } ?: ""
                Text("$site · kept $saved$ends", style = Type.small, color = c.muted)
            }
            TextButton({ renaming = k }) { Text("Rename") }
            TextButton({ change(JSONObject().put("action", "forget").put("site", site)) }) { Text("Remove") }
        }
    }
    if (kept.isNotEmpty()) Pill("Forget all kept logins", false, Modifier.fillMaxWidth()) {
        change(JSONObject().put("action", "forget-all"))
    }
    renaming?.let { k ->
        var name by remember(k) { mutableStateOf(k.optString("name")) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({
                renaming = null
                change(JSONObject().put("action", "rename").put("site", k.optString("site")).put("name", name))
            }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } })
    }
}
