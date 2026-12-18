package app.mochi.next

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Keeps the link to the server alive while the app is closed or between screens (a normal, visible notification). */
class LinkService : Service() {
    override fun onCreate() {
        super.onCreate()
        Cfg.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("link", "Connection to your server", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, note("Connecting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        Link.start(this)
        // keep the notification text true (the page also gets this through the activity's own listener)
        Thread({
            var last = ""
            while (true) {
                val t = if (Link.online) "Connected" else "Offline, " + Outbox.count() + " waiting. Sending as soon as the server is back."
                if (t != last) { last = t; nm.notify(1, note(t)) }
                try { Thread.sleep(2000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "mochi-note").apply { isDaemon = true }.start()
    }

    private fun note(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "link").setSmallIcon(R.drawable.ic_w_talk).setContentTitle("Mochi Next")
            .setContentText(text).setOngoing(true).setShowWhen(false).setContentIntent(open).build()
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Cfg.init(ctx)
        if (Cfg.signedIn && !Cfg.halted) try { ctx.startForegroundService(Intent(ctx, LinkService::class.java)) } catch (_: Exception) {}
    }
}
