package app.mochi.phone

import android.content.Context
import java.io.File

/**
 * Voice recognition (the on-phone speaker check) was taken out on 2026-12-17: its runtime (onnxruntime) was most of the
 * app's size (9 MB, now about a third of that). This keeps the calls the rest of the app makes, all doing nothing:
 * Stranger mode stays off and rest-wake stays "plain". `git log -- VoiceId.kt` has the old code. The phone's voice
 * files are left where they are until "Remove" is pressed in Settings (then they are deleted).
 */
object VoiceId {
    const val MIN_SECS = 1.0
    private fun dir(c: Context) = File(c.filesDir, "voice")

    fun downloaded(c: Context) = false
    fun enabled(c: Context) = false
    fun setEnabled(c: Context, on: Boolean) {}
    fun hasOwnPrint(c: Context) = false
    fun ownClips(c: Context): Int = 0
    fun download(c: Context, progress: (Float) -> Unit): Unit = throw IllegalStateException("Voice recognition was removed to keep the app small")
    fun teach(c: Context, clips: List<ShortArray>, fresh: Boolean = false): Float = throw IllegalStateException("Voice recognition was removed to keep the app small")
    fun remove(c: Context) { dir(c).deleteRecursively() }
    fun onFrame(c: Context, frame: ByteArray, mochiTalking: Boolean) {}
    fun check(c: Context, frames: List<ByteArray>, done: (Float?) -> Unit) = done(null)
    fun preload(c: Context) {}
    fun callEnded(c: Context) {}
}
