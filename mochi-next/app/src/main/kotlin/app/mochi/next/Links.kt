package app.mochi.next

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONObject

/** Opening web links outside the app: Maps for directions, the browser for the rest. Only https. */
object Links {
    private fun safe(u: String) = u.startsWith("https://") && u.length <= 4000

    private fun view(u: String) = Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens it now (only while the app is on screen: Android blocks it from the background). */
    fun openNow(c: Context, u: String): Boolean = safe(u) && runCatching { c.startActivity(view(u)) }.isSuccess

    /** A link Mochi sends (mochi-phone maps / open): opened at once while Mochi Next is on screen, else a notification to tap. */
    fun fromMochi(c: Context, u: String): JSONObject {
        if (!safe(u)) return JSONObject().put("ok", false).put("error", "only https links")
        if (Link.onScreen && openNow(c, u)) return JSONObject().put("ok", true).put("result", "opened on the phone")
        if (c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return JSONObject().put("ok", false).put("error", "the phone's notifications are off for Mochi Next, so the link can't be shown")
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("links", "Links and directions from Mochi", NotificationManager.IMPORTANCE_HIGH))
        val maps = u.startsWith("https://www.google.com/maps")
        val tap = PendingIntent.getActivity(c, u.hashCode(), view(u), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, "links").setSmallIcon(R.drawable.ic_w_talk)
            .setContentTitle(if (maps) "Directions from Mochi: tap to open Maps" else "Link from Mochi: tap to open")
            .setContentText(Uri.parse(u).let { runCatching { it.getQueryParameter("destination") }.getOrNull() ?: it.host ?: u })
            .setContentIntent(tap).setAutoCancel(true).build()
        nm.notify(u.hashCode(), n)
        return JSONObject().put("ok", true).put("result", "sent to the phone as a notification: December taps it to open")
    }
}
