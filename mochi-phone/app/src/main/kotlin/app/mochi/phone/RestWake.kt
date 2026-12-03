package app.mochi.phone

import android.content.Context

/**
 * Waking a resting call (2026-12-03). The call rests after 45 s of nobody talking; it used to hand the microphone to
 * Android's on-device speech recognizer and wait for "Mochi". On December's phone that never worked: six waits
 * (29 Nov - 1 Dec) heard speech (loudness ~10 dB, "talking") but every round ended "no match" (error 7), so only a tap
 * woke the call.
 *
 * Now the call keeps its own microphone and nothing leaves the phone while it rests. This listens to those frames:
 * a stretch of speech is checked against December's voiceprint (the same check as stranger mode, VoiceId) and, if
 * it's December, the call wakes and the stretch itself, with the half second before it, is sent on, so "Mochi,
 * what's the time?" is heard and answered as said. Without a voiceprint (voice recognition not set up) only clear,
 * sustained speech wakes it, louder than the room. Anyone else, a TV, a short noise: nothing is sent.
 */
object RestWake {
    private const val PRE_FRAMES = 5          // 500 ms kept from before the speech started (the first word)
    private const val CHECK_FRAMES = 8        // 800 ms of speech, then the voice check
    private const val RECHECK_FRAMES = 20     // "not you" at 0.8 s: the longer stretch is checked once more
    private const val END_FRAMES = 6          // 600 ms of quiet ends a stretch
    private const val MAX_FRAMES = 60         // never hold more than 6 s
    private const val PLAIN_FRAMES = 12       // no voiceprint: 1.2 s of clear speech wakes the call
    private const val PLAIN_LOUDER = 4.0      // …this many times the room's own level
    // December's own voice scores 0.27-0.33 on a bad line (2026-12-02, 5 of 11 stretches of a call alone), under
    // stranger mode's 0.35: waking asks less (a wrong wake costs little: Mochi hears a sentence and answers it)
    private const val WAKE_SCORE = 0.25f

    private val pre = ArrayDeque<ByteArray>()
    private val held = ArrayList<ByteArray>()
    private var noise = 300.0
    private var speech = 0
    private var quiet = 0
    private var active = false
    private var checks = 0
    @Volatile private var checking = false
    @Volatile private var decided: Boolean? = null
    private var segment = 0
    // for the server's log: how the rest went
    private var stretches = 0
    private var notYou = 0
    private var startedAt = 0L

    /** How this rest listens: "voice" (December's voiceprint) or "plain" (loud, sustained speech). */
    fun mode(c: Context) = if (VoiceId.enabled(c) && VoiceId.hasOwnPrint(c)) "voice" else "plain"

    /** A rest begins. */
    @Synchronized
    fun start(c: Context) {
        reset(); pre.clear(); stretches = 0; notYou = 0; startedAt = System.currentTimeMillis(); noise = 300.0
        if (mode(c) == "voice") VoiceId.preload(c)
    }

    /** The rest ended (a wake, a tap, the call ended): a short note for the server's log when something was heard. */
    @Synchronized
    fun stop(c: Context, how: String) {
        val secs = (System.currentTimeMillis() - startedAt) / 1000
        if (startedAt > 0 && (stretches > 0 || how != "woke")) {
            Crashes.note(c, "rest $how after $secs s (${mode(c)}): $stretches stretches of speech, $notYou not December's")
        }
        startedAt = 0; reset(); pre.clear()
    }

    private fun reset() {
        held.clear(); speech = 0; quiet = 0; active = false; checks = 0; checking = false; decided = null; segment++
    }

    /**
     * One 100 ms frame while resting. Returns the frames to send when the call should wake (the speech so far, with
     * what came just before it), else an empty list: nothing is sent.
     */
    @Synchronized
    fun frame(c: Context, frame: ByteArray): List<ByteArray> {
        val rms = rms(frame)
        val loud = rms > maxOf(noise * 2.5, 250.0)
        if (!active) {
            if (!loud) {
                noise = noise * 0.95 + rms * 0.05
                pre.addLast(frame); while (pre.size > PRE_FRAMES) pre.removeFirst()
                return emptyList()
            }
            active = true; stretches++
            held.clear(); held.addAll(pre); pre.clear()
        }
        held.add(frame)
        if (loud) { speech++; quiet = 0 } else quiet++
        if (decided == true) return wakeWith()
        val voice = mode(c) == "voice"
        if (!voice && speech >= PLAIN_FRAMES && rms > noise * PLAIN_LOUDER) return wakeWith()
        if (voice && !checking && ((checks == 0 && speech >= CHECK_FRAMES) || (checks == 1 && speech >= RECHECK_FRAMES))) {
            check(c)
        }
        if (quiet >= END_FRAMES || held.size > MAX_FRAMES) {
            // the stretch is over: let a running check still wake it if it says December, else forget it
            if (!checking) { if (decided == false || checks > 0) notYou++; reset() }
            else if (held.size > MAX_FRAMES) reset()
        }
        return emptyList()
    }

    private fun check(c: Context) {
        checking = true
        checks++
        val mine = segment
        val final = checks >= 2
        VoiceId.check(c, held.toList()) { score ->
            synchronized(this) {
                if (mine != segment) return@check
                val you = score != null && score >= WAKE_SCORE
                if (you) decided = true else if (final) decided = false
                checking = false
            }
        }
    }

    private fun wakeWith(): List<ByteArray> {
        val out = held.toList()
        reset()
        return out
    }

    private fun rms(frame: ByteArray): Double {
        var sum = 0.0
        val n = frame.size / 2
        for (i in 0 until n) {
            val s = ((frame[2 * i + 1].toInt() shl 8) or (frame[2 * i].toInt() and 0xff)).toShort().toDouble()
            sum += s * s
        }
        return if (n == 0) 0.0 else Math.sqrt(sum / n)
    }
}
