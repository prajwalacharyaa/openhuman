package app.mochi.next

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/** App lock: asks for the fingerprint (or screen lock) when the app starts and after the phone's screen has gone off. */
object Gate {
    @Volatile var locked = true   // a fresh process always starts locked (when the option is on)
    private var watching = false

    fun watch(c: Context) {
        if (watching) return
        watching = true
        c.applicationContext.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) { locked = true }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }
}
