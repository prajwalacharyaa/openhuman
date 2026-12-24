package app.mochi.phone

import app.mochi.phone.ui.glassCard

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import app.mochi.phone.ui.SwipeRow
import kotlinx.coroutines.launch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import app.mochi.phone.ui.Field
import app.mochi.phone.ui.Icons2
import app.mochi.phone.ui.Label
import app.mochi.phone.ui.LineIcon
import app.mochi.phone.ui.LocalMochi
import app.mochi.phone.ui.wallpaper
import app.mochi.phone.ui.Mascot
import app.mochi.phone.ui.MochiTheme
import app.mochi.phone.ui.Mood
import app.mochi.phone.ui.Pill
import app.mochi.phone.ui.Refreshable
import app.mochi.phone.ui.RoundButton
import app.mochi.phone.ui.Space
import app.mochi.phone.ui.Tile
import app.mochi.phone.ui.Type
import app.mochi.phone.ui.io
import app.mochi.phone.ui.WhileVisible
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.time.Instant

/** The app's one main window: Mochi's page in its phone form ([Shell]), and the phone's own screens over it. */
class MainActivity : ComponentActivity() {
    /** Which screen Home shows; a widget or notification tap switches it (Home is one instance, never stacked). */
    private val tab = mutableStateOf("page")

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_CALL) callMochi(this)
        tab.value = intent.getStringExtra(EXTRA_TAB) ?: "home"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO), 1)
        }
        if (savedInstanceState == null && intent.action == ACTION_CALL) callMochi(this)
        if (savedInstanceState == null) tab.value = intent.getStringExtra(EXTRA_TAB) ?: "home"
        setContent { MochiTheme { App(tab.value) { tab.value = it } } }
    }

    override fun onResume() {
        super.onResume()
        RingService.start(this)
        CallCamera.screen(this, true)
        Mochi.forgetWakeWord(this) // the old Picovoice wake word is gone: its saved key and keyword file go too
    }

    override fun onPause() { super.onPause(); CallCamera.screen(this, false) }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        @Suppress("DEPRECATION") super.onRequestPermissionsResult(code, permissions, results)
        if (code == CallCamera.ASK) CallCamera.answered(this, results)
    }

    companion object {
        const val ACTION_CALL = "app.mochi.phone.CALL"
        const val EXTRA_TAB = "tab"

        fun callMochi(c: Context) {
            if (Call.active) { // already on a call: back to it, never a second one
                c.startActivity(Intent(c, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            if (Mochi.configured(c)) {
                c.startActivity(Intent(c, CallActivity::class.java).putExtra(CallActivity.EXTRA_ANSWER, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }

        /** A place on the page: page(c, "agents", "samir"). */
        fun page(c: Context, place: String, path: String = "") = c.startActivity(Intent(c, MainActivity::class.java)
            .putExtra(EXTRA_TAB, if (path.isEmpty()) place else "$place:$path").addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))

        fun home(c: Context) = c.startActivity(Intent(c, MainActivity::class.java).putExtra(EXTRA_TAB, "home")
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))

        fun openChat(c: Context, thread: String? = null, new: Boolean = false, text: String? = null, send: Boolean = false) {
            c.startActivity(Intent(c, ChatActivity::class.java).apply {
                if (thread != null) putExtra(ChatActivity.EXTRA_THREAD, thread)
                putExtra(ChatActivity.EXTRA_NEW, new)
                if (text != null) putExtra(ChatActivity.EXTRA_TEXT, text)
                putExtra(ChatActivity.EXTRA_SEND, send)
            })
        }
    }
}

/** The old screens' names (Mochi, widgets and notifications still use them) and where they are on the page now. */
private val PAGE = mapOf("home" to "now", "today" to "now", "control" to "now", "command" to "now", "doing" to "live", "inbox" to "alerts",
    "talk" to "chats")
private val PLACES = setOf("now", "decisions", "work", "companies", "life", "memory", "chats", "live", "agents", "browser", "settings", "alerts")

/**
 * The page underneath, always alive; the phone's own screens (maps, its settings) over it. Without a server, or when it
 * doesn't answer, the app's own screen: the vault, the address and the token.
 */
@Composable
private fun App(tab: String, setTab: (String) -> Unit) {
    val ctx = LocalContext.current
    val a = ctx as android.app.Activity
    val c = LocalMochi.current
    var ready by remember { mutableStateOf(Mochi.configured(ctx)) }
    fun go(to: String) {
        val name = to.substringBefore(':')
        val place = PAGE[name] ?: name
        if (place in PLACES) { Shell.go(place, to.substringAfter(':', "")); setTab("page") }
        else setTab(to)
    }
    androidx.compose.runtime.LaunchedEffect(tab) { if (tab != "page") go(tab) }
    val native = tab.substringBefore(':').takeIf { it in setOf("maps", "phone-settings", "files", "reminders") }
    androidx.compose.runtime.LaunchedEffect(Shell.moved) { if (Shell.moved > 0 && native != null) setTab("page") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val clip = r.data?.clipData
        val got = if (clip != null) Array(clip.itemCount) { clip.getItemAt(it).uri } else r.data?.data?.let { arrayOf(it) }
        Shell.files?.onReceiveValue(if (r.resultCode == android.app.Activity.RESULT_OK) got else null)
        Shell.files = null
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        Shell.pickFiles = { i -> runCatching { pick.launch(i) }.onFailure { Shell.files?.onReceiveValue(null); Shell.files = null } }
        Shell.open = { screen, arg -> AppNav.open(a, screen, arg) }
        onDispose { Shell.drop() }
    }
    app.mochi.phone.ui.WhileVisible { while (true) { Shell.tick(ctx); kotlinx.coroutines.delay(1_000) } }
    app.mochi.phone.ui.WhileVisible { while (true) { Shell.call(); kotlinx.coroutines.delay(if (Call.active) 150 else 700) } }
    BackHandler {
        if (native != null) setTab("page") else if (!ready || Shell.failed.isNotEmpty()) a.moveTaskToBack(true)
        else Shell.back { out -> if (out) a.moveTaskToBack(true) }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val keys = WindowInsets.ime.getBottom(density) > 0
    androidx.compose.runtime.LaunchedEffect(keys) { Shell.keyboard(keys) }
    Box(Modifier.fillMaxSize().background(c.bg)) {
        if (ready) {
            // the bar at the bottom of the page goes on under Android's own
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(80.dp).background(c.solid))
            androidx.compose.ui.viewinterop.AndroidView({ Shell.view(a) }, Modifier.fillMaxSize().systemBarsPadding().imePadding().background(c.bg))
        }
        if (!ready || Shell.failed.isNotEmpty()) Box(Modifier.fillMaxSize().background(c.bg)) {
            Offline(ready, settings = { setTab("phone-settings") }) { ready = Mochi.configured(ctx); Shell.reload(ctx) }
        }
        when (native) {
            "maps" -> MapsHub(tab.substringAfter(':', "").ifBlank { "work" }, go = ::go) { setTab("page") }
            "files" -> MemoryScreen { setTab("page") }
            "reminders" -> RemindersScreen { setTab("page") }
            "phone-settings" -> SettingsScreen { ready = Mochi.configured(ctx); setTab("page") }
        }
    }
}

/** Mochi can't be reached, or was never set up: what may be wrong, the vault behind the fingerprint, and the address. */
@Composable
private fun Offline(ready: Boolean, settings: () -> Unit, again: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    var changing by remember { mutableStateOf(!ready) }
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.xl, vertical = Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.xl)) {
        Text(if (ready) "Mochi can’t be reached." else "Connect Mochi.", style = Type.huge, color = c.ink, modifier = Modifier.semantics { heading() })
        if (ready) {
            Text(Shell.failed + ". Open Tailscale and see that it is connected. If the server just restarted, its vault waits for you here.",
                style = Type.body, color = c.muted)
            Pill("Try again", true, Modifier.fillMaxWidth()) { again() }
            Text("The vault", style = Type.title, color = c.ink)
            UnlockCard()
        }
        if (changing) SetupCard { changing = false; again() }
        else Pill("Change the server address or token", false, Modifier.fillMaxWidth()) { changing = true }
        if (ready) Pill("This phone’s settings", false, Modifier.fillMaxWidth()) { settings() }
        // comes back by itself when the server does
        if (ready) app.mochi.phone.ui.WhileVisible { while (true) { kotlinx.coroutines.delay(8_000); if (!changing && RingService.connected) again() } }
    }
}

internal fun ago(iso: String): String = runCatching {
    DateUtils.getRelativeTimeSpanString(Instant.parse(iso).toEpochMilli()).toString()
}.getOrDefault("")

@Composable
internal fun SetupCard(framed: Boolean = true, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalMochi.current
    var host by remember { mutableStateOf(Mochi.host(ctx)) }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    Column(if (framed) Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).glassCard(c, RoundedCornerShape(4.dp)).padding(20.dp)
        else Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        if (framed) Text("Connect to your server", style = Type.title, color = c.ink)
        Text("Over Tailscale only: keep the Tailscale app connected.", style = Type.small, color = c.muted)
        Field(host, { host = it }, "Server, e.g. mochi-core.tailnet.ts.net", singleLine = true)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(c.field).border(1.dp, c.muted, RoundedCornerShape(4.dp)).padding(Space.l)) {
            if (token.isEmpty()) Text("Mochi's token", style = Type.body, color = c.muted)
            BasicTextField(token, { token = it }, singleLine = true, textStyle = Type.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.ink), visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Mochi's token" })
        }
        if (error.isNotEmpty()) Text(error, style = Type.small, color = c.danger)
        Pill("Save", true, Modifier.fillMaxWidth()) {
            val h = host.trim().removePrefix("https://").substringBefore('/').substringBefore(':')
            val t = token.trim()
            when {
                h.isEmpty() || (t.isEmpty() && !Mochi.configured(ctx)) -> error = "Enter both the server and the token."
                h.contains(' ') || "https://$h/".toHttpUrlOrNull() == null ->
                    error = "That server address isn't valid (e.g. mochi-core.tailnet.ts.net)."
                else -> {
                    Mochi.save(ctx, h, t.ifEmpty { Mochi.token(ctx) })
                    RingService.reconnect(ctx)
                    onSaved()
                }
            }
        }
        if (framed) Text("What Mochi may use on this phone is in Settings, Phone access.", style = Type.small, color = c.muted)
    }
}

/** A screen with a back button and a title. */
@Composable
internal fun Screen(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null,
                   content: @Composable () -> Unit) {
    val c = LocalMochi.current
    Column(Modifier.fillMaxSize().wallpaper(c).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons2.Back, "Back", c.field, c.ink, 44.dp, onBack)
            Text(title, style = Type.title, color = c.ink,
                modifier = Modifier.weight(1f).padding(horizontal = Space.m).semantics { heading() })
            action?.invoke()
        }
        content()
    }
}

/** Files December attached in chats: newest first, the chat they came from; tap opens it, swipe deletes the file. */
