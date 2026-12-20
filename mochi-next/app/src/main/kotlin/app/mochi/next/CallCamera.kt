package app.mochi.next

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayOutputStream

/**
 * The camera on a call (2026-12-19): a sheet over the bottom of the screen with the back camera's picture. Mochi sees
 * nothing until December lets it look ("what do you see", or the Let Mochi look button): then one small JPEG a second
 * goes to the voice (Voice.sendFrame), with a red "Mochi can see" mark. Closing the sheet stops everything. Frames are
 * never stored, on the phone or the server.
 */
object CallCamera {
    private var sheet: FrameLayout? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var thread: HandlerThread? = null
    private var mark: TextView? = null
    private var lookBtn: Button? = null
    @Volatile var seeing = false; private set
    private var tick: Runnable? = null

    val open get() = sheet != null

    /** Shows the sheet (the camera permission must be granted already). Returns "" or what is wrong. */
    fun show(a: Activity, root: FrameLayout): String {
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return "Allow the camera for Mochi Next first."
        if (sheet != null) return ""
        val h = (a.resources.displayMetrics.heightPixels * 0.5).toInt()
        val box = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
        val tex = TextureView(a)
        box.addView(tex, FrameLayout.LayoutParams(-1, -1))
        val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(24, 16, 24, 16); setBackgroundColor(0x99000000.toInt()) }
        mark = TextView(a).apply { setTextColor(Color.WHITE); textSize = 15f; text = "Mochi can't see this yet" }
        bar.addView(mark, LinearLayout.LayoutParams(0, -2, 1f))
        lookBtn = Button(a).apply { text = "Let Mochi look"; setOnClickListener { look(!seeing) } }
        bar.addView(lookBtn)
        bar.addView(Button(a).apply { text = "Close"; setOnClickListener { close() } })
        box.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(box, FrameLayout.LayoutParams(-1, h, Gravity.BOTTOM))
        sheet = box
        thread = HandlerThread("mochi-cam").apply { start() }
        tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, hh: Int) { start(a, st) }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, hh: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        // one frame a second, only while Mochi may look
        val t = object : Runnable {
            override fun run() {
                if (sheet == null) return
                // 2026-12-20 14:27: only the first picture reached Mochi. Pictures are kept small (512 px, ~25-50 KB) so
                // the voice on the same line never waits behind them (Voice.sendFrame skips one when the line is busy)
                if (seeing && Voice.active) tex.getBitmap(512, 512 * tex.height / maxOf(1, tex.width))?.let { b ->
                    val jpg = ByteArrayOutputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 50, it); it.toByteArray() }
                    b.recycle()
                    Voice.sendFrame(Base64.encodeToString(jpg, Base64.NO_WRAP))
                }
                box.postDelayed(this, 1000)
            }
        }
        tick = t; box.postDelayed(t, 1000)
        return ""
    }

    @Suppress("MissingPermission")
    private fun start(a: Activity, st: SurfaceTexture) {
        val cm = a.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: cm.cameraIdList.firstOrNull() ?: return
        st.setDefaultBufferSize(1280, 960)
        val surface = Surface(st)
        val handler = Handler(thread!!.looper)
        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (sheet == null) { d.close(); return }
                    device = d
                    val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(surface)), a.mainExecutor,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                session = s
                                val rq = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(surface); set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                }
                                runCatching { s.setRepeatingRequest(rq.build(), null, handler) }
                            }
                            override fun onConfigureFailed(s: CameraCaptureSession) { close() }
                        })
                    runCatching { d.createCaptureSession(cfg) }
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); device = null }
                override fun onError(d: CameraDevice, e: Int) { d.close(); device = null }
            }, handler)
        } catch (e: Exception) { close() }
    }

    /** Lets Mochi look (frames go to the voice) or stops it; the mark and the button say which. */
    fun look(on: Boolean) {
        seeing = on && sheet != null
        mark?.text = if (seeing) "● Mochi can see" else "Mochi can't see this yet"
        mark?.setTextColor(if (seeing) Color.parseColor("#FF5A5F") else Color.WHITE)
        lookBtn?.text = if (seeing) "Stop" else "Let Mochi look"
    }

    fun close() {
        seeing = false
        val s = sheet ?: return
        sheet = null
        tick?.let { s.removeCallbacks(it) }
        runCatching { session?.close() }; runCatching { device?.close() }
        session = null; device = null
        thread?.quitSafely(); thread = null
        (s.parent as? android.view.ViewGroup)?.removeView(s)
        s.visibility = View.GONE
    }
}
