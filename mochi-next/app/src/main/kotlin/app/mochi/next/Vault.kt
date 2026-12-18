package app.mochi.next

import android.app.Activity
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The server's encrypted vault, from this phone (the unlock service on the same host, port 8452), same method as the old
 * Mochi app: the phone makes its own 32 random bytes, the server adds them as a separate key of the vault (the vault
 * phrase authorises that once and is not kept). The bytes stay encrypted by an Android-keystore key that asks for the
 * fingerprint or screen lock on every single use. Lock, unlock and emergency wipe each need that check.
 * This app has its own key: the old app's key is not shared, so this phone is set up once here.
 */
object Vault {
    private const val ALIAS = "mochi-next-vault"
    private val JSON = "application/json".toMediaType()
    const val WIPE_WORDS = "DELETE EVERYTHING"

    private fun prefs(a: Activity) = a.getSharedPreferences("mochi-vault", Activity.MODE_PRIVATE)
    private fun url(path: String): String {
        val host = try { java.net.URI(Cfg.server).host ?: "" } catch (e: Exception) { "" }
        return "https://$host:8452$path"
    }

    fun enrolled(a: Activity) = prefs(a).contains("key")

    /** {"locked": bool} or throws. Blocking. */
    fun status(): JSONObject = Net.client.newCall(Request.Builder().url(url("/status")).build()).execute().use { JSONObject(it.body?.string() ?: "{}") }

    private fun post(path: String, body: JSONObject): JSONObject =
        Net.client.newCall(Request.Builder().url(url(path)).post(body.toString().toRequestBody(JSON)).build()).execute().use { r ->
            val reply = JSONObject(r.body?.string() ?: "{}")
            if (!r.isSuccessful) throw IllegalStateException(reply.optString("error", "the server said ${r.code}"))
            reply
        }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            .build())
        return gen.generateKey()
    }

    private fun authenticate(a: Activity, cipher: Cipher, title: String, onOk: (Cipher) -> Unit, onError: (String) -> Unit) {
        BiometricPrompt.Builder(a).setTitle(title).setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), a.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        result.cryptoObject?.cipher?.let(onOk) ?: onError("no cipher came back")
                    }
                    override fun onAuthenticationError(code: Int, msg: CharSequence) = onError(msg.toString())
                })
    }

    private fun deviceName() = (Build.MODEL ?: "phone").lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(30).ifEmpty { "phone" }

    /** Set this phone up. [done]: null on success or the reason (main thread). */
    fun enroll(a: Activity, phrase: String, done: (String?) -> Unit) {
        val cipher = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) } }
        catch (e: Exception) { return done("This phone can't keep the key safely: ${e.message}") }
        authenticate(a, cipher, "Set up Unlock server", { unlocked ->
            val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val sealed = try { unlocked.doFinal(raw) } catch (e: Exception) { raw.fill(0); return@authenticate done(e.message) }
            val iv = unlocked.iv
            val body = JSONObject().put("phrase", phrase).put("key", Base64.encodeToString(raw, Base64.NO_WRAP)).put("name", deviceName())
            raw.fill(0)
            Thread {
                val error = try { post("/enroll", body); null } catch (e: Exception) { e.message ?: "failed" }
                if (error == null) prefs(a).edit().putString("key", Base64.encodeToString(sealed, Base64.NO_WRAP))
                    .putString("iv", Base64.encodeToString(iv, Base64.NO_WRAP)).apply()
                a.runOnUiThread { done(error) }
            }.start()
        }, done)
    }

    private fun withKey(a: Activity, title: String, path: String, extra: JSONObject, done: (String?) -> Unit) {
        val p = prefs(a)
        val sealed = p.getString("key", null) ?: return done("Set this phone up first.")
        val cipher = try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, Base64.decode(p.getString("iv", ""), Base64.NO_WRAP)))
            }
        } catch (e: Exception) { return done("The key on this phone can't be used any more (${e.message}): set it up again.") }
        authenticate(a, cipher, title, { unlocked ->
            val raw = try { unlocked.doFinal(Base64.decode(sealed, Base64.NO_WRAP)) } catch (e: Exception) { return@authenticate done(e.message) }
            val body = JSONObject(extra.toString()).put("key", Base64.encodeToString(raw, Base64.NO_WRAP))
            raw.fill(0)
            Thread {
                val error = try { post(path, body); null } catch (e: Exception) { e.message ?: "failed" }
                a.runOnUiThread { done(error) }
            }.start()
        }, done)
    }

    fun unlock(a: Activity, done: (String?) -> Unit) = withKey(a, "Unlock the server", "/unlock", JSONObject(), done)
    fun lock(a: Activity, done: (String?) -> Unit) = withKey(a, "Lock the server now", "/lock", JSONObject(), done)

    /** EMERGENCY WIPE: the vault's keys are destroyed at once, then everything personal is deleted. Irreversible. */
    fun wipe(a: Activity, done: (String?) -> Unit) =
        withKey(a, "EMERGENCY WIPE the server", "/wipe", JSONObject().put("confirm", WIPE_WORDS), done)

    fun forget(a: Activity) {
        prefs(a).edit().clear().apply()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }
}
