package app.mochi.phone

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Waiting quietly for "Mochi", on the phone only, while a call rests (a silence) or is frozen ("Mochi, freeze"):
 * Android's on-device speech recognizer listens, and "Mochi" alone wakes it in both states ("Mochi, what's the
 * time?" wakes it and the words are passed on). "Unfreeze" works too. Nothing leaves the phone; anything else said
 * is ignored.
 *
 * Quiet while waiting (December 2026-11-28: "the voice is going off and on again and again"): the recognizer plays a
 * start/stop sound each round, so the system and notification sounds are muted while it listens (put back after),
 * a round is as long as the recognizer allows (a segmented session where the phone supports one), and the wake
 * itself is one short vibration.
 */
object Unfreeze {
    private const val LISTEN_MS = 30_000L
    // "Mochi" as phones mishear it (Moshi, Moti, Mosi, Muchi, Moji, Mochie), one word of the sentence, or two
    // ("mo chi", "mo she"): 2026-11-29, December shouted "Mochi, Mochi" during a rest and nothing woke
    private val NAME = Regex("m[ou]{1,2}(c{1,2}h?|tch|sh|s|t|j|z)(i|ii|ee|ie|y)s?")  // no plain "e": "mute", "mote" are words
    // and in Devanagari, searched in the whole sentence: where \W is ASCII-only (plain Java), splitting into words
    // breaks Devanagari apart; this works whichever way the phone's regex treats it
    private val NAME_NE = Regex("मोची|मोचि|मुची|मोशी|मोटी")
    private val UNFREEZE = Regex("\\b(un|on|an|en)\\s?fr(ee|ie|i|e)+[sz]e?\\b|अनफ्रीज")
    // The sentence that asked for silence is often still being said when listening starts ("Mochi, stop there",
    // "Mochi, mute, not here"): for this long after a freeze only a plain "unfreeze" brings Mochi back
    // (2026-11-16: four freezes ended by themselves within 1 to 17 seconds). Resting has no such sentence.
    private const val SETTLE_MS = 6_000L
    // the streams the recognizer's start/stop sounds play on, muted while waiting
    private val QUIET_STREAMS = intArrayOf(AudioManager.STREAM_SYSTEM, AudioManager.STREAM_NOTIFICATION)
    @Volatile private var startedAt = 0L
    // "Mochi" seen in the words still being said: the wake comes this soon, with what was heard so far, unless the
    // whole sentence arrives first (shouting "Mochi" again and again may never end a sentence)
    private const val PARTIAL_WAKE_MS = 1_200L
    private var partialWake: Runnable? = null
    // how the wait went, for the server's log (counts and near-miss single words only; never a sentence)
    private var rounds = 0
    private var sentences = 0
    private val errors = mutableMapOf<Int, Int>()
    private val nearNames = linkedSetOf<String>()
    private var lastRoundAt = 0L
    private var fastErrors = 0
    // the loudest sound the recognizer got (dB, its own scale: about -2 is silence, 10 is talking): tells "it heard
    // nothing" (the mic was blocked) from "it heard but didn't understand"
    private var loudest = -100f
    private val main = Handler(Looper.getMainLooper())

    private var app: Context? = null
    private var recognizer: SpeechRecognizer? = null
    private var onBack: ((String) -> Unit)? = null
    private var listening = false
    /** Frozen (December asked for silence): the settle time applies. */
    private var afterFreeze = false
    private var heard = ""
    private val muted = mutableListOf<Int>()

    /** The recognizer has the microphone: the call sends silence meanwhile. */
    @Volatile var needsMic = false
        private set

