package app.mochi.next

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A live voice call with Mochi: the same /ws/live-voice session the old Mochi app and the browser page use.
 * The phone sends 16 kHz PCM16 in 100 ms frames; Mochi's voice comes back as PCM16 at the rate of the "ready" frame.
 * The call audio path (echo cancelling) lets you talk over Mochi to interrupt. A reconnect keeps the same call.
 */
object Voice {
    private const val RATE = 16_000
    private const val FRAME = 3_200
    private const val QUIET_FRAMES = 10
    private const val KEEPALIVE_FRAMES = 200
    private val main = Handler(Looper.getMainLooper())
    @Volatile var listener: ((String, JSONObject) -> Unit)? = null

    @Volatile var active = false; private set
    @Volatile var muted = false; private set
    @Volatile var silent = false; private set
    @Volatile private var answered = false
    @Volatile private var reconnecting = false
    @Volatile private var reconnects = 0
    @Volatile private var flush = false
    @Volatile private var cut = false
    @Volatile private var talkingAt = 0L
    @Volatile private var outRate = 24_000
    private var ws: WebSocket? = null
    private var dropped: WebSocket? = null
    private var threadId: String? = null
    private lateinit var app: Context
    private val playback = LinkedBlockingQueue<ByteArray>()
    private val http by lazy { Net.client.newBuilder().pingInterval(8, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build() }

    private fun say(kind: String, o: JSONObject) { main.post { listener?.invoke(kind, o) } }
    private fun status(t: String) = say("status", JSONObject().put("text", t))

    private fun request(): Request {
        val host = java.net.URI(Cfg.server).host
        return Request.Builder().url("wss://$host:8446/ws/live-voice?token=" + URLEncoder.encode(Cfg.token, "UTF-8")).build()
    }

    @Synchronized fun start(c: Context, thread: String?) {
        if (active) return
        app = c.applicationContext
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            say("ended", JSONObject().put("why", "The microphone permission is off. Turn it on in Settings > This phone.")); return
        }
        val req = try { request() } catch (e: Exception) { say("ended", JSONObject().put("why", "The server address is not valid.")); return }
        active = true; answered = false; muted = false; silent = false; cut = false; reconnecting = false; reconnects = 0
        threadId = thread?.takeIf { it.isNotEmpty() }
        playback.clear()
        try { app.startForegroundService(Intent(app, CallService::class.java)) } catch (_: Exception) {}
        val am = app.getSystemService(AudioManager::class.java)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        speaker(true)
        status("Connecting")
        ws = http.newWebSocket(req, Socket())
    }

    fun speaker(on: Boolean) {
        if (!::app.isInitialized) return
        val am = app.getSystemService(AudioManager::class.java)
        if (on) am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { am.setCommunicationDevice(it) }
        else am.clearCommunicationDevice()
    }
    fun mute(on: Boolean) { muted = on; if (active) status(if (on) "Muted. Mochi hears nothing." else "Listening") }
    fun quietText(on: Boolean) { silent = on; if (on) { playback.clear(); flush = true } }
    fun holdOn() { val s = ws ?: return; if (!active) return; cut = true; s.send("""{"type":"interrupt"}"""); playback.clear(); flush = true; status("Stopped. Go ahead.") }
    fun say(text: String) { ws?.send(JSONObject().put("type", "text").put("text", text).toString()) }
    /** A camera frame for the voice (CallCamera, only while Mochi may look); skipped while the line is still sending. */
    fun sendFrame(jpegB64: String) {
        val s = ws ?: return
        if (!active || s.queueSize() > 16_000L) return   // the voice first: a picture waits for an empty line
        s.send(JSONObject().put("type", "video").put("mime", "image/jpeg").put("data", jpegB64).toString())
    }

    @Synchronized fun end(why: String = "You hung up") {
        if (!active) return
        active = false
        main.post { CallCamera.close() }   // the camera never stays on after a call
        ws?.let { runCatching { it.send("""{"type":"stop"}"""); it.close(1000, "hang up") } }
        ws = null
        val am = app.getSystemService(AudioManager::class.java)
        am.clearCommunicationDevice(); am.mode = AudioManager.MODE_NORMAL
        app.stopService(Intent(app, CallService::class.java))
        say("ended", JSONObject().put("why", why).put("thread", threadId ?: ""))
    }

    private fun reconnect(why: String, from: WebSocket?) {
        if (!active) return
        synchronized(this) { if (from != null && from === dropped) return; dropped = from }
        if (!answered || reconnects >= 3) { end(why); return }
        reconnects++; reconnecting = true
        status("Reconnecting ($why)")
        main.postDelayed({
            synchronized(this) {
                if (!active) return@synchronized
                val old = ws; playback.clear()
                ws = http.newWebSocket(request(), Socket())
                old?.let { runCatching { it.cancel() } }
            }
        }, if (reconnects == 1) 300L else 1500L * (reconnects - 1))
    }

