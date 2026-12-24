package app.mochi.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.mochi.phone.ui.Look
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The camera on a call: a sheet from below with the back camera's picture (from Mochi Next, 2026-12-19; here since
 * 2026-12-24). Mochi sees nothing until December lets it look (the button, or "look at this"): then one small JPEG a
 * second goes to the voice ([Call.frame]), with a red "Mochi can see" mark. The sheet closes with the call and when
 * the app leaves the screen. Pictures are never stored, on the phone or the server.
 */
object CallCamera {
    const val ASK = 7
    private val main = Handler(Looper.getMainLooper())
    private var front: Activity? = null
    private var sheet: FrameLayout? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var thread: HandlerThread? = null
    private var mark: TextView? = null
    private var button: TextView? = null
    private var lookAfterAsking = false
    @Volatile var seeing = false
        private set
    val open get() = sheet != null

    /** The screen in front that can carry the sheet (Mochi's page or the call screen); null when it leaves. */
    fun screen(a: Activity, on: Boolean) {
        if (on) front = a else if (front === a) { close(); front = null }
    }

    /** What Mochi asked by voice ("camera.look", "camera.open", "camera.close"). Background thread; "" when done, else why not. */
    fun ask(action: String): String {
        var why = "the phone's screen didn't answer"
        val done = CountDownLatch(1)
        main.post {
            why = when (action) { "camera.close" -> { close(); "" } "camera.look" -> show(true) else -> show(false) }
            done.countDown()
        }
        done.await(3, TimeUnit.SECONDS)
        return why
    }

    /** The Camera button. */
    fun toggle() { if (open) close() else show(false) }

    /** Android's answer to the camera question: opens what was asked for. */
    fun answered(a: Activity, results: IntArray) {
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) { front = a; show(lookAfterAsking) }
        else android.widget.Toast.makeText(a, "Mochi can't see without the camera. You can allow it in Settings, Phone access.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun show(look: Boolean): String {
        if (!Call.active && !BuildConfig.DEBUG) return "the camera opens only during a call"
        val a = front ?: return "the Mochi app isn't on the phone's screen, so the camera can't open"
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            lookAfterAsking = look
            a.requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK)
            return "the phone is asking December to allow the camera: it opens once they allow it"
        }
        if (sheet == null) build(a)
        if (look) look(true)
        return ""
    }

    private fun build(a: Activity) {
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        val d = a.resources.displayMetrics
        fun dp(n: Int) = (n * d.density).toInt()
        val nav = root.rootWindowInsets?.getInsets(WindowInsets.Type.systemBars())?.bottom ?: 0
        val high = (d.heightPixels * 0.56).toInt()
        val box = FrameLayout(a).apply {
            background = GradientDrawable().apply { setColor(Color.BLACK); cornerRadii = floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f) }
            clipToOutline = true; keepScreenOn = true; isClickable = true // a touch on it never reaches the page below
        }
        // as wide as the screen in the camera's own 3:4 shape, cut off by the sheet: nothing looks stretched
        val tex = TextureView(a).apply { contentDescription = "The camera's picture" }
        box.addView(tex, FrameLayout.LayoutParams(d.widthPixels, d.widthPixels * 4 / 3, Gravity.CENTER))
        mark = TextView(a).apply {
            textSize = 15f; setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = dp(4).toFloat() }
        }
        box.addView(mark, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(16), dp(16), dp(16), 0) })
        fun press(words: String, back: Int, ink: Int, go: () -> Unit) = TextView(a).apply {
            text = words; textSize = 16f; gravity = Gravity.CENTER; setTextColor(ink); setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply { setColor(back); cornerRadius = dp(4).toFloat() }
            isClickable = true; isFocusable = true; setOnClickListener { go() }
            accessibilityDelegate = object : android.view.View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(v: android.view.View, i: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(v, i); i.className = "android.widget.Button"
                }
            }
        }
        fun colour(k: String, or: String) = runCatching { Color.parseColor(Look.page!!.getString(k)) }.getOrDefault(Color.parseColor(or))
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        button = press("", colour("mine", "#AD1450"), colour("onMine", "#FFFFFF")) { look(!seeing) }
        row.addView(button, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(10) })
        row.addView(press("Close", Color.WHITE, Color.BLACK) { close() }, LinearLayout.LayoutParams(dp(104), dp(52)))
        box.addView(row, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(16) + nav) })
        root.addView(box, FrameLayout.LayoutParams(-1, high, Gravity.BOTTOM))
        box.translationY = high.toFloat(); box.animate().translationY(0f).setDuration(240).start()
        sheet = box
        look(false)
        thread = HandlerThread("mochi-cam").apply { start() }
        tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = start(a, box, st)
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        // one picture a second, only while Mochi may look. Small (512 px, 25-50 KB): the voice shares the line
        box.postDelayed(object : Runnable {
            override fun run() {
                if (sheet !== box) return
                if (!Call.active && !BuildConfig.DEBUG) return close()
                if (seeing && Call.active) tex.getBitmap(512, 683)?.let { b ->
                    val jpg = ByteArrayOutputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 50, it); it.toByteArray() }
                    b.recycle()
                    Call.frame(Base64.encodeToString(jpg, Base64.NO_WRAP))
                }
                box.postDelayed(this, 1000)
            }
        }, 1000)
    }

    @SuppressLint("MissingPermission")
    private fun start(a: Activity, box: FrameLayout, st: SurfaceTexture) {
        fun failed() = main.post { if (sheet === box) { button = null; mark?.text = "The camera didn't start. Close it and try again." } }.let { }
        val cm = a.getSystemService(CameraManager::class.java)
        try {
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: cm.cameraIdList.firstOrNull() ?: return failed()
            st.setDefaultBufferSize(1280, 960)
            val surface = Surface(st)
            val handler = Handler(thread!!.looper)
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (sheet !== box) { d.close(); return }
                    device = d
                    val made = object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (sheet !== box) return
                            session = s
                            runCatching {
                                s.setRepeatingRequest(d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(surface); set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                }.build(), null, handler)
                            }.onFailure { failed() }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) = failed()
                    }
                    runCatching { d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(surface)), a.mainExecutor, made)) }
                        .onFailure { failed() }
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); failed() }
                override fun onError(d: CameraDevice, e: Int) { d.close(); failed() }
            }, handler)
        } catch (e: Exception) { failed() }
    }

    /** Lets Mochi look (pictures go to the voice) or stops it; the mark and the button say which. */
    private fun look(on: Boolean) {
        seeing = on && sheet != null
        mark?.text = if (seeing) "● Mochi can see" else "Only you see this"
        mark?.setTextColor(if (seeing) Color.parseColor("#FF6B70") else Color.WHITE)
        button?.text = if (seeing) "Stop looking" else "Let Mochi look"
    }

    /** Any thread. */
    fun close() {
        seeing = false
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { close() }; return }
        val s = sheet ?: return
        sheet = null; mark = null; button = null
        runCatching { session?.close() }; runCatching { device?.close() }
        session = null; device = null
        thread?.quitSafely(); thread = null
        (s.parent as? ViewGroup)?.removeView(s)
    }
}
