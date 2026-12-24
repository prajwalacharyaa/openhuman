package app.mochi.phone

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.mochi.phone.ui.Look
import org.json.JSONObject

/**
 * The app's main screen (2026-12-24): Mochi's web page in its phone form (tiny-setup web-ui-src, lib/native.js), so the
 * app and the page always have the same things, and a change to the page reaches the phone with no app update.
 * The phone gives the page what only it can do: calls, the fingerprint, updates, permissions, the phone's own screens.
 *
 * The page asks through `MochiApp`, which Android only puts on this server's own https address, and only the page itself
 * (no frame inside it) is listened to. The page never gets Mochi's token or a key, and a fingerprint is only ever
 * checked here: the page learns yes or no.
 */
object Shell {
    /** The page can't be reached: the app shows its own screen (vault, server address) instead. */
    var failed by mutableStateOf("")
    /** The page opened something by itself (by voice, or a tap): the phone's own screen over it steps aside. */
    var moved by mutableStateOf(0)
    var web: WebView? = null
        private set
    var files: ValueCallback<Array<Uri>>? = null
    var pickFiles: ((Intent) -> Unit)? = null
    var open: ((String, String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var page: JavaScriptReplyProxy? = null
    private var wanted: JSONObject? = null // a place asked for before the page was there
    private var sentPhone = ""
    private var sentCall = ""
    private var update: JSONObject? = null
    private var progress = 0
    private var busy = false
    private var lookedAt = 0L

    /** Plain http only for the test on an emulator (its own debug build, its own fake page). */
    private fun origin(host: String) = if (BuildConfig.DEBUG && host.startsWith("10.0.2.2")) "http://$host" else "https://$host"

    fun go(to: String, path: String = "") {
        val m = JSONObject().put("go", JSONObject().put("to", to).put("path", path))
        if (page == null) wanted = m else say(m)
    }

    private fun say(m: JSONObject) = main.post { runCatching { page?.postMessage(m.toString()) } }.let { }

    fun keyboard(up: Boolean) = say(JSONObject().put("keys", up))

    /** Back: the page first (a sheet, a paper, one place up); true from [done] when it had nothing to go back to. */
    fun back(done: (Boolean) -> Unit) {
        val w = web ?: return done(true)
        w.evaluateJavascript("window.mochiBack?mochiBack():null") { r ->
            when {
                r == "true" -> done(false)
                r == "null" && w.canGoBack() -> { w.goBack(); done(false) } // a file or the sign-in page: not Mochi's page
                else -> done(true)
            }
        }
    }

    fun reload(c: Context) {
        failed = ""
        page = null
        sentPhone = ""; sentCall = ""
        val url = origin(Mochi.host(c)) + "/"
        if (web?.url == null) web?.loadUrl(url) else web?.reload()
    }

    fun drop() { web?.destroy(); web = null; page = null; files = null; pickFiles = null; open = null }

    @SuppressLint("SetJavaScriptEnabled")
    fun view(a: Activity): WebView = WebView(a).apply {
        // a page in a view "as tall as its content" gets a screen height of nothing (100vh): the notifications and the call
        // strip shrank to a line (phone-v143, 2026-12-24)
        layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
        val host = Mochi.host(a)
        val home = origin(host)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setSupportMultipleWindows(false)
        settings.textZoom = (a.resources.configuration.fontScale * 100).toInt().coerceIn(85, 130) // the phone's text size, as far as the page fits
        isVerticalScrollBarEnabled = false
        overScrollMode = WebView.OVER_SCROLL_NEVER
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, "MochiApp", setOf(home)) { _, message, _, isMainFrame, reply ->
                if (isMainFrame) runCatching { take(a, JSONObject(message.data ?: "{}"), reply) }
                    .onFailure { Crashes.note(a, "page: ${it.javaClass.simpleName}") }
            }
        } else failed = "Update “Android System WebView” in the Play Store, then open Mochi again"
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                files?.onReceiveValue(null)
                files = cb
                val pick = pickFiles ?: return false
                pick(p.createIntent().apply {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                    // a list such as ".pdf,.csv" isn't a type Android knows: any file, and the page checks it
                    if (type == null || !type!!.contains('/')) type = "*/*"
                })
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            // this server's page stays here; everything else opens in the phone's browser, only when December tapped it
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.toString().startsWith("$home/")) return false
                if (r.hasGesture() && r.url.scheme in setOf("https", "http", "mailto"))
                    runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return true
            }
            // nothing on onPageStarted: Android may say it after the page's own "hello", and the phone then forgot the page
            // (seen on the emulator, 2026-12-24). Each new page says hello and takes the old one's place.
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) failed = "The server doesn’t answer"
            }
            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, res: WebResourceResponse) {
                if (r.isForMainFrame && res.statusCode >= 500) failed = "The server answered with an error (${res.statusCode})"
            }
            override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean {
                // Android took the page's memory back: the screen is made again instead of the app closing
                Crashes.note(a, "page: Android ended it (${if (d.didCrash()) "crash" else "memory"})")
                drop(); a.recreate(); return true
            }
        }
        setDownloadListener { url, _, disposition, mime, _ ->
            if (!url.startsWith("$home/")) return@setDownloadListener
            val name = URLUtil.guessFileName(url, disposition, mime)
            runCatching {
                a.getSystemService(DownloadManager::class.java).enqueue(DownloadManager.Request(Uri.parse(url))
                    .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url).orEmpty()).setTitle(name).setMimeType(mime)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name))
            }.onSuccess { toast(a, "Saving $name to Downloads") }.onFailure { toast(a, "That file couldn't be saved") }
        }
        web = this
        if (host.isNotBlank()) loadUrl("$home/")
    }

    private fun toast(c: Context, t: String) = android.widget.Toast.makeText(c, t, android.widget.Toast.LENGTH_LONG).show()

    /** What the page asked for. A fixed list: anything else is left alone. */
    private fun take(a: Activity, m: JSONObject, reply: JavaScriptReplyProxy) {
        val id = m.optInt("id")
        fun answer(error: String? = null, more: JSONObject = JSONObject()) {
            if (id > 0) say(more.put("id", id).apply { if (error != null) put("error", error) })
        }
        fun finger(why: String, then: () -> Unit) = AppLock.ask(a, why) { e -> if (e == null) { AppLock.passed(); then() } else answer(e) }
        when (m.optString("do")) {
            "hello" -> {
                page = reply; failed = ""; sentPhone = ""; sentCall = ""
                tick(a)
                wanted?.let { say(it); wanted = null }
                if (System.currentTimeMillis() - lookedAt > 30 * 60_000L) look(a) {}
            }
            "place" -> moved++
            "call" -> {
                val agent = m.optString("agent").ifEmpty { null }
                val thread = m.optString("thread").ifEmpty { null }
                when {
                    Call.active -> if (Call.agent != agent) Call.switchTo(agent)
                    // with the microphone allowed the call starts under the page; else the call screen asks for it
                    a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED ->
                        a.startForegroundService(Intent(a, CallService::class.java).putExtra(CallActivity.EXTRA_AGENT, agent)
                            .putExtra(CallActivity.EXTRA_THREAD, thread))
                    else -> a.startActivity(Intent(a, CallActivity::class.java).putExtra(CallActivity.EXTRA_ANSWER, true)
                        .putExtra(CallActivity.EXTRA_AGENT, agent).putExtra(CallActivity.EXTRA_THREAD, thread))
                }
            }
            "hangup" -> Call.end()
            "mute" -> if (Call.active) { if (Call.frozen) Call.unfreeze() else Call.muted = !Call.muted; MochiWidget.update(a, force = true) }
            "sound" -> when { // speaker, earpiece, text only: the same round as on the call screen
                Call.silent -> { Call.silent = false; Call.setSpeaker(true) }
                Call.speaker -> Call.setSpeaker(false)
                else -> Call.silent = true
            }
            "text" -> m.optString("text").trim().take(4000).let { if (it.isNotEmpty()) Call.typed(it) }
            "point" -> Call.point(m.optBoolean("on"))
            "camera" -> CallCamera.toggle()
            "callscreen" -> if (Call.active) a.startActivity(Intent(a, CallActivity::class.java))
            "open" -> open?.invoke(m.optString("screen"), m.optString("arg"))
            "access" -> Access.turnOn(a, m.optString("what"))
            "theme" -> Look.fromPage(a, m)
            "finger" -> finger(m.optString("why").take(60).ifEmpty { "Mochi" }) { answer() }
            "lock" -> if (!AppLock.available(a)) answer("Set a screen lock on this phone first.")
                else finger(if (m.optBoolean("on")) "Ask for this when Mochi opens" else "Turn the app lock off") {
                    AppLock.setEnabled(a, m.optBoolean("on")); answer(); tick(a)
                }
            "look" -> look(a) { answer(it, JSONObject().put("found", update != null)) }
            "update" -> install(a) { answer(it) }
        }
        tick(a)
    }

    private fun look(a: Activity, done: (String?) -> Unit) {
        lookedAt = System.currentTimeMillis()
        Thread {
            val r = runCatching { Updater.available(a) }
            main.post { if (r.isSuccess) update = r.getOrNull(); tick(a); done(if (r.isSuccess) null else "The server didn’t answer. Is Tailscale on?") }
        }.start()
    }

    private fun install(a: Activity, done: (String?) -> Unit) {
        val info = update ?: return done("This is already the newest version.")
        if (busy) return done("It is already on its way.")
        if (!Updater.allowed(a)) {
            runCatching { a.startActivity(Updater.allowIntent(a)) }
            return done("Allow Mochi to install updates here, then press Update once more.")
        }
        busy = true; progress = 0
        Thread {
            val error = runCatching { Updater.install(a, info) { p -> progress = (p * 100).toInt() } }.exceptionOrNull()
            main.post { busy = false; progress = 0; done(error?.let { "The update didn’t work: ${it.message ?: "no reason given"}" }) }
        }.start()
    }

    /** Tells the page what changed on the phone or in the call. Looked at often, sent only when it is different. */
    fun tick(c: Context) {
        if (page == null) return
        val phone = JSONObject().put("version", Updater.current(c)).put("update", update ?: JSONObject.NULL).put("progress", progress)
            .put("lock", AppLock.enabled(c)).put("canLock", AppLock.available(c)).put("vaultKey", VaultUnlock.enrolled(c))
            .put("host", Mochi.host(c)).put("connected", RingService.connected).put("access", Access.list(c))
        val m = JSONObject().put("phone", phone)
        if (m.toString() != sentPhone) { sentPhone = m.toString(); say(m) }
        call()
    }

    fun call() {
        if (page == null) return
        val c = if (!Call.active) JSONObject.NULL else {
            val said = Call.said.toList().filter { it.role != "system" }
            val mine = said.indexOfLast { it.role == "user" }
            val last = said.lastOrNull()
            JSONObject().put("agent", Call.agent ?: "")
                .put("state", when { Call.resting -> "Resting. Say something, or press Unmute"; Call.frozen -> "Frozen. Press Unmute"
                    Call.status.contains("connect", true) || Call.status.startsWith("Checking") -> Call.status; else -> "" })
                .put("speaking", Call.talking()).put("busy", false).put("muted", Call.muted || Call.frozen)
                .put("sound", when { Call.silent -> "Text only"; Call.speaker -> "Speaker"; else -> "Earpiece" })
                .put("camera", CallCamera.open).put("turn", mine).put("me", said.getOrNull(mine)?.text ?: "")
                .put("it", if (last != null && last.role != "user") last.text else "")
        }
        val why = Call.endReason
        val m = JSONObject().put("call", c)
        if (m.toString() == sentCall) return
        // why it ended, when December didn't end it
        if (c == JSONObject.NULL && sentCall.contains("\"agent\"") && why.isNotBlank() && why != "You hung up" && !why.startsWith("Hung up"))
            say(JSONObject().put("say", "The call ended: $why"))
        sentCall = m.toString()
        say(m)
    }
}
