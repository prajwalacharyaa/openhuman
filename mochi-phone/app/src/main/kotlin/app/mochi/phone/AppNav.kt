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
    /** Screen names the server may send, with what each is (mochi-phone screen lists these). */
    val SCREENS = linkedMapOf(
        "home" to "Home", "control" to "the control page (rooms, browser, jobs, graphs)", "chats" to "all chats", "chat" to "the latest chat (arg new: a new chat)",
        "memory" to "Memory", "inbox" to "Inbox", "reminders" to "Reminders", "maps" to "Maps (arg: work, memory, agents, server or projects)",
        "settings" to "Settings (arg: a page: laptop, calls, chat, security, claude, trading, server, about)",
        "doing" to "Home (what Mochi is doing: tap Mochi for the log)", "agents" to "the agents (arg: an agent's name)",
        "trading" to "Portfolio & market (arg: a tab, or a stock symbol)", "abilities" to "Phone abilities", "books" to "Books (December's library)",
        "room" to "the room (arg: a meeting's id: that meeting)",
        "call" to "the call screen", "browser" to "Mochi's server browser, live (while it's browsing)")
    private val TABS = listOf("trades", "holdings", "ipo", "watchlist", "market", "journal", "calendar")

    fun open(c: Context, screen: String, arg: String): JSONObject {
        val s = screen.trim().lowercase().let { if (it == "research" || it == "portfolio") "trading" else it }
        val a = arg.trim()
        val intent = when (s) {
            "home", "control", "chats", "memory", "inbox", "reminders", "maps", "settings" -> {
                if (s == "settings" && a.isNotEmpty()) {
                    SettingsNav.PAGES[a.lowercase().split(" ").last()]?.let(SettingsNav::ask)
                        ?: return fail("no settings page called $a; pages: ${SettingsNav.PAGES.keys.joinToString()}")
                }
                val tab = if (s == "maps" && a.lowercase() in setOf("work", "memory", "agents", "server", "projects")) "maps:${a.lowercase()}" else s
                Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
            }
            "chat" -> Intent(c, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_NEW, a.lowercase() == "new")
            // the old "what Mochi is doing" page is gone (2026-12-06): Home shows it (tap Mochi for the whole log)
            "doing" -> Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "home")
            "agents" -> Intent(c, AgentsActivity::class.java).apply {
                // by id or by the name December says ("nadia" is the agent "linkedin"): an unknown id showed an empty page
                if (a.isNotEmpty()) putExtra(AgentsActivity.EXTRA_AGENT, Agents.cached(c).firstOrNull {
                    it.name.equals(a, true) || it.display.equals(a, true) }?.name ?: a.lowercase())
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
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
        val what = SCREENS[s]!!.substringBefore(" (") + if (a.isNotEmpty()) " ($a)" else ""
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
