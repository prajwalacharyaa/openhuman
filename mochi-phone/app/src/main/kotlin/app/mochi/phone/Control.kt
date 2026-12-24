package app.mochi.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.wallpaper

/**
 * Mochi's web UI (https://<server>/, December's own Tailscale login only) inside the app (2026-12-17; the old page on
 * :6767 is gone since 24 Dec 2026): the same pages and voice as on the laptop, and a change to the page reaches the phone the
 * moment it goes live, with no app release. The web view stays on that one address: any other link opens nowhere.
 * No file or content access; the page's own microphone button works through the app's microphone permission.
 */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ControlScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    val host = Mochi.host(ctx)
    var web by remember { mutableStateOf<android.webkit.WebView?>(null) }
    var failed by remember { mutableStateOf("") }
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else close() }
    Column(Modifier.fillMaxSize().wallpaper(c).systemBarsPadding()) {
        if (host.isBlank()) {
            Text("Set the server in Settings first.", style = Type.body, color = c.muted, modifier = Modifier.padding(Space.l))
            return@Column
        }
        if (failed.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s)) {
            Text("The control page didn't open ($failed). Is Tailscale on?", style = Type.small, color = c.muted,
                modifier = Modifier.weight(1f))
            TextButton({ failed = ""; web?.reload() }) { Text("Try again") }
        }
        AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { v ->
            android.webkit.WebView(v).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mediaPlaybackRequiresUserGesture = false
                settings.setSupportMultipleWindows(false)
                setBackgroundColor(0)
                webChromeClient = object : android.webkit.WebChromeClient() {
                    // the page's microphone button: only for this server's page, only when the app already holds the permission
                    override fun onPermissionRequest(req: android.webkit.PermissionRequest) {
                        val mic = req.resources.filter { it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                        val held = v.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (mic.isNotEmpty() && held && req.origin.host == host) req.grant(mic.toTypedArray()) else req.deny()
                    }
                }
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                        req.url.host != host
                    override fun onReceivedError(view: android.webkit.WebView, req: android.webkit.WebResourceRequest,
                                                 err: android.webkit.WebResourceError) {
                        if (req.isForMainFrame) failed = err.description?.toString() ?: "no answer"
                    }
                    override fun onReceivedHttpError(view: android.webkit.WebView, req: android.webkit.WebResourceRequest,
                                                     res: android.webkit.WebResourceResponse) {
                        if (req.isForMainFrame && res.statusCode >= 400) failed = "HTTP ${res.statusCode}"
                    }
                }
                web = this
                loadUrl("https://$host/?app=1")
            }
        })
    }
}