    private class Socket : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(JSONObject().put("type", "start").put("thread_id", threadId ?: JSONObject.NULL)
                .put("client_id", "mochi-next").put("input_sample_rate", RATE).put("agent", JSONObject.NULL)
                .put("reconnect", reconnecting).put("long_answers", false).toString())
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== ws) return
            val f = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (f.optString("type")) {
                "ready" -> {
                    answered = true
                    f.optString("thread_id").takeIf { it.isNotEmpty() && it != "null" }?.let { threadId = it; say("thread", JSONObject().put("id", it)) }
                    if (reconnecting) { reconnecting = false; reconnects = 0 }
                    outRate = f.optInt("output_sample_rate", 24_000).takeIf { it in 8_000..48_000 } ?: 24_000
                    Thread({ record(webSocket) }, "mochi-mic").start()
                    Thread({ play(webSocket, outRate) }, "mochi-speaker").start()
                    status("Listening")
                }
                "transcript" -> {
                    val role = f.optString("role")
                    if (role == "user" && f.optBoolean("final")) cut = false
                    say("line", JSONObject().put("role", role).put("text", f.optString("text")).put("final", f.optBoolean("final")))
                }
                "tool_started" -> status("Checking")
                "tool_finished", "turn_complete" -> { cut = false; status("Listening") }
                "interrupted" -> { playback.clear(); flush = true; cut = false }
                "error" -> { status("Error: " + f.optString("message")); if (f.optBoolean("fatal")) reconnect("the voice service closed", webSocket) }
                "closed" -> if (f.optString("reason") == "client") end() else reconnect("the voice service closed the call", webSocket)
            }
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket === ws && !cut) { talkingAt = System.currentTimeMillis(); playback.offer(bytes.toByteArray()) }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== ws) return
            if (response?.code == 401 || response?.code == 403) { end("The server refused the token"); return }
            reconnect("the connection dropped", webSocket)
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { if (webSocket === ws) reconnect("the server closed the call", webSocket) }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (webSocket === ws) reconnect("the server closed the call", webSocket) }
    }

    private fun audio(socket: WebSocket, body: () -> Unit) {
        try { body() } catch (e: Exception) { if (ws === socket) end("Audio problem: " + (e.message ?: "the microphone or speaker is busy")) }
    }

    private fun openMic(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 4))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("the microphone is busy") }
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); throw IllegalStateException("the microphone is busy (another app may be using it)") }
        return rec
    }

    private fun record(socket: WebSocket) = audio(socket) {
        val rec = openMic()
        val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true } else null
        val noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true } else null
        val buf = ByteArray(FRAME); val silence = ByteArray(FRAME); var quietSent = 0; var failed = 0
        // 2026-12-20 13:28: a slow line dropped the voice for minutes and nothing said so: say it, and when it is back
        var skipped = 0; var deafSaid = false
        try {
            while (active && ws === socket) {
                var n = 0
                while (n < FRAME && active) { val got = rec.read(buf, n, FRAME - n); if (got <= 0) break; n += got }
                if (n == FRAME) {
                    failed = 0
                    if (muted) {
                        quietSent++   // one second of silence tells the voice you stopped; then one frame every 20 s keeps the call open
                        if (quietSent <= QUIET_FRAMES || (quietSent - QUIET_FRAMES) % KEEPALIVE_FRAMES == 0) socket.send(silence.toByteString())
                        // muted a minute: say it again, in case the tap was by accident
                        if (quietSent % 600 == 0) status("Still muted. Mochi can't hear you: tap Mute to talk.")
                    } else if (socket.queueSize() > 64_000L) {   // a slow line: skip rather than fall behind
                        quietSent = 0; skipped++
                        if (skipped == 30 && !deafSaid) { deafSaid = true; status("Your connection is too slow: Mochi can't hear you right now.") }
                    } else {
                        quietSent = 0; skipped = 0
                        if (deafSaid) { deafSaid = false; status("Connection is back. Listening.") }
                        socket.send(buf.toByteString())
                    }
                } else if (active) {
                    Thread.sleep(100); failed++
                    if (failed > 30) throw IllegalStateException("the microphone gives no sound (another app may be using it)")
                }
            }
        } finally { runCatching { rec.stop() }; rec.release(); echo?.release(); noise?.release() }
    }

    private fun play(socket: WebSocket, rate: Int) = audio(socket) {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min, rate / 5 * 2)).build()
        try {
            track.play()
            while (active && ws === socket) {
                if (flush) { flush = false; track.pause(); track.flush(); track.play() }
                val chunk = playback.poll(200, TimeUnit.MILLISECONDS) ?: continue
                if (!flush && !silent) track.write(chunk, 0, chunk.size)
            }
        } finally { runCatching { track.stop() }; track.release() }
    }
}

/** Keeps the call's microphone alive when the screen is off or another app is in front. */
class CallService : Service() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("call", "Call with Mochi", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "call").setSmallIcon(R.drawable.ic_w_talk).setContentTitle("Call with Mochi")
            .setContentText("Tap to open").setOngoing(true).setShowWhen(true).setContentIntent(open).build()
        // with Location allowed, the call may also read where the phone is (`mochi-phone location`) with the screen off
        try {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                if (Place.granted(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        } catch (e: Exception) { startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
    }
    override fun onBind(i: Intent?): IBinder? = null
}
