package app.mochi.next

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** Mochi Next: the new design, shown from the app's own files. Nothing outside the app is ever loaded in this page. */
class MainActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#1A0F1F")
        window.navigationBarColor = Color.parseColor("#1A0F1F")
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#1A0F1F"))
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true            // only file:///android_asset/ is ever loaded (see the client below)
            allowContentAccess = false
            @Suppress("DEPRECATION") allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION") allowUniversalAccessFromFileURLs = false
            setSupportZoom(false)
        }
        web.addJavascriptInterface(Native(this), "MochiNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !request.url.toString().startsWith("file:///android_asset/")
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html" + hashFor(intent))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val room = intent.getStringExtra("room") ?: return
        val act = intent.getStringExtra("act") ?: ""
        web.evaluateJavascript("window.nativeGo&&nativeGo('" + room + "','" + act + "')", null)
    }

    @Deprecated("kept: the plain Activity back button")
    override fun onBackPressed() {
        web.evaluateJavascript("window.nativeBack?nativeBack():false") { handled ->
            if (handled != "true") @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun hashFor(i: Intent?): String {
        val room = i?.getStringExtra("room") ?: return ""
        return "#room=" + room + "&act=" + (i.getStringExtra("act") ?: "")
    }
}

/** What the page may ask the app. The server address and token stay in the app's private storage. */
class Native(private val a: Activity) {
    private val p get() = a.getSharedPreferences("mochi", Activity.MODE_PRIVATE)

    @JavascriptInterface fun signedIn(): Boolean = p.getString("token", "").orEmpty().isNotEmpty()
    @JavascriptInterface fun server(): String = p.getString("server", "").orEmpty()
    @JavascriptInterface fun token(): String = p.getString("token", "").orEmpty()
    @JavascriptInterface fun version(): String = BuildConfigVersion.name(a)

    @JavascriptInterface fun save(server: String, token: String): Boolean {
        val s = server.trim().trimEnd('/')
        if (!s.startsWith("https://") || s.length > 200 || token.trim().length !in 8..400) return false
        p.edit().putString("server", s).putString("token", token.trim()).apply()
        return true
    }

    @JavascriptInterface fun signOut() { p.edit().clear().apply() }
}

object BuildConfigVersion {
    fun name(a: Activity): String = try {
        a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "dev"
    } catch (e: Exception) { "dev" }
}
