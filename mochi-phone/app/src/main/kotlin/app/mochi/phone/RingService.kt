package app.mochi.phone

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import okhttp3.Request
import org.json.JSONObject

/**
 * Keeps one connection to mochi-ring open (over Tailscale) and rings like an incoming call when Mochi
 * calls. Runs as a low-priority foreground service so Android doesn't kill it; reconnects on its own.
 */
class RingService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    @Volatile private var current: okhttp3.Call? = null // the open /events request, to cancel it
    private val main = Handler(Looper.getMainLooper())

    /** With pings only every 4 minutes, a connection left on the old network (Wi-Fi to mobile data) could sit dead
     *  for 5 minutes and miss a ring: a new network drops it at once, and [listen] reconnects in 2 s. */
    private var network: android.net.Network? = null
    private val networks = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: android.net.Network) {
            val before = network
            network = n
            if (before != null && before != n) current?.cancel()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Mochi.createChannels(this)
        val n = Notification.Builder(this, Mochi.CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_stat_mochi)
            .setContentTitle("Mochi can call you")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(Mochi.NOTIFY_LISTENING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            } else {
                startForeground(Mochi.NOTIFY_LISTENING, n)
            }
        } catch (e: Exception) {
            // Android refused a background start (e.g. a restart while battery-restricted): try again when the
            // app is next opened
            Log.i("mochi-ring", "couldn't start in the background: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RECONNECT) current?.cancel() // new server or token: reconnect with them
        if (!running) {
            running = true
            runCatching {
                getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(networks)
            }
            worker = Thread(::listen, "mochi-ring").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        runCatching { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(networks) }
        current?.cancel()
        worker?.interrupt()
        connected = false
        super.onDestroy()
    }

    private fun listen() {
        var backoff = 2_000L
        while (running) {
            try {
                // see Mochi.events; Mochi's steps only while the app is on screen (each one woke the phone)
                val req = Request.Builder().url("${Mochi.ringUrl(this)}/events?ping=240" + if (onScreen) "" else "&steps=0")
                    .header("Authorization", "Bearer ${Mochi.token(this)}").build()
                val call = Mochi.events.newCall(req).also { current = it }
                call.execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    connected = true
                    backoff = 2_000L
                    val source = r.body!!.source()
                    var event = ""
                    while (running) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.startsWith("event: ") -> event = line.removePrefix("event: ")
                            line.startsWith("data: ") && event == "call" -> {
                                val call = runCatching { JSONObject(line.removePrefix("data: ")) }.getOrNull()
                                if (call != null && call.optString("id").isNotEmpty()) main.post { ring(this, call) }
                            }
                            line.startsWith("data: ") && event == "phone" -> {
                                val job = runCatching { JSONObject(line.removePrefix("data: ")) }.getOrNull()
                                val id = job?.optString("id").orEmpty()
                                // once per request, even if a reconnect replays it
                                if (job != null && id.isNotEmpty() && Mochi.firstSeen(this, "job:$id")) Thread {
                                    val result = PhoneActions.handle(this, job.optString("action"),
                                        job.optJSONObject("args") ?: JSONObject())
                                    runCatching { Mochi.phoneResult(this, id, result) }
                                }.start()
                            }
                            line.startsWith("data: ") && event == "activity" -> {
                                runCatching { JSONObject(line.removePrefix("data: ")) }.getOrNull()?.let {
                                    Doing.add(it)
                                    main.postDelayed({ MochiWidget.update(this) }, 300)
                                }
                            }
                            line.startsWith("data: ") && event == "browser" -> {
                                runCatching { JSONObject(line.removePrefix("data: ")) }.getOrNull()?.let {
                                    main.post { LiveBrowser.state = it }
                                }
                            }
                            line.startsWith("data: ") && event == "notice" -> {
                                val notice = runCatching { JSONObject(line.removePrefix("data: ")) }.getOrNull()
                                val id = notice?.optString("id").orEmpty()
                                if (notice != null && id.isNotEmpty() && Mochi.firstSeen(this, id)) {
                                    main.post { showNotice(this, notice) }
                                }
                            }
                            line.isEmpty() -> event = ""
                        }
                    }
                }
            } catch (e: Exception) {
                Log.i("mochi-ring", "connection lost: ${e.message}")
            }
            connected = false
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { }
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    companion object {
        /** Whether the ring connection is up, for the main screen. */
        @Volatile var connected = false

        private const val RING_FOR_MS = 45_000L
        private const val ACTION_RECONNECT = "app.mochi.phone.RECONNECT"
        private var ringing: String? = null
        /** The incoming-call screen, to close when the ring stops (missed, declined from the notification). */
        var onRingStopped: (() -> Unit)? = null

        fun start(c: Context) {
            if (!Mochi.configured(c)) return
            runCatching { c.startForegroundService(Intent(c, RingService::class.java)) }
                .onFailure { Log.i("mochi-ring", "couldn't start: ${it.message}") }
        }

        /** After the server or token changed: drop the connection and reconnect with the new ones. */
        /** The app is on screen: the ring connection carries Mochi's steps live (What Mochi is doing, the widget).
         *  Off screen they are left out: while Mochi works they came about once a second, each waking the phone
         *  (battery, 2026-11-25); the screens fetch what they missed when opened. */
        @Volatile var onScreen = false
            private set
        val onScreenWatcher = object : android.app.Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: android.app.Activity) { started++; if (started == 1) screen(a, true) }
            override fun onActivityStopped(a: android.app.Activity) {
                started = (started - 1).coerceAtLeast(0); if (started == 0) screen(a, false)
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        }
        private fun screen(c: Context, on: Boolean) {
            if (onScreen == on) return
            onScreen = on
            reconnect(c.applicationContext)
        }

        fun reconnect(c: Context) {
            if (!Mochi.configured(c)) return
            runCatching { c.startForegroundService(Intent(c, RingService::class.java).setAction(ACTION_RECONNECT)) }
        }

        /** Show the incoming call: full screen on a locked phone, a heads-up call card otherwise. */
        fun ring(c: Context, call: JSONObject) {
            if (Call.active) {
                // already talking to Mochi: ask in this call; otherwise it stays in Approvals if it's missed
                if (Call.relay(call)) Thread { runCatching { Mochi.callDone(c, call.getString("id"), "answered") } }.start()
                return
            }
            val id = call.optString("id")
            ringing = id
            val mochi = Person.Builder().setName("Mochi").setImportant(true).build()
            val answer = Intent(c, CallActivity::class.java).putExtra(CallActivity.EXTRA_CALL, call.toString())
            val full = PendingIntent.getActivity(c, 1, answer, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val answerNow = PendingIntent.getActivity(c, 2, Intent(answer).putExtra(CallActivity.EXTRA_ANSWER, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val decline = PendingIntent.getBroadcast(c, 3,
                Intent(c, DeclineReceiver::class.java).putExtra(CallActivity.EXTRA_CALL, call.toString()),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(c, Mochi.CHANNEL_CALLS)
                .setSmallIcon(R.drawable.ic_stat_mochi)
                .setContentText(call.optString("question"))
                .setStyle(Notification.CallStyle.forIncomingCall(mochi, decline, answerNow))
                .setFullScreenIntent(full, true)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .build()
            n.flags = n.flags or Notification.FLAG_INSISTENT // keep ringing until answered
            c.getSystemService(NotificationManager::class.java).notify(Mochi.NOTIFY_RING, n)
            Handler(Looper.getMainLooper()).postDelayed({ if (ringing == id) missed(c, call) }, RING_FOR_MS)
        }

        private var notices = 0

        /**
         * A notification from Mochi: a reminder, what happened with a task, or a request to use the browser.
         * Tapping opens the Approvals screen for a request, else the chat.
         */
        fun showNotice(c: Context, notice: JSONObject) {
            if (notice.has("url")) return approvalNotice(c, notice.optString("body"), notice.optString("url"))
            Mochi.addToInbox(c, notice)
            MochiWidget.update(c, force = true) // the red count
            val body = notice.optString("body")
            // 2026-11-22: the room's link in a notice couldn't be tapped (notification text never is). A notice with a
            // link opens it in the browser, and has an "Open link" button too; the server's "open" still wins.
            val link = Regex("""https?://[^\s<>"')]+""").find(body)?.value?.trimEnd('.', ',', ';', ':')
            val browse = link?.let {
                PendingIntent.getActivity(c, 200 + notices % 50, AppNav.link(c, it)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val open = if (browse != null && notice.optString("open").isBlank()) browse else landing(c, notice, 7 + notices % 50)
            val title = notice.optString("title")
            val id = Mochi.NOTIFY_NOTICE_BASE + notices++ % 50
            // answerable from the notification: an agent's notice goes to that agent's chat, any other to Mochi's
            val team = Agents.cached(c)
            val agent = team.firstOrNull { title.startsWith(it.display + " ") || title.startsWith(it.display + ":") }?.name
            val n = Notification.Builder(c, Mochi.CHANNEL_NOTICES)
                .setSmallIcon(R.drawable.ic_stat_mochi)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setAutoCancel(true)
                // on the lock screen only "Mochi has something for you": the words show once the phone is unlocked
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNote(c, "Mochi has something for you"))
                .apply { if (browse != null) addAction(Notification.Action.Builder(null, "Open link", browse).build()) }
                .apply { if (Mochi.configured(c)) addAction(ReplyReceiver.action(c, id, title, body, agent)) }
                .build()
            c.getSystemService(NotificationManager::class.java).notify(id, n)
        }

        /**
         * Where tapping a notice goes: the server may say ("open": home / portfolio / chat / agent:<name>); otherwise
         * by its title: an app update -> Home (the Update card), the room's verdict -> the room, Samir / IPO -> Samir's screen, LinkedIn / Nadia /
         * Mark -> Nadia's page, an agent named first ("Melissa: ...") -> that agent; anything else -> the chat.
         */
        private fun landing(c: Context, notice: JSONObject, code: Int): PendingIntent {
            val title = notice.optString("title")
            val lower = title.lowercase()
            val agentFirst = Regex("""^([A-Za-z]+):""").find(title)?.groupValues?.get(1)?.lowercase()
            val where = notice.optString("open").ifBlank {
                when {
                    "update" in lower && "mochi" in lower -> "home"
                    lower.startsWith("room") || lower.startsWith("the room") -> "room"
                    lower.startsWith("samir") || lower.startsWith("ipo") -> "agent:samir"
                    "linkedin" in lower || lower.startsWith("nadia") -> "agent:linkedin"
                    lower.startsWith("mark") -> "agent:mark"
                    agentFirst != null && agentFirst !in setOf("mochi", "reminder", "server") -> "agent:$agentFirst"
                    else -> "chat"
                }
            }
            return when {
                where == "browser" -> PendingIntent.getActivity(c, code, Intent(c, BrowserLiveActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                where == "home" -> PendingIntent.getActivity(c, code, Intent(c, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                where == "portfolio" -> withHome(c, code, Intent(c, ResearchActivity::class.java))
                where == "room" -> withHome(c, code, Intent(c, RoomActivity::class.java))
                // Nadia's drafts have their own screen; every other agent is on the page
                where.startsWith("agent:") && where != "agent:linkedin" -> PendingIntent.getActivity(c, code, Intent(c, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_TAB, "agents:" + where.removePrefix("agent:")).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                where.startsWith("agent:") -> withHome(c, code, Intent(c, AgentsActivity::class.java)
                    .putExtra(AgentsActivity.EXTRA_AGENT, where.removePrefix("agent:")))
                else -> withHome(c, code, Intent(c, ChatActivity::class.java))
            }
        }

        private var waiting = 0

        /** Opens `target` with the home screen under it, so Back goes home instead of leaving the app. */
        private fun withHome(c: Context, code: Int, target: Intent) = PendingIntent.getActivities(c, code,
            arrayOf(Intent(c, MainActivity::class.java), target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /**
         * One notification for everything waiting on December (browser requests, missed calls): it counts them
         * and opens the Approvals screen, which clears it.
         */
        fun approvalNotice(c: Context, latest: String, url: String = "") {
            waiting++
            // the page it is about; without one, the decisions
            val open = PendingIntent.getActivity(c, 6, Intent(c, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, AppNav.placeOf(c, url) ?: "decisions"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(c, Mochi.CHANNEL_NOTICES)
                .setSmallIcon(R.drawable.ic_stat_mochi)
                .setContentTitle(if (waiting == 1) "Mochi needs you" else "Mochi needs you: $waiting things waiting")
                .setContentText(latest)
                .setStyle(Notification.BigTextStyle().bigText(latest))
                .setNumber(waiting)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNote(c, "Mochi needs you"))
                .build()
            c.getSystemService(NotificationManager::class.java).notify(Mochi.NOTIFY_APPROVALS, n)
        }

        /** What anyone holding a locked phone sees instead of the real words (2026-12-03). */
        fun publicNote(c: Context, text: String): Notification =
            Notification.Builder(c, Mochi.CHANNEL_NOTICES).setSmallIcon(R.drawable.ic_stat_mochi).setContentTitle("Mochi")
                .setContentText(text).build()

        fun clearApprovalNotice(c: Context) {
            waiting = 0
            c.getSystemService(NotificationManager::class.java).cancel(Mochi.NOTIFY_APPROVALS)
        }

        /** Stop ringing (answered or declined). */
        fun stopRinging(c: Context) {
            ringing = null
            onRingStopped?.invoke()
            c.getSystemService(NotificationManager::class.java).cancel(Mochi.NOTIFY_RING)
        }

        private fun missed(c: Context, call: JSONObject) {
            stopRinging(c)
            approvalNotice(c, "Missed call: " + call.optString("question"))
            Thread { runCatching { Mochi.callDone(c, call.getString("id"), "missed") } }.start()
        }
    }
}
