package app.mochi.next

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where the phone is, only when December or Mochi asks (the + menu, a call starting, or `mochi-phone location`):
 * never in the background on its own. The street or area name comes from the phone's own lookup (no extra service).
 * What is found also goes to the server (POST /app/location, kept in memory there), so Mochi can use it on a call.
 */
object Place {
    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun granted(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun fail(why: String) = JSONObject().put("ok", false).put("error", why)

    /** A fresh fix (15 s at most, else the last one the phone knows), as {ok, lat, lon, acc, at, place} or {ok:false, error}. Blocks: call off the main thread. */
    fun get(c: Context): JSONObject {
        if (!granted(c)) return fail("Location is off for Mochi Next: allow it in Settings > This phone.")
        val lm = c.getSystemService(LocationManager::class.java)
        if (!lm.isLocationEnabled) return fail("Location is turned off on the phone.")
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { lm.hasProvider(it) && lm.isProviderEnabled(it) } ?: return fail("The phone has no location source on.")
        var found: Location? = null
        val done = CountDownLatch(1)
        val sig = CancellationSignal()
        try {
            lm.getCurrentLocation(provider, sig, c.mainExecutor) { found = it; done.countDown() }   // not `pool`: it is waiting here
            if (!done.await(15, TimeUnit.SECONDS)) sig.cancel()
            if (found == null) found = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { lm.hasProvider(it) }.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) {
            return fail("Mochi Next has to be open on the phone to read the location.")
        }
        val l = found ?: return fail("The phone could not find where it is (no signal?).")
        return JSONObject().put("ok", true).put("lat", l.latitude).put("lon", l.longitude).put("acc", l.accuracy.toInt())
            .put("at", l.time / 1000).put("place", name(c, l.latitude, l.longitude))
    }

    /** "Thamel Marg, Kathmandu": the street, area and town from the phone's own address lookup; "" when it has none. */
    private fun name(c: Context, lat: Double, lon: Double): String {
        if (!Geocoder.isPresent()) return ""
        var a: Address? = null
        val done = CountDownLatch(1)
        val once = AtomicBoolean(false)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                Geocoder(c, Locale.ENGLISH).getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(list: MutableList<Address>) { if (once.compareAndSet(false, true)) { a = list.firstOrNull(); done.countDown() } }
                    override fun onError(msg: String?) { if (once.compareAndSet(false, true)) done.countDown() }
                })
                done.await(5, TimeUnit.SECONDS)
            } else {
                @Suppress("DEPRECATION") a = Geocoder(c, Locale.ENGLISH).getFromLocation(lat, lon, 1)?.firstOrNull()
            }
        } catch (e: Exception) { return "" }
        val x = a ?: return ""
        return listOf(x.thoroughfare, x.subLocality, x.locality ?: x.subAdminArea).filterNotNull().filter { it.isNotBlank() }.distinct()
            .joinToString(", ").ifEmpty { x.getAddressLine(0).orEmpty() }.take(200)
    }

    /** Tells the server (for Mochi on a call); quietly does nothing if it can't. */
    fun share(o: JSONObject) {
        if (!o.optBoolean("ok") || !Cfg.signedIn) return
        try {
            val b = JSONObject().put("lat", o.getDouble("lat")).put("lon", o.getDouble("lon")).put("acc", o.optInt("acc"))
                .put("at", o.optLong("at")).put("place", o.optString("place"))
            Net.client.newCall(Net.req("/app/location").post(b.toString().toRequestBody("application/json".toMediaType())).build()).execute().close()
        } catch (_: Exception) {}
    }

    /** Find, share, and call back on the main thread. */
    fun fetch(c: Context, done: (JSONObject) -> Unit) {
        pool.execute { val o = try { get(c) } catch (e: Exception) { fail("Could not read the location.") }; share(o); main.post { done(o) } }
    }
}
