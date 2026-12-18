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