    /** Starts listening. Null when saying "Mochi" works, else why only a tap does. */
    @Synchronized
    fun start(c: Context, afterFreeze: Boolean = false, back: (String) -> Unit): String? {
        stop()
        this.afterFreeze = afterFreeze
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(c)) return "this phone has no on-device speech recognition"
        app = c.applicationContext
        onBack = back
        listening = true
        startedAt = android.os.SystemClock.elapsedRealtime()
        rounds = 0; sentences = 0; errors.clear(); nearNames.clear(); fastErrors = 0; loudest = -100f
        needsMic = true
        quiet(true)
        main.postDelayed({ listen() }, 300)
        return null
    }

    @Synchronized
    fun stop() {
        if (listening) report("stopped")
        listening = false
        partialWake = null
        main.removeCallbacksAndMessages(null)
        recognizer?.let { r -> main.post { r.destroy() } }
        recognizer = null
        needsMic = false
        onBack = null
        // after the recognizer's last sound has played, the phone's sounds come back
        main.postDelayed({ if (!listening) quiet(false) }, 600)
    }

    /** One listening round (restarted until Mochi wakes). */
    private fun listen() {
        val c = app ?: return
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(c)
        recognizer = r
        rounds++
        lastRoundAt = android.os.SystemClock.elapsedRealtime()
        r.setRecognitionListener(object : RecognitionListener {
            // the whole sentence ("Mochi, what's the time?"), so it can be passed on
            override fun onResults(results: Bundle) { sentences++; if (says(results)) back(r) else done(r) }
            override fun onSegmentResults(segmentResults: Bundle) { sentences++; if (says(segmentResults)) back(r) }
            override fun onEndOfSegmentedSession() = done(r)
            override fun onPartialResults(results: Bundle) {
                if (partialWake != null || !says(results, partial = true)) return
                val wake = Runnable { if (recognizer === r) back(r) }
                partialWake = wake
                main.postDelayed(wake, PARTIAL_WAKE_MS)
            }
            override fun onError(error: Int) {
                errors[error] = (errors[error] ?: 0) + 1
                done(r)
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { if (rmsdB > loudest) loudest = rmsdB }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, LISTEN_MS)
            // one long session that hands over each sentence, instead of a round (and its sounds) per sentence;
            // a phone that can't ignores it and ends the round as before
            .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
        main.postDelayed({ if (recognizer === r) r.startListening(intent) }, 150) // the call's mic lets go first
        main.postDelayed({ done(r) }, LISTEN_MS + 2_000)
    }

    private fun says(results: Bundle, partial: Boolean = false): Boolean =
        results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().any { said ->
            val text = said.lowercase().replace("'", "")
            val words = text.split(Regex("\\W+")).filter { it.isNotEmpty() }
            val named = words.any { NAME.matches(it) } || words.zipWithNext().any { (a, b) -> NAME.matches(a + b) } ||
                NAME_NE.containsMatchIn(text)
            val settled = !afterFreeze || android.os.SystemClock.elapsedRealtime() - startedAt > SETTLE_MS
            val wakes = UNFREEZE.containsMatchIn(text) || (named && settled)
            // a near miss ("much", "mocha", "machi"): kept as the single word, so the log shows what the phone hears
            if (!wakes && !partial) words.filter { it.length in 3..7 && it[0] == 'm' && it != "me" }.forEach {
                if (nearNames.size < 12) nearNames.add(it)
            }
            wakes.also { if (it) heard = said }
        }

    /** Not a wake: listen again while still waiting. */
    private fun done(r: SpeechRecognizer) {
        if (recognizer !== r) return
        recognizer = null
        partialWake?.let { main.removeCallbacks(it) }
        partialWake = null
        r.destroy()
        if (listening && onBack != null) {
            // a round that ends at once, again and again (the recognizer busy or failing): wait longer between
            // tries instead of spinning, and say so in the log once
            val quick = android.os.SystemClock.elapsedRealtime() - lastRoundAt < 1_500
            fastErrors = if (quick) fastErrors + 1 else 0
            if (fastErrors == 10) report("the recognizer keeps stopping at once")
            main.postDelayed({ if (listening) listen() }, if (fastErrors >= 5) 2_000L else 250L) // keep listening while waiting
        } else {
            needsMic = false
        }
    }

    private fun back(r: SpeechRecognizer) {
        if (recognizer !== r) return
        report("woke")
        listening = false
        needsMic = false
        val then = onBack
        val words = heard
        done(r)
        buzz()
        main.postDelayed({ quiet(false) }, 600)
        then?.invoke(words)
    }

    /** Mutes (true) or puts back (false) the streams the recognizer's sounds play on; only what this muted. */
    @Synchronized
    private fun quiet(on: Boolean) {
        val am = app?.getSystemService(AudioManager::class.java) ?: return
        if (on) {
            for (s in QUIET_STREAMS) {
                if (s in muted || am.isStreamMute(s)) continue
                // muting the notification stream can need Do Not Disturb access on some phones: then it stays on
                if (runCatching { am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0) }.isSuccess) muted.add(s)
            }
        } else {
            for (s in muted) runCatching { am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) }
            muted.clear()
        }
    }

    /** How the wait went, to the server's app log (no AI there): rounds, errors by code, sentences heard and the
     *  near-miss words, so a "Mochi" that woke nothing can be read afterwards (2026-11-29: there was no trace). */
    private fun report(how: String) {
        val c = app ?: return
        val secs = (android.os.SystemClock.elapsedRealtime() - startedAt) / 1000
        if (how == "woke" && secs < 60 && errors.isEmpty()) return   // a quick wake needs no note
        Crashes.note(c, "wake listener $how after $secs s: $rounds rounds, $sentences sentences heard, loudest " +
            "${"%.1f".format(loudest)} dB, errors " +
            errors.entries.joinToString(",") { "${it.key}x${it.value}" }.ifEmpty { "none" } +
            ", words near \"Mochi\": " + nearNames.joinToString(" ").ifEmpty { "none" })
    }

    /** One short buzz: Mochi heard its name. */
    private fun buzz() {
        val c = app ?: return
        runCatching {
            c.getSystemService(VibratorManager::class.java).defaultVibrator
                .vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        }
    }
}
