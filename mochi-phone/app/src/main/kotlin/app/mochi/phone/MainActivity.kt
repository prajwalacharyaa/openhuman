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

/**
 * Home: everything one tap away. Decisions to answer right on their card, an "Ask Mochi anything" bar (a new chat
 * with no extra screen), tiles for the latest chat, Mochi's agents, Memory and Inbox, and Call Mochi at the
 * bottom. Also the first-time setup (server + Mochi's token) and the permissions a ringing phone needs.
 */
class MainActivity : ComponentActivity() {
    /** Which screen Home shows; a widget or notification tap switches it (Home is one instance, never stacked). */
    private val tab = mutableStateOf("home")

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
        Mochi.forgetWakeWord(this) // the old Picovoice wake word is gone: its saved key and keyword file go too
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

        /** Home (the space one): what Mochi is doing is there now (2026-12-06). */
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

@Composable
private fun App(tab: String, setTab: (String) -> Unit) {
    // where Back goes (2026-12-06): to the page you came from, so a page opened from the other home returns there,
    // not to the space home. The two homes themselves start the trail again.
    val trail = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver(
        save = { it.toList() }, restore = { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(it) } })) {
        androidx.compose.runtime.mutableStateListOf<String>()
    }
    fun go(to: String) {
        if (to == tab) return
        if (to == "home" || to == "today") trail.clear() else trail.add(tab)
        setTab(to)
    }
    fun back() { setTab(trail.removeLastOrNull() ?: "home") }
    BackHandler(enabled = tab != "home") { back() }
    // "maps:memory" = the Maps screen on its Memory view
    val screen = tab.substringBefore(':')
    val view = tab.substringAfter(':', "")
    when (screen) {
        "chats" -> ChatsScreen { back() }
        "control" -> ControlScreen { back() }
        "memory" -> MemoryScreen { back() }
        "inbox" -> InboxScreen { back() }
        "reminders" -> RemindersScreen { back() }
        "maps" -> MapsHub(view.ifBlank { "work" }, go = ::go) { back() }
        "command" -> CommandScreen(go = ::go) { back() }
        "settings" -> SettingsScreen { back() }
        "browser" -> BrowserSessionsScreen { back() }
        "today" -> TodayScreen { go(it) }
        else -> CosmosScreen { go(it) }
    }
}

/** A permission or setting a ringing phone needs, with where to fix it. */
internal data class Fix(val label: String, val intent: Intent)

internal fun fixes(c: Context): List<Fix> {
    val out = mutableListOf<Fix>()
    val nm = c.getSystemService(NotificationManager::class.java)
    val power = c.getSystemService(PowerManager::class.java)
    if (!nm.areNotificationsEnabled()) out += Fix("Allow notifications (needed to ring)",
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName))
    if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()) out += Fix("Allow full-screen calls",
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${c.packageName}")))
    if (!power.isIgnoringBatteryOptimizations(c.packageName)) out += Fix("Let Mochi run in the background",
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${c.packageName}")))
    return out
}

internal fun greeting(): String {
    val h = java.time.LocalTime.now().hour
    return when {
        h < 5 -> "Good night"
        h < 12 -> "Good morning"
        h < 17 -> "Good afternoon"
        else -> "Good evening"
    } + ", December"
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
    Column(if (framed) Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).glassCard(c, RoundedCornerShape(24.dp)).padding(20.dp)
        else Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        if (framed) Text("Connect to your server", style = Type.title, color = c.ink)
        Text("Over Tailscale only: keep the Tailscale app connected.", style = Type.small, color = c.muted)
        Field(host, { host = it }, "Server, e.g. xarvis-core.tailnet.ts.net", singleLine = true)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.field).padding(Space.l)) {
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
                    error = "That server address isn't valid (e.g. xarvis-core.tailnet.ts.net)."
                else -> {
                    Mochi.save(ctx, h, t.ifEmpty { Mochi.token(ctx) })
                    RingService.reconnect(ctx)
                    onSaved()
                }
            }
        }
        if (framed) Text("Phone abilities (texts, notifications, assistant) are under Phone abilities.", style = Type.small, color = c.muted)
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
