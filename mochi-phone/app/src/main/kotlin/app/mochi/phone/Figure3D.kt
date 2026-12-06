package app.mochi.phone

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.graphics.PixelFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Mochi as a 3D being (2026-12-03): a translucent humanoid made of ~15,000 glowing points, ~1,500 neural fibers that
 * carry pulses out from an energy core in the chest, blue and violet light that is brighter at the edges, a soft outer
 * glow, slow floating, and a galaxy sky behind it, all drawn by the GPU (OpenGL ES 3, no library). It turns slowly
 * by itself and with a finger; what it shows follows [FigureState] (connected, listening, talking, working).
 * The shape is generated from a skeleton of capsules when the screen first opens (about 0.1 s), so there is no image.
 */
internal object FigureState {
    /** Where the figure is on the screen (px): its middle and its height. Set by the screen that lays it out. */
    @Volatile var cx = 0f
    @Volatile var cy = 0f
    @Volatile var fig = 0f
    /** What it should show: energy 0.3 (idle) .. 1.6 (talking / working), glow 0 (not connected) .. 1. */
    @Volatile var energy = 0.45f
    @Volatile var glow = 1f
    /** Dragging with a finger turns it; when let go it eases back to facing front. */
    @Volatile var dragYaw = 0f
    @Volatile var dragging = false
    /** "Less glass": fewer points and no halo pass. */
    @Volatile var lite = false
    /** How close the camera is: 1 = the whole body, 2.4 = head and shoulders (the start), up to 4.5. Pinch to change. */
    @Volatile var zoom = 2.4f
    /** When a finger last turned or zoomed it (ms): it eases back to front a moment after. */
    @Volatile var touchedAt = 0L
    /** When Mochi last reached out to a tool or agent (ms): the chest core flashes for a moment. */
    @Volatile var flashAt = 0L
    /** The colour of what Mochi last reached out to (ARGB); the fibres lean toward it for a few seconds after [flashAt]. */
    @Volatile var tint = 0
    /** The phone couldn't build the 3D figure (a shader didn't compile, no OpenGL ES 3): Home falls back to the
     *  plain galaxy drawn without it, instead of a black screen. Why is in the log (tag mochi-figure). */
    var failed by androidx.compose.runtime.mutableStateOf(false)

    /** Which height of the figure (0 top of head .. 1 feet) is at the middle of the screen: the face when close, the middle when far. */
    fun focus(z: Float = zoom): Float = 0.5f + (0.16f - 0.5f) * ((z - 1f) / 1.4f).coerceIn(0f, 1f)
    /** Where the chest core is on screen (px). */
    fun coreY(): Float = cy + (0.27f - focus()) * fig * zoom
}

private const val POINTS = 30_000
private const val STRANDS = 1_800
private const val SEGS = 28

/**
 * The body is a real human mesh (MakeHuman's base mesh, released as CC0 / public domain), sampled once on a computer into
 * two files in assets: 30,000 points (8 floats each: position, outward direction, how near the skin 0..1, a random
 * number) and 1,800 fibers (28 points each), which follow the limbs and the skin from the chest core out to the head,
 * hands and feet. Positions are in figure heights: x from the middle, y down from the top of the head, z toward the viewer.
 */
private fun bytes(c: Context, name: String): ByteBuffer =
    ByteBuffer.wrap(c.assets.open(name).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)

/** figure_points.q: 11 bytes a point (position 3 x int16 /30000, direction 3 x int8 /127, near-skin and random as 0..255)
 *  unpacked to 8 floats a point; a third of the size of plain floats (2026-12-04: the app is 0.9 MB smaller). */
private fun points(c: Context): FloatArray {
    val b = bytes(c, "figure_points.q")
    val n = b.remaining() / 11
    val out = FloatArray(n * 8)
    for (i in 0 until n) {
        val o = i * 8
        out[o] = b.short / 30000f; out[o + 1] = b.short / 30000f; out[o + 2] = b.short / 30000f
        out[o + 3] = b.get() / 127f; out[o + 4] = b.get() / 127f; out[o + 5] = b.get() / 127f
        out[o + 6] = (b.get().toInt() and 255) / 255f; out[o + 7] = (b.get().toInt() and 255) / 255f
    }
    return out
}

/** figure_fibers.q: the fibers' points as int16 /30000, 3 a point, 28 points a fiber. */
private fun fiberPoints(c: Context): FloatArray {
    val b = bytes(c, "figure_fibers.q")
    return FloatArray(b.remaining() / 2) { b.short / 30000f }
}

