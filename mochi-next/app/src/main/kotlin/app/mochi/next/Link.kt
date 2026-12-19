package app.mochi.next

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.net.Network
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Everything the user sends is written here first, so it survives a dropped link, a closed app, a restart. */
object Outbox {
    class Row(val seq: Long, val id: String, val path: String, val body: String)

    private class Db(c: Context) : SQLiteOpenHelper(c, "outbox.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) {
            d.execSQL("CREATE TABLE o(seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE, path TEXT, body TEXT, created INTEGER)")
        }
        override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) {}
    }
    private val db by lazy { Db(Cfg.app).writableDatabase }

    @Synchronized fun add(path: String, body: String): String {
        val id = UUID.randomUUID().toString()
        db.insert("o", null, ContentValues().apply {
            put("id", id); put("path", path); put("body", body); put("created", System.currentTimeMillis())
        })
        return id
    }
    @Synchronized fun peek(): Row? = db.rawQuery("SELECT seq,id,path,body FROM o ORDER BY seq LIMIT 1", null).use {
        if (it.moveToFirst()) Row(it.getLong(0), it.getString(1), it.getString(2), it.getString(3)) else null
    }
    @Synchronized fun done(seq: Long) { db.delete("o", "seq=?", arrayOf(seq.toString())) }
    @Synchronized fun count(): Int = db.rawQuery("SELECT COUNT(*) FROM o", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    @Synchronized fun clear() { db.delete("o", null, null) }
}

/**
 * The live link to the server: one sender (in order, never two at once, each item with its own key so the server
 * can replay it safely), one live-events reader, and an instant retry when the network comes back.
 */
object Link {
    @Volatile var online = false
    @Volatile var listener: ((String, String) -> Unit)? = null   // (kind, json) -> the page
    private val lock = Object()
    private var started = false
    private val delays = longArrayOf(300, 700, 1500, 3000, 5000)   // never a long wait

    fun kick() { synchronized(lock) { lock.notifyAll() } }
    private fun pause(ms: Long) { synchronized(lock) { try { lock.wait(ms) } catch (_: InterruptedException) {} } }
    private fun emit(kind: String, json: String) { listener?.invoke(kind, json) }

    fun status(): String = JSONObject().put("online", online).put("queued", Outbox.count()).toString()
    private fun markOnline(v: Boolean) { if (online != v) { online = v; emit("status", status()) } }

    @Synchronized fun start(ctx: Context) {
        Cfg.init(ctx)
        if (started) return
        started = true
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { kick() }
            override fun onLost(n: Network) { markOnline(false) }
        })
        Thread({ sendLoop() }, "mochi-send").apply { isDaemon = true }.start()
        Thread({ eventLoop() }, "mochi-events").apply { isDaemon = true }.start()
    }

    private fun sendLoop() {
        var tries = 0
        while (true) {
            if (!Cfg.signedIn) { pause(30000); continue }
            val row = Outbox.peek()
            if (row == null) { pause(30000); tries = 0; continue }
            try {
                val rq = Net.build(row.path).header("Idempotency-Key", row.id)
                    .post(row.body.toRequestBody("application/json".toMediaType())).build()
                Net.client.newCall(rq).execute().use { r ->
                    val code = r.code
                    val text = r.body?.string().orEmpty()
                    markOnline(true)
                    // 5xx, 408, 429 and 409 (the server is still working on this key): try again. Anything else is final.
                    if (code >= 500 || code == 408 || code == 429 || code == 409) throw IOException("retry $code")
                    Outbox.done(row.seq)
                    tries = 0
                    emit("sent", JSONObject().put("id", row.id).put("status", code).put("body", text.take(20000)).toString())
                    emit("status", status())
                }
            } catch (e: IOException) {
                markOnline(false)
                emit("status", status())
                pause(delays[minOf(tries++, delays.size - 1)])
            }
        }
    }

    private val done = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /** Set while Mochi Next is on screen: opens, lets look or closes the call camera; "" when done, else why not. */
    @Volatile var cameraHook: ((String) -> String)? = null
    /** Mochi Next is on screen: a link from Mochi opens at once instead of as a notification. */
    @Volatile var onScreen = false
    private val NEXT_ACTIONS = setOf("location.get", "camera.open", "camera.look", "camera.close", "link.open")

    /**
     * What Mochi asks of this phone (mochi-ring "phone" events). Only what the old Mochi app can't do is answered here
     * (where the phone is); everything else is left to that app.
     */
    private fun phoneJob(data: String) {
        val job = runCatching { JSONObject(data) }.getOrNull() ?: return
        val id = job.optString("id")
        val action = job.optString("action")
        if (action !in NEXT_ACTIONS || !id.matches(Regex("[0-9a-f]{32}")) || !done.add(id)) return
        if (done.size > 100) done.remove(done.first())
        Thread({
            val o = if (action == "link.open") Links.fromMochi(Cfg.app, job.optJSONObject("args")?.optString("url").orEmpty())
            else if (action.startsWith("camera.")) {
                val why = cameraHook?.invoke(action) ?: "Mochi Next is not open on the phone, so the camera can't open."
                if (why.isEmpty()) JSONObject().put("ok", true).put("done", action) else JSONObject().put("ok", false).put("error", why)
            } else try { Place.get(Cfg.app) } catch (e: Exception) { JSONObject().put("ok", false).put("error", "could not read the location") }
            val answer = if (action == "link.open") o
                         else if (o.optBoolean("ok")) JSONObject().put("ok", true).put("result", JSONObject(o.toString()).apply { remove("ok") })
                         else JSONObject().put("ok", false).put("error", o.optString("error"))
            try {
                Net.client.newCall(Net.req("/phone/$id/result").post(answer.toString().toRequestBody("application/json".toMediaType())).build()).execute().close()
            } catch (_: Exception) {}
        }, "mochi-place").apply { isDaemon = true }.start()
    }

    private fun eventLoop() {
        var tries = 0
        while (true) {
            if (!Cfg.signedIn) { pause(30000); continue }
            try {
                val rq: Request = Net.req("/events?ping=20&steps=0").header("Accept", "text/event-stream").build()
                Net.stream.newCall(rq).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("events ${r.code}")
                    markOnline(true); tries = 0
                    kick()   // back online: send what is waiting now
                    val src = r.body!!.source()
                    var event = ""
                    while (true) {
                        val line = src.readUtf8Line() ?: throw IOException("closed")
                        when {
                            line.startsWith("event:") -> event = line.substring(6).trim()
                            line.startsWith("data:") -> { val d = line.substring(5).trim(); if (event == "phone") phoneJob(d); emit("event", d) }
                            line.isEmpty() -> event = ""
                        }
                    }
                }
            } catch (e: Exception) {
                markOnline(false)
                pause(delays[minOf(tries++, delays.size - 1)])
            }
        }
    }
}
