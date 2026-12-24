package app.mochi.phone

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/**
 * Mochi (or any agent) opening a screen of this app: "open settings", "show my holdings", "open NABIL".
 * A fixed list of screens, never taps on December's behalf; locking, unlocking and the wipe stay touch-only.
 * Android lets the app open a screen itself only while one of its screens is on view; otherwise December gets a
 * notification to tap (as for links).
 */
object AppNav {
    /** Screen names the server may send, with what each is (mochi-phone screen lists these). "now", "control" and
     *  "doing", the names of before 2026-12-24, still open Home and Live Operations. */
    val SCREENS = linkedMapOf(
        "home" to "Home", "decisions" to "Decisions", "work" to "Work", "companies" to "Companies (arg: a company's id)",
        "life" to "Life (the calendar, habits, to-dos)", "live" to "Live Operations", "chats" to "all chats", "chat" to "the latest chat (arg new: a new chat)",
        "memory" to "Memory", "inbox" to "Inbox", "reminders" to "Reminders", "maps" to "Maps (arg: work, memory, agents, server or projects)",
        "settings" to "Settings (arg: a page: laptop, calls, chat, security, claude, trading, server, about)",
        "files" to "the files you sent Mochi and the conversation log", "drafts" to "Nadia's LinkedIn drafts",
        "agents" to "the agents (arg: an agent's name)",
        "trading" to "Portfolio & market (arg: a tab, or a stock symbol)", "abilities" to "Phone abilities", "books" to "Books (December's library)",
        "room" to "the room (arg: a meeting's id: that meeting)",
        "call" to "the call screen", "browser" to "Mochi's server browser, live (while it's browsing)")
    private val TABS = listOf("trades", "holdings", "ipo", "watchlist", "market", "journal", "calendar")

    /** A link to one of Mochi's own pages ("https://<server>/life/") is a place in this app; null for any other link. */
    fun placeOf(c: Context, url: String): String? {
        val u = android.net.Uri.parse(url)
        if (u.scheme != "https" || u.host != Mochi.host(c) || u.port > 0) return null
        val parts = u.pathSegments.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "now"
        if (parts[0] !in setOf("decisions", "work", "companies", "life", "memory", "chats", "live", "agents", "browser", "settings")) return null
        return if (parts.size == 1) parts[0] else parts[0] + ":" + parts.drop(1).joinToString("/")
    }

    /** What opens [url]: this app for Mochi's own pages, else the phone's browser. */
    fun link(c: Context, url: String): Intent = placeOf(c, url)?.let { Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, it) }
        ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))

    fun open(c: Context, screen: String, arg: String): JSONObject {
        val s = screen.trim().lowercase().let { if (it == "research" || it == "portfolio") "trading" else it }
        val a = arg.trim()
        val intent = when (s) {
            "home", "now", "control", "doing", "decisions", "work", "companies", "life", "live", "chats", "memory", "inbox", "reminders", "files", "maps", "settings" -> {
                var tab = s
                if (s == "settings" && a.isNotEmpty()) {
                    val page = a.lowercase().split(" ").last()
                    val web = SettingsNav.WEB[page]
                    if (web != null) tab = "settings:$web" else SettingsNav.PAGES[page]?.let { SettingsNav.ask(it); tab = "phone-settings" }
                        ?: return fail("no settings page called $a; pages: ${(SettingsNav.PAGES.keys + SettingsNav.WEB.keys).joinToString()}")
                }
                if (s == "maps" && a.lowercase() in setOf("work", "memory", "agents", "server", "projects")) tab = "maps:${a.lowercase()}"
                if (s == "companies" && Regex("[a-z0-9-]{1,40}").matches(a.lowercase())) tab = "companies:${a.lowercase()}"
                Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
            }
            "chat" -> Intent(c, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_NEW, a.lowercase() == "new")
            "agents" -> Intent(c, MainActivity::class.java).apply {
                // by id or by the name December says ("nadia" is the agent "linkedin"): an unknown id showed an empty page
                val who = Agents.cached(c).firstOrNull { it.name.equals(a, true) || it.display.equals(a, true) }?.name
                putExtra(MainActivity.EXTRA_TAB, if (who == null) "agents" else "agents:$who")
            }
            "drafts" -> Intent(c, AgentsActivity::class.java).putExtra(AgentsActivity.EXTRA_AGENT, "linkedin")
            "trading" -> Intent(c, ResearchActivity::class.java).apply {
                if (a.lowercase() in TABS) putExtra(ResearchActivity.EXTRA_TAB, a.lowercase())
                else if (a.isNotEmpty()) putExtra(ResearchActivity.EXTRA_STOCK, a.uppercase())
            }
            "abilities" -> Intent(c, AbilitiesActivity::class.java)
            "books" -> Intent(c, BooksActivity::class.java)
            // with a meeting's id (mochi-phone screen room "<words>" finds it): that meeting, verdict first
            "room" -> Intent(c, RoomActivity::class.java).apply { if (a.isNotEmpty()) putExtra(RoomActivity.EXTRA_SESSION, a) }
            "call" -> if (Call.active) Intent(c, CallActivity::class.java) else return fail("no call is on")
            "browser" -> Intent(c, BrowserLiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            else -> return fail("no screen called $screen; screens: ${SCREENS.keys.joinToString()}")
        }
        val what = (SCREENS[s] ?: SCREENS["home"]!!).substringBefore(" (") + if (a.isNotEmpty()) " ($a)" else ""
        return show(c, intent, s.hashCode() xor a.hashCode(), "Mochi opened $what: tap to see it", what)
    }

    /** Opens [intent] now if the app is on view, else posts a notification December taps. */
    fun show(c: Context, intent: Intent, id: Int, title: String, what: String): JSONObject {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // over another app too, when Android allows it (2026-12-05: in YouTube, Mochi's Home became a notification)
        if ((AppLock.visible || PhoneControl.canOpenOver) && runCatching { c.startActivity(intent) }.isSuccess)
            return ok("opened $what on the phone")
        val tap = PendingIntent.getActivity(c, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, Mochi.CHANNEL_NOTICES)
            .setSmallIcon(R.drawable.ic_stat_mochi)
            .setContentTitle(title)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        c.getSystemService(NotificationManager::class.java).notify(id, n)
        return ok("the app isn't on screen: sent as a notification, December taps it to open $what")
    }

    private fun ok(result: String) = JSONObject().put("ok", true).put("result", result)
    private fun fail(error: String) = JSONObject().put("ok", false).put("error", error)
}
