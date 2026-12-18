package app.mochi.next

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Updates from inside the app: the newest "next-v" release on GitHub, checked against its published SHA256SUMS. */
object Updater {
    private const val API = "https://api.github.com/repos/prajwalacharyaa/openhuman/releases?per_page=20"
    class Rel(val tag: String, val ver: List<Int>, val apk: String, val apkName: String, val sums: String, val size: Long)

    private fun nums(tag: String): List<Int> =
        Regex("\\d+").findAll(tag.removePrefix("next-v")).map { it.value.toIntOrNull() ?: 0 }.toList()

    private fun newer(a: List<Int>, b: List<Int>): Boolean {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun current(ctx: Context): List<Int> = nums(
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0" } catch (e: Exception) { "0" })

    /** The newest release that is newer than this app, or null. */
    fun check(ctx: Context): Rel? {
        val rq = Request.Builder().url(API).header("Accept", "application/vnd.github+json").build()
        Net.client.newCall(rq).execute().use { r ->
            if (!r.isSuccessful) return null
            val arr = JSONArray(r.body?.string().orEmpty())
            var best: Rel? = null
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val tag = o.optString("tag_name")
                if (!tag.startsWith("next-v") || o.optBoolean("draft") || o.optBoolean("prerelease")) continue
                var apk = ""; var apkName = ""; var sums = ""; var size = 0L
                val assets = o.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j); val n = a.optString("name")
                    if (n.endsWith(".apk")) { apk = a.optString("browser_download_url"); apkName = n; size = a.optLong("size") }
                    if (n == "SHA256SUMS") sums = a.optString("browser_download_url")
                }
                if (apk.isEmpty() || sums.isEmpty()) continue
                val rel = Rel(tag, nums(tag), apk, apkName, sums, size)
                if (best == null || newer(rel.ver, best.ver)) best = rel
            }
            return best?.takeIf { newer(it.ver, current(ctx)) }
        }
    }

    /** Downloads, checks the checksum, then hands the file to Android's installer. Reports progress as (state, text). */
    fun install(ctx: Context, rel: Rel, say: (String, String) -> Unit) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            say("needsAllow", "Allow installs from Mochi Next, then tap Install again.")
            return
        }
        say("downloading", "Downloading " + rel.tag)
        val f = File(ctx.cacheDir, "update.apk")
        val md = MessageDigest.getInstance("SHA-256")
        Net.client.newCall(Request.Builder().url(rel.apk).build()).execute().use { r ->
            if (!r.isSuccessful) { say("failed", "Download failed (" + r.code + ")"); return }
            f.outputStream().use { out ->
                r.body!!.byteStream().use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n); md.update(buf, 0, n) }
                }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        val sums = Net.client.newCall(Request.Builder().url(rel.sums).build()).execute().use { it.body?.string().orEmpty() }
        val want = sums.lineSequence().map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size >= 2 && it[1].trimStart('*').endsWith(rel.apkName) }?.get(0)
        if (want == null || !want.equals(got, ignoreCase = true)) {
            f.delete(); say("failed", "The download did not match its checksum, so it was not installed."); return
        }
        val pi = ctx.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        pi.openSession(id).use { s ->
            s.openWrite("mochi.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val i = Intent(ctx, InstallResult::class.java)
            s.commit(PendingIntent.getBroadcast(ctx, id, i, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
        say("ready", "Installing " + rel.tag)
    }
}

/** Android's answer to the install: usually "ask the user to confirm". */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { ctx.startActivity(it) }
        }
    }
}

fun updateJson(state: String, text: String, rel: Updater.Rel? = null): String =
    JSONObject().put("state", state).put("text", text).put("version", rel?.tag ?: "").toString()
