package app.mochi.next

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews

/** Quick widget: four big buttons straight into the app. */
class MochiWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val v = RemoteViews(ctx.packageName, R.layout.widget_mochi)
        v.setOnClickPendingIntent(R.id.w_title, go(ctx, 0, "Home", ""))
        v.setOnClickPendingIntent(R.id.w_ask, go(ctx, 1, "Home", "ask"))
        v.setOnClickPendingIntent(R.id.w_talk, go(ctx, 2, "Home", "talk"))
        v.setOnClickPendingIntent(R.id.w_ok, go(ctx, 3, "Notifications", "needs"))
        v.setOnClickPendingIntent(R.id.w_web, go(ctx, 4, "Browser", ""))
        for (id in ids) mgr.updateAppWidget(id, v)
    }

    private fun go(ctx: Context, code: Int, room: String, act: String): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .setData(Uri.parse("mochi://go/" + room + "/" + act))   // makes each button's intent different
            .putExtra("room", room).putExtra("act", act)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
