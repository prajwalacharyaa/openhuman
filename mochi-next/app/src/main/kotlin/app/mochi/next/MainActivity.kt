package app.mochi.next

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The app itself holds only the sign-in screen and the link to the server. The menu, the agents and every other
 * screen are fetched from the user's own server on first run and kept on the phone (so later starts are instant).
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private val io = Executors.newFixedThreadPool(3)
    private var pending: Pair<String, String>? = null
    private var uiLoaded = false
    private var rel: Updater.Rel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cfg.init(this)
        val bg = Color.parseColor("#1A0F1F")
        window.statusBarColor = bg; window.navigationBarColor = bg
        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        // targetSdk 35 draws behind the status and navigation bars: keep the page below the status bar and above the keyboard
        root.setOnApplyWindowInsetsListener { v, ins ->
            val b = ins.getInsets(WindowInsets.Type.systemBars()); val k = ins.getInsets(WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, k.bottom))
            WindowInsets.CONSUMED
        }
        web = WebView(this).apply { setBackgroundColor(bg) }
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        with(web.settings) {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = true; allowContentAccess = false
            @Suppress("DEPRECATION") allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION") allowUniversalAccessFromFileURLs = false
            setSupportZoom(false)
        }
        web.addJavascriptInterface(Bridge(), "MochiNative")
        web.webViewClient = object : WebViewClient() {
            // nothing outside the app's own files or the user's own server is ever opened in this page
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val u = r.url.toString()
                return !(u.startsWith("file:///android_asset/") || (Cfg.server.isNotEmpty() && u.startsWith(Cfg.server)))
            }
            override fun onPageFinished(v: WebView, url: String?) { pending?.let { js("window.nativeGo&&nativeGo('${it.first}','${it.second}')"); pending = null } }
        }
        Link.listener = { kind, json -> js("window.onMochi&&onMochi('$kind',${JSONObject.quote(json)})") }
        pending = intent.getStringExtra("room")?.let { it to (intent.getStringExtra("act") ?: "") }
        if (Cfg.signedIn) { startLink(); openUi() } else web.loadUrl("file:///android_asset/shell.html")
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }
    private fun startLink() { try { startForegroundService(Intent(this, LinkService::class.java)) } catch (_: Exception) { Link.start(this) } }

    /** Cached screens first (instant), then ask the server if they changed; a first run waits for the server once. */
    private fun openUi() {
        val cached = Ui.cached()
        if (cached != null) {
            showUi(cached)
            Ui.refresh { ok, changed, _ -> if (ok && changed) js("window.onMochi&&onMochi('ui','{}')") }
        } else {
            web.loadUrl("file:///android_asset/shell.html#loading")
            Ui.refresh { ok, _, code ->
                runOnUiThread {
                    val c = Ui.cached()
                    if (ok && c != null) showUi(c)
                    else js("shellState('error'," + JSONObject.quote(
                        if (code == 401) "The server did not accept this token. Sign out and try again."
                        else "Could not reach your server. Check that Tailscale is connected.") + ")")
                }
            }
        }
        checkUpdate(false)
    }

    private fun showUi(html: String) {
        uiLoaded = true
        web.loadDataWithBaseURL(Cfg.server + "/", html, "text/html", "utf-8", null)
    }

    private fun checkUpdate(force: Boolean) {
        if (!force && System.currentTimeMillis() - Cfg.lastUpdateCheck < 6 * 3600_000L) return
        io.execute {
            try {
                rel = Updater.check(this)
                Cfg.lastUpdateCheck = System.currentTimeMillis()
                val r = rel
                js("window.onMochi&&onMochi('update'," + JSONObject.quote(
                    if (r != null) updateJson("available", "Version " + r.tag.removePrefix("next-v") + " is ready", r)
                    else updateJson("none", "You have the newest version")) + ")")
            } catch (e: Exception) {
                if (force) js("window.onMochi&&onMochi('update'," + JSONObject.quote(updateJson("failed", "Could not check for updates")) + ")")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val room = intent.getStringExtra("room") ?: return
        val act = intent.getStringExtra("act") ?: ""
        if (uiLoaded) js("window.nativeGo&&nativeGo('$room','$act')") else pending = room to act
    }

    @Deprecated("kept: the plain Activity back button")
    override fun onBackPressed() {
        web.evaluateJavascript("window.nativeBack?nativeBack():false") { handled ->
            if (handled != "true") @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    /** What the page may ask the app. The token never leaves the app: the page asks, the app sends. */
    inner class Bridge {
        @JavascriptInterface fun signedIn() = Cfg.signedIn
        @JavascriptInterface fun version(): String = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "dev" } catch (e: Exception) { "dev" }
        @JavascriptInterface fun status(): String = Link.status()

        @JavascriptInterface fun save(server: String, token: String): Boolean {
            if (!Cfg.save(server, token)) return false
            runOnUiThread { startLink(); openUi() }
            return true
        }

        @JavascriptInterface fun retry() { runOnUiThread { openUi() } }

        @JavascriptInterface fun signOut() {
            Cfg.clear(); uiLoaded = false
            runOnUiThread { web.loadUrl("file:///android_asset/shell.html") }
        }

        /** Something to send: saved on the phone first, then sent in order, replayed safely until the server confirms. */
        @JavascriptInterface fun enqueue(path: String, body: String): String {
            if (!Net.okPath(path) || body.length > 60000) return ""
            val id = Outbox.add(path, body)
            Link.kick(); js("window.onMochi&&onMochi('status'," + JSONObject.quote(Link.status()) + ")")
            return id
        }

        /** A read (or a one-off call): the answer comes back through onMochi('reply', {id, status, body}). */
        @JavascriptInterface fun request(id: String, method: String, path: String, body: String) {
            if (!Net.okPath(path) || (method != "GET" && method != "POST")) return
            io.execute {
                val out = JSONObject().put("id", id)
                try {
                    val b = Net.req(path)
                    if (method == "POST") b.post(body.toRequestBody("application/json".toMediaType())) else b.get()
                    Net.client.newCall(b.build()).execute().use { r ->
                        out.put("status", r.code).put("body", r.body?.string().orEmpty().take(400000))
                    }
                } catch (e: Exception) { out.put("status", 0).put("body", "") }
                js("window.onMochi&&onMochi('reply'," + JSONObject.quote(out.toString()) + ")")
            }
        }

        @JavascriptInterface fun checkUpdate() { checkUpdate(true) }
        @JavascriptInterface fun installUpdate() {
            val r = rel ?: return
            io.execute {
                try { Updater.install(this@MainActivity, r) { s, t -> js("window.onMochi&&onMochi('update'," + JSONObject.quote(updateJson(s, t, r)) + ")") } }
                catch (e: Exception) { js("window.onMochi&&onMochi('update'," + JSONObject.quote(updateJson("failed", "The update did not install")) + ")") }
            }
        }
    }
}
