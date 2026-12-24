package app.mochi.phone

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every access Mochi can use on this phone, in one list (Settings > Phone access, 2026-12-24): what it is for, whether
 * it is on, and the Android screen that turns it on. Android lets no app switch these on by itself.
 */
object Access {
    private class Item(val id: String, val group: String, val name: String, val note: String, val need: Boolean,
                       val on: (Context) -> Boolean, val turnOn: (Activity) -> Unit)

    private fun held(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun app(c: Context) = Uri.parse("package:${c.packageName}")
    private fun permission(id: String, group: String, name: String, note: String, p: String, need: Boolean = false) =
        Item(id, group, name, note, need, { held(it, p) }, { ask(it, p) })
    private fun open(a: Activity, i: Intent) {
        runCatching { a.startActivity(i) }.onFailure { runCatching { a.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    /** Android asks once or twice, then never again: from then on only the app's page in Android's settings can. */
    private fun ask(a: Activity, p: String) {
        val asked = Mochi.prefs(a).getStringSet("asked", emptySet())!!
        if (p in asked && !a.shouldShowRequestPermissionRationale(p)) return open(a, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app(a)))
        Mochi.prefs(a).edit().putStringSet("asked", asked + p).apply()
        a.requestPermissions(arrayOf(p), 2)
    }

    private const val CALLS = "So Mochi can call you"
    private const val CONTROL = "Moving around the phone by voice"
    private const val READ = "What Mochi may read when you ask"
    private const val DO = "What Mochi may do when you ask"

    private val ITEMS = listOf(
        Item("notify", CALLS, "Notifications", "So a call can ring", true,
            { it.getSystemService(NotificationManager::class.java).areNotificationsEnabled() },
            { if (Build.VERSION.SDK_INT >= 33) ask(it, Manifest.permission.POST_NOTIFICATIONS) else
                open(it, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, it.packageName)) }),
        permission("mic", CALLS, "Microphone", "To hear you on a call", Manifest.permission.RECORD_AUDIO, true),
        permission("camera", CALLS, "Camera", "On a call, to show Mochi something. It sees only when you let it look", Manifest.permission.CAMERA),
        Item("fullscreen", CALLS, "Full-screen calls", "A call shows on the locked screen", true,
            { Build.VERSION.SDK_INT < 34 || it.getSystemService(NotificationManager::class.java).canUseFullScreenIntent() },
            { if (Build.VERSION.SDK_INT >= 34) open(it, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app(it))) }),
        Item("background", CALLS, "Run in the background", "So calls and alerts arrive with the app closed", true,
            { it.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(it.packageName) },
            { open(it, @android.annotation.SuppressLint("BatteryLife") Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app(it))) }),
        // two switches in one: Mochi's own, then Android's accessibility
        Item("accessibility", CONTROL, "Phone control (accessibility)",
            "“Go home”, “swipe left”, “open YouTube”. In Android: Accessibility, Mochi phone control. Your screen is never sent anywhere", true,
            { PhoneControl.allowed(it) && PhoneControl.connected() },
            { PhoneControl.setAllowed(it, true); if (!PhoneControl.connected()) PhoneControl.openAndroidSettings(it) }),
        Item("assistant", CONTROL, "Assistant button", "Long-press the power button to talk to Mochi", false,
            { it.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) },
            { open(it, Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }),
        permission("contacts", READ, "Contacts", "To find who you want to call or text", Manifest.permission.READ_CONTACTS),
        permission("calllog", READ, "Call history", "“Who called me?”", Manifest.permission.READ_CALL_LOG),
        permission("sms", READ, "Texts", "“Read my last text”", Manifest.permission.READ_SMS),
        permission("calendar", READ, "Phone calendar", "“What’s on today?” It only reads", Manifest.permission.READ_CALENDAR),
        Item("messages", READ, "Message notifications", "“Check the message that just arrived”", false,
            { it.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(it, MochiNotifications::class.java)) },
            { open(it, Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(it, MochiNotifications::class.java).flattenToString())) }),
        permission("call", DO, "Place calls", "After you say yes to the name and number", Manifest.permission.CALL_PHONE),
        permission("sim", DO, "Choose the SIM", "To call from the right one", Manifest.permission.READ_PHONE_STATE),
        permission("send", DO, "Send texts", "You tap Confirm for each one", Manifest.permission.SEND_SMS),
        Item("lock", DO, "Lock the screen", "When a sleep timer ends a call", false, { LockAdmin.allowed(it) }, { open(it, LockAdmin.ask(it)) }),
        Item("install", DO, "Install its own updates", "Android still asks you each time", true, { Updater.allowed(it) }, { open(it, Updater.allowIntent(it)) }),
    )

    fun list(c: Context): JSONArray = JSONArray().also { out ->
        for (i in ITEMS) out.put(JSONObject().put("id", i.id).put("group", i.group).put("name", i.name).put("note", i.note)
            .put("need", i.need).put("on", runCatching { i.on(c) }.getOrDefault(false)))
    }

    fun turnOn(a: Activity, id: String) { ITEMS.firstOrNull { it.id == id }?.turnOn?.invoke(a) }
}
