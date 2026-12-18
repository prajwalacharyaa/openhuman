package app.mochi.next

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Where the server address and token live (the app's private storage) and the one HTTP client. */
object Cfg {
    lateinit var app: Context
    fun init(c: Context) { if (!::app.isInitialized) app = c.applicationContext }
    private val p get() = app.getSharedPreferences("mochi", Context.MODE_PRIVATE)
    val server: String get() = p.getString("server", "").orEmpty()
    val token: String get() = p.getString("token", "").orEmpty()
    val signedIn: Boolean get() = server.isNotEmpty() && token.isNotEmpty()

    fun save(s: String, t: String): Boolean {
        val srv = s.trim().trimEnd('/')
        if (!srv.startsWith("https://") || srv.length > 200 || t.trim().length !in 8..400) return false
        p.edit().putString("server", srv).putString("token", t.trim()).apply()
        return true
    }

    fun clear() {
        p.edit().clear().apply()
        Ui.file().delete(); File(app.filesDir, "ui.etag").delete()
        Outbox.clear()
    }

    /** Set by Force stop: the app stays off (no boot start, no service) until the user opens it by hand. */
    var halted: Boolean
        get() = p.getBoolean("halted", false)
        set(v) { p.edit().putBoolean("halted", v).apply() }

    /** Keep the screen on while the app is open (on unless turned off). Brightness is not touched. */
    var keepOn: Boolean
        get() = p.getBoolean("keepon", true)
        set(v) { p.edit().putBoolean("keepon", v).apply() }

    var appLock: Boolean
        get() = p.getBoolean("applock", false)
        set(v) { p.edit().putBoolean("applock", v).apply() }

    var lastUpdateCheck: Long
        get() = p.getLong("upd_at", 0)
        set(v) { p.edit().putLong("upd_at", v).apply() }
}

/** Short timeouts so a dead link is noticed fast; the live-events client never times out a quiet read by itself. */
object Net {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true).build()
    val stream: OkHttpClient = client.newBuilder().readTimeout(55, TimeUnit.SECONDS).build()

    fun req(path: String): Request.Builder =
        Request.Builder().url(Cfg.server + path).header("Authorization", "Bearer " + Cfg.token)

    /** Only plain paths on the user's own server: never another address. */
    fun okPath(p: String) = p.startsWith("/") && !p.startsWith("//") && !p.contains("://") && p.length < 300 && !p.contains("\n")

    private fun host(): String = try { java.net.URI(Cfg.server).host ?: "" } catch (e: Exception) { "" }

    /**
     * Where a request may go: "/path" (the server's app address), "core:/path" (Mochi's core, port 8446, same host) or a
     * full https address on the same host (approval pages: they trust the tailnet itself, so no token goes there).
     */
    fun okTarget(p: String): Boolean = when {
        p.startsWith("core:/") -> okPath(p.substring(5))
        p.startsWith("https://") -> try { java.net.URI(p).host == host() && p.length < 400 && !p.contains("\n") } catch (e: Exception) { false }
        else -> okPath(p)
    }

    fun build(p: String): Request.Builder = when {
        p.startsWith("core:/") -> Request.Builder().url("https://" + host() + ":8446" + p.substring(5)).header("Authorization", "Bearer " + Cfg.token)
        p.startsWith("https://") -> Request.Builder().url(p)
        else -> req(p)
    }
}

/** The screens come from the user's server, not from this app: cached on the phone so the app opens at once. */
object Ui {
    fun file() = File(Cfg.app.filesDir, "ui.html")
    private fun etagFile() = File(Cfg.app.filesDir, "ui.etag")
    fun cached(): String? = file().takeIf { it.exists() && it.length() > 0 }?.readText()

    /** Asks the server for the screens (a 304 when nothing changed). Calls back (ok, changed, httpCode). */
    fun refresh(done: (Boolean, Boolean, Int) -> Unit) {
        Thread {
            try {
                val b = Net.req("/app/ui")
                if (cached() != null) etagFile().takeIf { it.exists() }?.readText()?.let { b.header("If-None-Match", it) }
                Net.client.newCall(b.build()).execute().use { r ->
                    when {
                        r.code == 304 -> done(true, false, 304)
                        r.isSuccessful -> {
                            val body = r.body?.string().orEmpty()
                            if (body.length < 500) return@use done(false, false, r.code)
                            val tmp = File(Cfg.app.filesDir, "ui.tmp"); tmp.writeText(body)
                            tmp.renameTo(file())
                            r.header("ETag")?.let { etagFile().writeText(it) }
                            done(true, true, r.code)
                        }
                        else -> done(false, false, r.code)
                    }
                }
            } catch (e: Exception) { done(false, false, 0) }
        }.start()
    }
}