/** The fibers as line segments, 6 floats a vertex: position (3), how far along (0 core .. 1 end), phase, id. */
private fun fiberVertices(strands: FloatArray): FloatArray {
    val m = strands.size / (SEGS * 3)
    val out = FloatArray(m * (SEGS - 1) * 2 * 6)
    var o = 0
    for (i in 0 until m) {
        val ph = (i * 0.37f) % 6.28f
        for (j in 0 until SEGS - 1) {
            for (e in 0..1) {
                val k = (i * SEGS + j + e) * 3
                out[o++] = strands[k]; out[o++] = strands[k + 1]; out[o++] = strands[k + 2]
                out[o++] = (j + e) / (SEGS - 1f); out[o++] = ph; out[o++] = i.toFloat()
            }
        }
    }
    return out
}

private fun fb(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

private const val COMMON = """
uniform vec2 uRes; uniform vec2 uCenter; uniform float uFig; uniform float uYaw; uniform float uTime;
uniform float uEnergy; uniform float uGlow; uniform float uDensity; uniform float uZoom; uniform float uFocus;
vec4 place(vec3 p, float seed, out float ps) {
    float c = cos(uYaw); float s = sin(uYaw);
    p.x += 0.004 * sin(uTime * 0.9 + seed * 40.0) * (0.5 + uEnergy);
    p.y += 0.004 * cos(uTime * 0.7 + seed * 30.0) * (0.5 + uEnergy);
    float x2 = p.x * c + p.z * s;
    float z2 = -p.x * s + p.z * c;
    float breathe = 1.0 + 0.010 * sin(uTime * 1.1);
    float py = (p.y - uFocus + 0.005 * sin(uTime * 0.8)) * breathe;
    // the camera looks slightly down from above
    float cp = 0.99; float sp = 0.12;
    float y3 = py * cp + z2 * sp;
    float z3 = -py * sp + z2 * cp;
    ps = 1.0 / (1.0 - z3 * 0.9);
    vec2 px = uCenter + vec2(x2, y3) * uFig * uZoom * ps;
    return vec4(px.x / uRes.x * 2.0 - 1.0, 1.0 - px.y / uRes.y * 2.0, 0.0, 1.0);
}
"""

private const val SKY_V = """#version 300 es
void main() { vec2 p = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0; gl_Position = vec4(p, 0.0, 1.0); }
"""

/** Deep space: three soft glows (orange, violet, pink: the canvas's colours), three layers of stars at different depths that drift and
 *  shift as the figure turns (so the space has depth), and the figure's own aura and core light. */
private const val SKY_F = """#version 300 es
precision highp float;
uniform vec2 uRes; uniform float uTime; uniform float uDensity; uniform float uYaw;
uniform vec2 uCore; uniform float uCoreR; uniform float uAuraR; uniform float uK;
out vec4 o;
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
vec3 stars(vec2 fc, float cell, float thr, float size, vec2 drift, float seed) {
    vec2 p = fc + drift;
    vec2 id = floor(p / cell);
    vec2 cu = p / cell - id;
    float h = hash(id + seed);
    if (h < thr) return vec3(0.0);
    vec2 sp = vec2(hash(id + seed + 3.1), hash(id + seed + 7.7)) * 0.6 + 0.2;
    float d = length((cu - sp) * cell);
    float mag = pow(fract(h * 57.3), 3.0);
    float tw = 0.8 + 0.2 * sin(uTime * (0.4 + fract(h * 13.7) * 1.2) + h * 80.0);
    float r = size * (0.7 + mag);
    vec3 tint = mix(vec3(1.0, 0.86, 0.92), vec3(1.0, 0.86, 0.72), fract(h * 91.7));
    return tint * exp(-pow(d / r, 2.0) * 1.4) * (0.25 + 0.75 * mag) * tw;
}
void main() {
    vec2 fc = gl_FragCoord.xy;
    vec2 uv = fc / uRes;
    vec3 col = mix(vec3(0.050, 0.026, 0.060), vec3(0.085, 0.044, 0.098), uv.y);
    // 2026-12-06: the dust clouds (value noise) drew hard creases and grid lines once warm: now three soft glows, as on
    // the canvas (orange top left, violet right, pink low), drifting very slowly, with a little grain against banding
    vec2 a = vec2(uRes.x / uRes.y, 1.0);
    vec2 pq = uv * a;
    float drift = uTime * 0.03;
    float g1 = exp(-pow(length(pq - vec2(0.10 + 0.03 * sin(drift), 0.86) * a) / 0.55, 2.0));
    float g2 = exp(-pow(length(pq - vec2(1.02, 0.55 + 0.03 * cos(drift * 0.8)) * a) / 0.60, 2.0));
    float g3 = exp(-pow(length(pq - vec2(0.18 + 0.03 * cos(drift * 0.6), 0.08) * a) / 0.55, 2.0));
    col += vec3(1.0, 0.54, 0.24) * g1 * 0.22;
    col += vec3(0.55, 0.36, 1.0) * g2 * 0.20;
    col += vec3(1.0, 0.31, 0.55) * g3 * 0.16;
    float dd = uDensity;
    vec2 par = vec2(uYaw * 60.0, 0.0);
    col += stars(fc, 14.0 * dd, 0.90, 0.9 * dd, vec2(uTime * 1.5, uTime * 0.6) + par * 0.3, 0.0) * 0.7;
    col += stars(fc, 26.0 * dd, 0.92, 1.1 * dd, vec2(uTime * 3.0, uTime * 1.2) + par * 0.7, 11.0);
    col += stars(fc, 52.0 * dd, 0.93, 1.6 * dd, vec2(uTime * 5.0, uTime * 2.0) + par * 1.2, 23.0);
    col *= 0.78 + 0.22 * smoothstep(1.2, 0.3, length(uv - 0.5) * 1.4);
    float da = length(fc - uCore);
    col += vec3(0.24, 0.09, 0.05) * uK * exp(-pow(da / uAuraR, 2.0) * 2.5);
    col += vec3(1.0, 0.55, 0.28) * uK * exp(-pow(da / uCoreR, 2.0) * 2.0) * 0.55;
    col += vec3(1.0, 0.9, 0.8) * uK * exp(-pow(da / (uCoreR * 0.35), 2.0) * 2.0) * 0.45;
    col += (hash(fc + fract(uTime) * 61.0) - 0.5) / 255.0;   // grain: no visible steps in the soft gradients
    o = vec4(col, 1.0);
}
"""

private const val POINT_V = """#version 300 es
layout(location = 0) in vec3 aPos; layout(location = 1) in vec3 aNrm; layout(location = 2) in float aS; layout(location = 3) in float aH;
uniform float uHalo;
""" + COMMON + """
out vec3 vCol;
void main() {
    float ps;
    gl_Position = place(aPos, aH, ps);
    float c = cos(uYaw); float s = sin(uYaw);
    float nz = -aNrm.x * s + aNrm.z * c;
    float fres = pow(1.0 - abs(nz), 1.5);
    float rim = clamp((aS - 0.55) / 0.45, 0.0, 1.0);
    float bright = (0.2 + 0.8 * pow(rim, 1.5)) * (0.3 + 1.0 * fres);
    float hue = clamp(0.5 + (aPos.y - 0.3) * 1.2 + (aH - 0.5) * 0.25, 0.0, 1.0);
    vec3 col = mix(vec3(1.0, 0.45, 0.14), vec3(0.78, 0.26, 0.95), hue);
    float tw = 0.8 + 0.2 * sin(uTime * 1.6 + aH * 60.0);
    float spark = step(0.97, fract(aH * 91.7)) * (0.5 + 0.5 * sin(uTime * 2.4 + aH * 200.0));
    float k = mix(0.18, 0.62, uGlow) * (0.6 + 0.3 * uEnergy);
    vCol = col * bright * tw * k * (1.0 + spark * 2.5);
    gl_PointSize = (uHalo > 0.5 ? 11.0 : 2.4) * uDensity * ps * sqrt(uZoom * 0.5) * (1.0 + spark * 0.8);
    if (uHalo > 0.5) vCol *= 0.022;
}
"""
private const val POINT_F = """#version 300 es
precision mediump float;
in vec3 vCol; out vec4 o;
void main() {
    vec2 d = gl_PointCoord - 0.5;
    float r = length(d) * 2.0;
    float a = exp(-r * r * 3.0) * clamp(1.0 - r, 0.0, 1.0);
    o = vec4(vCol * a, 1.0);
}
"""

private const val FIBER_V = """#version 300 es
layout(location = 0) in vec3 aPos; layout(location = 1) in float aU; layout(location = 2) in float aPh; layout(location = 3) in float aId;
uniform float uPulse; uniform vec4 uTint;
""" + COMMON + """
out vec3 vCol;
void main() {
    float ps;
    gl_Position = place(aPos, aId * 0.001, ps);
    float pulse = 0.16 + 0.84 * pow(max(0.0, sin(aU * 9.0 - uTime * uPulse + aPh)), 8.0) * clamp(uEnergy, 0.0, 1.6);
    float a = pulse * (1.0 - 0.5 * aU);
    vec3 col = mix(vec3(1.0, 0.58 - 0.3 * aU, 0.22 + 0.55 * aU), uTint.rgb, uTint.a * 0.65);
    vCol = col * a * 0.5 * mix(0.25, 1.0, uGlow);
}
"""
private const val FIBER_F = """#version 300 es
precision mediump float;
in vec3 vCol; out vec4 o;
void main() { o = vec4(vCol, 1.0); }
"""

private class FigureRenderer(private val ctx: Context) : GLSurfaceView.Renderer {
    private var pointData = FloatArray(0)
    private var fiberData = FloatArray(0)
    private var w = 1; private var h = 1
    private var sky = 0; private var pointP = 0; private var fiberP = 0
    private val vbo = IntArray(2)
    private val vao = IntArray(2)
    private var nFiber = 0
    private val t0 = System.nanoTime()
    private var energy = 0.45f; private var glow = 1f; private var yaw = 0f; private var dragYaw = 0f
    private var dens = 3f

    private fun fail(why: String) {
        android.util.Log.e("mochi-figure", why)
        android.os.Handler(android.os.Looper.getMainLooper()).post { FigureState.failed = true }
    }
    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) fail("shader didn't compile: " + GLES30.glGetShaderInfoLog(s))
        return s
    }
    private fun program(v: String, f: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, v)); GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, f))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) fail("program didn't link: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        if (pointData.isEmpty()) { pointData = points(ctx); fiberData = fiberVertices(fiberPoints(ctx)) }
        sky = program(SKY_V, SKY_F); pointP = program(POINT_V, POINT_F); fiberP = program(FIBER_V, FIBER_F)
        GLES30.glGenBuffers(2, vbo, 0); GLES30.glGenVertexArrays(2, vao, 0)
        val pts = fb(pointData)
        GLES30.glBindVertexArray(vao[0]); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, pointData.size * 4, pts, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 32, 12)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 32, 24)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 32, 28)
        val fib = fb(fiberData)
        nFiber = fiberData.size / 6
        GLES30.glBindVertexArray(vao[1]); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[1])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, fiberData.size * 4, fib, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 24, 12)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 24, 16)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 24, 20)
        GLES30.glBindVertexArray(0)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height; GLES30.glViewport(0, 0, width, height) }

    private fun u(p: Int, n: String) = GLES30.glGetUniformLocation(p, n)

    override fun onDrawFrame(gl: GL10?) {
        // drawn at the screen's own rhythm (no sleeping in between: that was the stutter)
        val t = (System.nanoTime() - t0) / 1e9f
        val lite = FigureState.lite
        energy += (FigureState.energy - energy) * 0.05f
        glow += (FigureState.glow - glow) * 0.03f
        // a finger's turn eases back to front a moment after it lets go
        if (System.currentTimeMillis() - FigureState.touchedAt > 700) FigureState.dragYaw *= 0.99f
        dragYaw += (FigureState.dragYaw - dragYaw) * 0.25f
        yaw = -0.30f * sin(t * 0.20f) + dragYaw
        dens = max(1f, w / 380f)
        val have = FigureState.fig > 0f
        val fig = if (have) FigureState.fig else h * 0.58f
        val cx = if (have) FigureState.cx else w / 2f
        val cy = if (have) FigureState.cy else h / 2f
        val zoom = FigureState.zoom
        val focus = FigureState.focus(zoom)
        val coreY = cy + (0.27f - focus) * fig * zoom

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(sky)
        GLES30.glUniform2f(u(sky, "uRes"), w.toFloat(), h.toFloat())
        GLES30.glUniform1f(u(sky, "uTime"), t)
        GLES30.glUniform1f(u(sky, "uDensity"), dens)
        GLES30.glUniform1f(u(sky, "uYaw"), yaw)
        GLES30.glUniform2f(u(sky, "uCore"), cx, h - coreY)
        val beat = 0.5f + 0.5f * sin(t * (1.4f + 1.8f * energy))
        GLES30.glUniform1f(u(sky, "uCoreR"), fig * zoom * (0.075f + 0.03f * beat * energy))
        GLES30.glUniform1f(u(sky, "uAuraR"), fig * zoom * 0.5f)
        val flash = (1f - (System.currentTimeMillis() - FigureState.flashAt) / 900f).coerceIn(0f, 1f)
        GLES30.glUniform1f(u(sky, "uK"), (0.12f + 0.55f * glow) * (0.6f + 0.35f * energy) * (1f + 0.9f * flash * glow))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        fun scene(p: Int) {
            GLES30.glUseProgram(p)
            GLES30.glUniform2f(u(p, "uRes"), w.toFloat(), h.toFloat())
            GLES30.glUniform1f(u(p, "uTime"), t); GLES30.glUniform1f(u(p, "uDensity"), dens)
            GLES30.glUniform2f(u(p, "uCenter"), cx, cy); GLES30.glUniform1f(u(p, "uFig"), fig)
            GLES30.glUniform1f(u(p, "uYaw"), yaw); GLES30.glUniform1f(u(p, "uEnergy"), energy); GLES30.glUniform1f(u(p, "uGlow"), glow)
            GLES30.glUniform1f(u(p, "uZoom"), zoom); GLES30.glUniform1f(u(p, "uFocus"), focus)
        }
        val nPts = if (lite) 12_000 else pointData.size / 8
        GLES30.glBindVertexArray(vao[0])
        if (!lite) { scene(pointP); GLES30.glUniform1f(u(pointP, "uHalo"), 1f); GLES30.glDrawArrays(GLES30.GL_POINTS, 0, nPts) }
        scene(pointP); GLES30.glUniform1f(u(pointP, "uHalo"), 0f); GLES30.glDrawArrays(GLES30.GL_POINTS, 0, nPts)
        GLES30.glBindVertexArray(vao[1])
        scene(fiberP); GLES30.glUniform1f(u(fiberP, "uPulse"), 1.5f + 2f * energy)
        val tk = (1f - (System.currentTimeMillis() - FigureState.flashAt) / 4_000f).coerceIn(0f, 1f)
        val tc = FigureState.tint
        GLES30.glUniform4f(u(fiberP, "uTint"), ((tc shr 16) and 255) / 255f, ((tc shr 8) and 255) / 255f, (tc and 255) / 255f, if (tc == 0) 0f else tk)
        GLES30.glLineWidth(1.5f)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, if (lite) (nFiber * 2 / 5) and 1.inv() else nFiber)
        GLES30.glBindVertexArray(0)
    }
}

