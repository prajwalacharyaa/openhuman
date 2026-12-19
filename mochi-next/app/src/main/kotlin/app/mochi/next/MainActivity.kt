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
    private lateinit var cover: android.widget.TextView
    private var asking = false
    private var captureUri: android.net.Uri? = null   // where the camera app writes (kept across a restart of this screen)
    private var pendingPick: String? = null
    private var pendingLoc = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cfg.init(this)
        captureUri = savedInstanceState?.getString("capture")?.let { android.net.Uri.parse(it) }
        Cfg.halted = false   // opened by hand: background running is on again
        // the bars take the colour of the page's theme: the page tells us (setBars) and we keep it for the next start
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        val bg = ui.getInt("bar", Color.parseColor("#09090B"))
        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        rootView = root
        // targetSdk 35 draws behind the status and navigation bars: keep the page below the status bar and above the keyboard
        root.setOnApplyWindowInsetsListener { v, ins ->
            val b = ins.getInsets(WindowInsets.Type.systemBars()); val k = ins.getInsets(WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, k.bottom))
            WindowInsets.CONSUMED
        }
        web = WebView(this).apply { setBackgroundColor(bg) }
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        cover = android.widget.TextView(this).apply {
            setBackgroundColor(bg); setTextColor(Color.WHITE); textSize = 18f; gravity = android.view.Gravity.CENTER
            text = "Mochi is locked\n\nTap to unlock"; visibility = android.view.View.GONE; setOnClickListener { askUnlock() }
        }
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        Gate.watch(this)
        setContentView(root)
        paintBars(bg, ui.getBoolean("barlight", false))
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
                if (u.startsWith("file:///android_asset/") || (Cfg.server.isNotEmpty() && u.startsWith(Cfg.server))) return false
                if (r.hasGesture()) Links.openNow(this@MainActivity, u)   // a link you tapped opens in its own app (Maps, the browser)
                return true
            }
            override fun onPageFinished(v: WebView, url: String?) { pending?.let { js("window.nativeGo&&nativeGo('${it.first}','${it.second}')"); pending = null } }
        }
        Voice.listener = { kind, o -> js("window.onMochi&&onMochi('call',${JSONObject.quote(o.put("ev", kind).toString())})") }
        Link.listener = { kind, json -> js("window.onMochi&&onMochi('$kind',${JSONObject.quote(json)})") }
        pending = intent.getStringExtra("room")?.let { it to (intent.getStringExtra("act") ?: "") }
        io.execute { Attach.tidy(this) }
        if (Cfg.signedIn) { startLink(); openUi() } else web.loadUrl("file:///android_asset/shell.html")
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    companion object { const val REQ_CAMERA = 21; const val REQ_LOC = 22; const val REQ_CAPTURE = 31; const val REQ_PICK = 32 }

    private val access = listOf(
        // id, label, what it is for, kind, permission
        arrayOf("battery", "Run in the background", "Lets the connection stay alive with the screen off.", "battery", ""),
        arrayOf("notif", "Notifications", "Shows what needs you and the connection status.", "perm", android.Manifest.permission.POST_NOTIFICATIONS),
        arrayOf("mic", "Microphone", "Talking to Mochi.", "perm", android.Manifest.permission.RECORD_AUDIO),
        arrayOf("calllog", "Call history", "Mochi reads who called and when.", "perm", android.Manifest.permission.READ_CALL_LOG),
        arrayOf("call", "Make calls", "Mochi calls people for you.", "perm", android.Manifest.permission.CALL_PHONE),
        arrayOf("sms", "Read messages", "Mochi reads your text messages.", "perm", android.Manifest.permission.READ_SMS),
        arrayOf("sendsms", "Send messages", "Mochi sends text messages for you.", "perm", android.Manifest.permission.SEND_SMS),
        arrayOf("contacts", "Contacts", "Find a person by name.", "perm", android.Manifest.permission.READ_CONTACTS),
        arrayOf("camera", "Camera", "Photos and short videos you send in the chat.", "perm", android.Manifest.permission.CAMERA),
        arrayOf("location", "Location", "Only when you or Mochi ask, in a chat or a call. Never in the background.", "perm", android.Manifest.permission.ACCESS_FINE_LOCATION))

    private fun accessJson(): String {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val arr = org.json.JSONArray()
        access.forEach { a ->
            val ok = if (a[3] == "battery") pm.isIgnoringBatteryOptimizations(packageName) else if (a[0] == "location") Place.granted(this)
                else checkSelfPermission(a[4]) == android.content.pm.PackageManager.PERMISSION_GRANTED
            arr.put(JSONObject().put("id", a[0]).put("label", a[1]).put("why", a[2]).put("ok", ok))
        }
        return JSONObject().put("items", arr).toString()
    }
    private fun applyKeepOn() {
        if (Cfg.keepOn) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private fun sendAccess() = js("window.onMochi&&onMochi('perms'," + JSONObject.quote(accessJson()) + ")")

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        sendAccess()
        val yes = res.isNotEmpty() && res.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (code == REQ_CAMERA) { val k = pendingPick; pendingPick = null; if (k != null) { if (yes) startPick(k) else picked(org.json.JSONArray(), "Allow the camera to take photos and videos.") } }
        if (code == REQ_LOC && pendingLoc) { pendingLoc = false; if (yes) findPlace() else say("loc", JSONObject().put("ok", false).put("error", "Allow Location to share where you are.")) }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); captureUri?.let { out.putString("capture", it.toString()) } }

    private fun say(kind: String, o: JSONObject) = js("window.onMochi&&onMochi('$kind'," + JSONObject.quote(o.toString()) + ")")
    private fun picked(items: org.json.JSONArray, error: String) = say("picked", JSONObject().put("items", items).put("error", error))
    private fun findPlace() = Place.fetch(this) { say("loc", it) }

    /** The + menu: the camera (photo, or video up to 10 s), the photo picker, or any file. Results: onActivityResult. */
    private fun startPick(kind: String) {
        try {
            when (kind) {
                "camera", "video" -> {
                    if (checkSelfPermission(Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        pendingPick = kind; requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA); return
                    }
                    val video = kind == "video"
                    val uri = Attach.captureUri(this, video) ?: return picked(org.json.JSONArray(), "The phone has no room for a new photo.")
                    captureUri = uri
                    val i = Intent(if (video) android.provider.MediaStore.ACTION_VIDEO_CAPTURE else android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (video) i.putExtra(android.provider.MediaStore.EXTRA_DURATION_LIMIT, 10).putExtra(android.provider.MediaStore.EXTRA_VIDEO_QUALITY, 1)
                        .putExtra(android.provider.MediaStore.EXTRA_SIZE_LIMIT, Attach.MAX_FILE)
                    startActivityForResult(i, REQ_CAPTURE)
                }
                "photos" -> startActivityForResult(
                    if (android.os.Build.VERSION.SDK_INT >= 33) Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 4)
                    else Intent(Intent.ACTION_GET_CONTENT).setType("image/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addCategory(Intent.CATEGORY_OPENABLE), REQ_PICK)
                else -> startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_PICK)
            }
        } catch (e: android.content.ActivityNotFoundException) {
            captureUri?.let { runCatching { contentResolver.delete(it, null, null) } }; captureUri = null
            picked(org.json.JSONArray(), "The phone has no app for that.")
        }
    }

    @Deprecated("kept: the plain Activity result")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        if (req != REQ_CAPTURE && req != REQ_PICK) return
        val made = if (req == REQ_CAPTURE) captureUri else null
        if (req == REQ_CAPTURE) captureUri = null
        val uris = mutableListOf<android.net.Uri>()
        if (res == RESULT_OK) {
            data?.clipData?.let { c -> for (n in 0 until c.itemCount) uris.add(c.getItemAt(n).uri) }
            if (uris.isEmpty()) (data?.data ?: made)?.let { uris.add(it) }
        }
        io.execute {
            val items = org.json.JSONArray(); var error = ""
            uris.take(4).forEach { u -> try { items.put(Attach.take(this, u)) } catch (e: Exception) { error = e.message ?: "One item could not be read." } }
            if (uris.size > 4) error = "Only the first 4 were added."
            made?.let { runCatching { contentResolver.delete(it, null, null) } }   // the camera's copy stays out of the gallery
            picked(items, error)
        }
    }


    override fun onPause() { super.onPause(); Link.onScreen = false; Link.cameraHook = null; CallCamera.close() }

    /** What Mochi asks of the call camera (runs on the screen's thread; the link waits up to 3 s for the answer). */
    private fun camera(action: String): String {
        var why = "The phone did not answer in time."
        val done = java.util.concurrent.CountDownLatch(1)
        runOnUiThread {
            why = when {
                action == "camera.close" -> { CallCamera.close(); "" }
                !Voice.active -> "The camera opens only during a call."
                checkSelfPermission(Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED -> {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), 9); "Allow the camera on the phone, then ask again." }
                else -> rootView?.let { r -> CallCamera.show(this, r).also { if (it.isEmpty() && action == "camera.look") CallCamera.look(true) } } ?: "The screen is not ready."
            }
            done.countDown()
        }
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return why
    }

    override fun onResume() {
        super.onResume()
        Link.onScreen = true
        Link.cameraHook = { camera(it) }
        sendAccess()
        applyKeepOn()
        if (uiLoaded && Cfg.signedIn) refreshUi()
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!Cfg.appLock)
        if (Cfg.appLock && Cfg.signedIn && Gate.locked) { cover.visibility = android.view.View.VISIBLE; askUnlock() }
        else cover.visibility = android.view.View.GONE
    }

    /** Fingerprint, or the screen lock if the fingerprint is not set up. Stays unlocked until the screen goes off or the app is closed. */
    private fun askUnlock() {
        if (asking) return
        asking = true
        android.hardware.biometrics.BiometricPrompt.Builder(this).setTitle("Unlock Mochi")
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
            .authenticate(android.os.CancellationSignal(), mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                    asking = false; Gate.locked = false; cover.visibility = android.view.View.GONE
                }
                override fun onAuthenticationError(code: Int, msg: CharSequence) { asking = false }
            })
    }

    private fun openAppSettings() = startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    private var rootView: FrameLayout? = null
    /** Status bar, navigation bar and the strip behind the page all wear the page's colour; light pages get dark icons. */
    private fun paintBars(bg: Int, light: Boolean) {
        window.statusBarColor = bg; window.navigationBarColor = bg
        val m = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (light) m else 0, m)
        rootView?.setBackgroundColor(bg)
        if (::web.isInitialized) web.setBackgroundColor(bg)
        if (::cover.isInitialized) cover.setBackgroundColor(bg)
    }
    private fun startLink() { try { startForegroundService(Intent(this, LinkService::class.java)) } catch (_: Exception) { Link.start(this) } }

    /** Cached screens first (instant), then ask the server if they changed; a first run waits for the server once. */
    private fun openUi() {
        val cached = Ui.cached()
        if (cached != null) {
            showUi(cached)
            refreshUi()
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

    /** New screens from the server are put on at once, unless a call is on or a message is half typed (then the page is told). */
    private fun refreshUi() {
        Ui.refresh { ok, changed, _ ->
            if (ok && changed) runOnUiThread {
                web.evaluateJavascript("(function(){try{return !(typeof C!=='undefined'&&C.on)&&!((document.getElementById('msg')||{}).value)}catch(e){return true}})()") { r ->
                    if (r == "true" && !Voice.active) Ui.cached()?.let { showUi(it) }
                    else js("window.onMochi&&onMochi('ui','{}')")
                }
            }
        }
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
            if (!Net.okTarget(path) || body.length > 60000) return ""
            val id = Outbox.add(path, body)
            Link.kick(); js("window.onMochi&&onMochi('status'," + JSONObject.quote(Link.status()) + ")")
            return id
        }

        /** A read (or a one-off call): the answer comes back through onMochi('reply', {id, status, body}). */
        @JavascriptInterface fun request(id: String, method: String, path: String, body: String) {
            if (!Net.okTarget(path) || (method != "GET" && method != "POST")) return
            io.execute {
                val out = JSONObject().put("id", id)
                try {
                    val b = Net.build(path)
                    if (method == "POST") b.post(body.toRequestBody("application/json".toMediaType())) else b.get()
                    Net.client.newCall(b.build()).execute().use { r ->
                        out.put("status", r.code).put("body", r.body?.string().orEmpty().take(400000))
                    }
                } catch (e: Exception) { out.put("status", 0).put("body", "") }
                js("window.onMochi&&onMochi('reply'," + JSONObject.quote(out.toString()) + ")")
            }
        }

        // ---- the server vault: lock, unlock, emergency wipe. Each asks for the fingerprint or screen lock. ----
        private fun vaultSay(op: String, error: String?, locked: Boolean? = null) {
            val o = JSONObject().put("op", op).put("ok", error == null).put("error", error ?: "").put("enrolled", Vault.enrolled(this@MainActivity))
            if (locked != null) o.put("locked", locked)
            js("window.onMochi&&onMochi('vault'," + JSONObject.quote(o.toString()) + ")")
        }
        @JavascriptInterface fun vaultState() {
            io.execute {
                val locked = try { Vault.status().optBoolean("locked") } catch (e: Exception) { null }
                vaultSay("state", if (locked == null) "Could not reach the vault service." else null, locked)
            }
        }
        @JavascriptInterface fun vaultEnroll(phrase: String) { runOnUiThread { Vault.enroll(this@MainActivity, phrase) { vaultSay("enroll", it) } } }
        @JavascriptInterface fun vaultLock(open: Boolean) {
            runOnUiThread { val done: (String?) -> Unit = { vaultSay(if (open) "unlock" else "lock", it) }
                if (open) Vault.unlock(this@MainActivity, done) else Vault.lock(this@MainActivity, done) }
        }
        /** The page has shown the warning, the typed words and a 5-second Cancel; the words are checked here again. */
        @JavascriptInterface fun vaultWipe(typed: String) {
            if (typed != Vault.WIPE_WORDS) { vaultSay("wipe", "The words did not match."); return }
            runOnUiThread { Vault.wipe(this@MainActivity) { vaultSay("wipe", it) } }
        }
        @JavascriptInterface fun vaultForget() { Vault.forget(this@MainActivity); vaultSay("forget", null) }

        @JavascriptInterface fun access(): String = accessJson()
        /** Ask for one thing on the phone: a normal permission prompt, or the system's battery question. */
        @JavascriptInterface fun askAccess(id: String) {
            val a = access.firstOrNull { it[0] == id } ?: return
            runOnUiThread {
                if (a[3] == "battery") {
                    try { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))) }
                    catch (_: Exception) { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                } else if (a[0] == "location" && !Place.granted(this@MainActivity)) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 7)
                } else if (a[0] != "location" && checkSelfPermission(a[4]) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    // a permission refused twice cannot be asked again: the app's own settings page is where it is turned on
                    if (shouldShowRequestPermissionRationale(a[4]) || getSharedPreferences("asked", MODE_PRIVATE).getBoolean(a[4], false) == false) {
                        getSharedPreferences("asked", MODE_PRIVATE).edit().putBoolean(a[4], true).apply()
                        requestPermissions(arrayOf(a[4]), 7)
                    } else openAppSettings()
                }
            }
        }
        @JavascriptInterface fun appSettings() { runOnUiThread { openAppSettings() } }

        /** Stops the connection and the notification, closes the app and ends its process. It stays off (also after a reboot) until opened by hand. */
        @JavascriptInterface fun forceStop() {
            Cfg.halted = true
            runOnUiThread {
                stopService(Intent(this@MainActivity, LinkService::class.java))
                getSystemService(android.app.NotificationManager::class.java).cancelAll()
                finishAndRemoveTask()
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 400)
            }
        }

        // ---- voice call ----
        @JavascriptInterface fun callStart(thread: String) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 8) }
                js("window.onMochi&&onMochi('call'," + JSONObject.quote(JSONObject().put("ev", "ended").put("why", "Allow the microphone, then tap Talk again.").toString()) + ")")
                return
            }
            io.execute { Voice.start(this@MainActivity, thread) }
            if (Place.granted(this@MainActivity)) Place.fetch(this@MainActivity) {}   // Mochi knows where you are for this call
        }

        // ---- the + menu ----
        @JavascriptInterface fun pick(kind: String) { if (kind in setOf("camera", "video", "photos", "files")) runOnUiThread { startPick(kind) } }
        /** Sends the picked files with the words; the answer comes back as onMochi('sent', {id, status, body}). */
        @JavascriptInterface fun sendFiles(thread: String, text: String, files: String): String {
            val list = try { org.json.JSONArray(files) } catch (e: Exception) { return "" }
            if (thread.isEmpty() || thread.length > 120 || text.length > 8000) return ""
            val id = java.util.UUID.randomUUID().toString()
            io.execute {
                val (code, body) = Attach.send(this@MainActivity, id, thread, text, list)
                say("sent", JSONObject().put("id", id).put("status", if (code == 0) 599 else code).put("body", body))
            }
            return id
        }
        /** A link you tapped in the chat (or Open results): opens in Maps or the browser; false if nothing can open it. */
        @JavascriptInterface fun openLink(url: String): Boolean = Links.openNow(this@MainActivity, url)
        @JavascriptInterface fun location() {
            runOnUiThread {
                if (Place.granted(this@MainActivity)) findPlace()
                else { pendingLoc = true; requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC) }
            }
        }
        /** The Camera button on the call screen: opens the camera sheet ("" if it opened, else why not); Mochi sees only after "Let Mochi look". */
        @JavascriptInterface fun callCamera(): String = camera("camera.open")
        @JavascriptInterface fun callEnd() { io.execute { Voice.end() } }
        @JavascriptInterface fun callMute(on: Boolean) { Voice.mute(on) }
        @JavascriptInterface fun callQuiet(on: Boolean) { Voice.quietText(on) }
        @JavascriptInterface fun callSpeaker(on: Boolean) { Voice.speaker(on) }
        @JavascriptInterface fun callHold() { Voice.holdOn() }
        @JavascriptInterface fun callActive(): Boolean = Voice.active
        /** Throw away the kept screens and fetch them again. */
        @JavascriptInterface fun reloadUi() { Ui.file().delete(); java.io.File(filesDir, "ui.etag").delete(); runOnUiThread { openUi() } }
        @JavascriptInterface fun setBars(hex: String, light: Boolean) {
            val c = try { Color.parseColor(hex) } catch (_: Exception) { return }
            getSharedPreferences("ui", MODE_PRIVATE).edit().putInt("bar", c).putBoolean("barlight", light).apply()
            runOnUiThread { paintBars(c, light) }
        }
        @JavascriptInterface fun keepOn(): Boolean = Cfg.keepOn
        @JavascriptInterface fun setKeepOn(on: Boolean): Boolean { Cfg.keepOn = on; runOnUiThread { applyKeepOn() }; return on }
        @JavascriptInterface fun appLockOn(): Boolean = Cfg.appLock
        /** Turning it on needs a screen lock or fingerprint on the phone; returns whether it is on now. */
        @JavascriptInterface fun setAppLock(on: Boolean): Boolean {
            val km = getSystemService(android.app.KeyguardManager::class.java)
            if (on && !km.isDeviceSecure) return false
            Cfg.appLock = on; Gate.locked = false
            runOnUiThread { if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!on) }
            return Cfg.appLock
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
