package app.mochi.next

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.ThumbnailUtils
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Size
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The chat's + menu (2026-12-19): what was taken or picked is copied into the app's cache (pictures made smaller:
 * Mochi only needs to see them, and they send faster), shown on the page as chips, and sent in one upload to the
 * server (POST /app/attach), which puts it in the chat the way the control page does.
 */
object Attach {
    const val MAX_FILE = 30L * 1024 * 1024    // a 10 s video at full quality is about 15-25 MB
    const val MAX_TOTAL = 40L * 1024 * 1024   // what the server takes in one message
    private const val LONG_SIDE = 2048

    fun dir(c: Context) = File(c.cacheDir, "attach").apply { mkdirs() }

    /** Old copies (a send that never finished) are dropped after a day. */
    fun tidy(c: Context) {
        val old = System.currentTimeMillis() - 24 * 3600_000L
        dir(c).listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
    }

    /** An empty entry in the gallery for the camera app to write into; removed again once copied. */
    fun captureUri(c: Context, video: Boolean): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, (if (video) "mochi-" else "mochi-") + System.currentTimeMillis() + if (video) ".mp4" else ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
        }
        return c.contentResolver.insert(if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
    }

    /** Copies one picked item into the cache: {path, name, size, mime, thumb}. Throws IOException with what is wrong. */
    fun take(c: Context, uri: Uri): JSONObject {
        val cr = c.contentResolver
        var mime = cr.getType(uri) ?: "application/octet-stream"
        var name = (displayName(c, uri) ?: "file").replace(Regex("[^\\w.-]"), "_").trimStart('.').takeLast(100).ifEmpty { "file" }
        val out = File(dir(c), UUID.randomUUID().toString().take(8) + "-" + name)
        if (mime.startsWith("image/") && mime != "image/gif" && shrink(c, uri, out)) {
            name = name.substringBeforeLast('.') + ".jpg"; mime = "image/jpeg"
        } else {
            val input = cr.openInputStream(uri) ?: throw IOException("could not open $name")
            input.use { i ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var total = 0L
                    while (true) {
                        val n = i.read(buf); if (n < 0) break
                        total += n
                        if (total > MAX_FILE) { o.close(); out.delete(); throw IOException("$name is over ${MAX_FILE / 1048576} MB") }
                        o.write(buf, 0, n)
                    }
                }
            }
        }
        if (out.length() == 0L) { out.delete(); throw IOException("$name is empty") }
        return JSONObject().put("path", out.absolutePath).put("name", name).put("size", out.length()).put("mime", mime)
            .put("thumb", thumb(out, mime) ?: "")
    }

    private fun displayName(c: Context, uri: Uri): String? = try {
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null }

    /** A picture at most 2048 px on its long side, turned the right way up, as JPEG. False: leave it as it is. */
    private fun shrink(c: Context, uri: Uri, out: File): Boolean = try {
        val cr = c.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val long = maxOf(bounds.outWidth, bounds.outHeight)
        if (long <= 0) false else {
            var sample = 1
            while (long / (sample * 2) >= LONG_SIDE) sample *= 2
            var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: throw IOException("not a picture")
            val scale = LONG_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
            val turn = cr.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
                }
            } ?: 0f
            val m = Matrix().apply { if (scale < 1f) postScale(scale, scale); if (turn != 0f) postRotate(turn) }
            if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            true
        }
    } catch (e: Exception) { out.delete(); false }

    /** A small square-ish preview for the chip, base64 JPEG; null if none can be made. */
    private fun thumb(f: File, mime: String): String? = try {
        val bmp = when {
            mime.startsWith("video/") -> ThumbnailUtils.createVideoThumbnail(f, Size(160, 160), null)
            mime.startsWith("image/") -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 160) s *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            }
            else -> null
        }
        bmp?.let { ByteArrayOutputStream().use { b -> it.compress(Bitmap.CompressFormat.JPEG, 70, b); Base64.encodeToString(b.toByteArray(), Base64.NO_WRAP) } }
    } catch (e: Exception) { null }

    private val upload by lazy {
        Net.client.newBuilder().writeTimeout(300, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
    }

    /**
     * Sends the files (only ones in the app's own cache) with the words, in one request, up to 3 tries. The server
     * keeps the Idempotency-Key, so a retry after a dropped answer is not a second message. Returns (status, body).
     */
    fun send(c: Context, id: String, thread: String, text: String, list: JSONArray): Pair<Int, String> {
        val root = dir(c).canonicalPath + File.separator
        val files = (0 until list.length()).map { list.getJSONObject(it) }.map { o ->
            val f = File(o.optString("path"))
            if (!f.canonicalPath.startsWith(root) || !f.isFile) return 0 to """{"error":"pick the files again"}"""
            Triple(f, o.optString("name").ifEmpty { f.name }, o.optString("mime"))
        }
        if (files.isEmpty() || files.size > 4) return 0 to """{"error":"1 to 4 files"}"""
        val total = files.sumOf { it.first.length() }
        if (total > MAX_TOTAL) return 0 to """{"error":"more than ${MAX_TOTAL / 1048576} MB together"}"""
        val meta = JSONObject().put("thread", thread).put("text", text).put("files", JSONArray().apply {
            files.forEach { put(JSONObject().put("name", it.second).put("size", it.first.length()).put("mime", it.third)) }
        })
        val body = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength() = total
            override fun writeTo(sink: BufferedSink) { files.forEach { f -> f.first.source().use { sink.writeAll(it) } } }
        }
        var last = 0 to """{"error":"could not reach the server"}"""
        for (attempt in 0 until 3) {
            try {
                val rq: Request = Net.req("/app/attach").header("Idempotency-Key", id)
                    .header("X-Meta", URLEncoder.encode(meta.toString(), "UTF-8").replace("+", "%20")).post(body).build()
                upload.newCall(rq).execute().use { r ->
                    last = r.code to (r.body?.string().orEmpty().take(2000))
                    if (r.code < 500 && r.code != 409) {
                        if (r.isSuccessful) files.forEach { it.first.delete() }
                        return last
                    }
                }
            } catch (e: IOException) { last = 0 to JSONObject().put("error", "the upload broke off: " + (e.message ?: "network")).toString() }
            try { Thread.sleep(2000L * (attempt + 1)) } catch (_: InterruptedException) {}
        }
        return last
    }
}