internal class FigureView(c: Context) : GLSurfaceView(c) {
    /** Frames are asked for on the screen's own beat: every beat while something happens, every other beat (30 a
     *  second, evenly spaced) when all is quiet for 10 s: a touch, a call, Mochi working or reaching out wakes it. */
    private var running = false
    private var beat = 0L
    private val tick = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            beat++
            val now = System.currentTimeMillis()
            val quiet = now - FigureState.touchedAt > 10_000 && now - FigureState.flashAt > 10_000 &&
                FigureState.energy <= 0.5f && !Call.active
            if (!quiet || beat % 2 == 0L) requestRender()
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private fun start() { if (!running) { running = true; android.view.Choreographer.getInstance().postFrameCallback(tick) } }
    private fun stop() { running = false; android.view.Choreographer.getInstance().removeFrameCallback(tick) }
    private val watcher = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) { this@FigureView.onResume(); start() }
        override fun onPause(owner: LifecycleOwner) { stop(); this@FigureView.onPause() }
    }
    private var owner: LifecycleOwner? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.OPAQUE)
        setRenderer(FigureRenderer(c.applicationContext))
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner = findViewTreeLifecycleOwner()?.also { it.lifecycle.addObserver(watcher) }
        start()
    }

    override fun onDetachedFromWindow() {
        stop()
        owner?.lifecycle?.removeObserver(watcher)
        owner = null
        super.onDetachedFromWindow()
    }
}

/** The figure and its sky, filling [modifier]'s box. It stops drawing whenever the screen isn't showing. */
@Composable
internal fun FigureGL(modifier: Modifier = Modifier) {
    if (FigureState.failed) return
    // a phone without OpenGL ES 3 gets the plain galaxy (its GL thread would otherwise stop the app)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val es3 = androidx.compose.runtime.remember {
        (ctx.getSystemService(android.app.ActivityManager::class.java)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30000
    }
    if (!es3) return
    AndroidView(factory = { FigureView(it) }, modifier = modifier)
}
