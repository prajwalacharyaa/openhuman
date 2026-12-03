package app.mochi.phone

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.graphics.PixelFormat
import androidx.compose.runtime.Composable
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
private fun floats(c: Context, name: String): FloatArray {
    val bytes = c.assets.open(name).use { it.readBytes() }
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    return FloatArray(buf.remaining()).also { buf.get(it) }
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
uniform float uEnergy; uniform float uGlow; uniform float uDensity;
vec4 place(vec3 p, float seed, out float ps) {
    float c = cos(uYaw); float s = sin(uYaw);
    p.x += 0.004 * sin(uTime * 0.9 + seed * 40.0) * (0.5 + uEnergy);
    p.y += 0.004 * cos(uTime * 0.7 + seed * 30.0) * (0.5 + uEnergy);
    float x2 = p.x * c + p.z * s;
    float z2 = -p.x * s + p.z * c;
    ps = 1.0 / (1.0 - z2 * 0.9);
    float breathe = 1.0 + 0.012 * sin(uTime * 1.1);
    float bob = 0.006 * sin(uTime * 0.8);
    vec2 px = uCenter + vec2(x2, (p.y - 0.5 + bob) * breathe) * uFig * ps;
    return vec4(px.x / uRes.x * 2.0 - 1.0, 1.0 - px.y / uRes.y * 2.0, 0.0, 1.0);
}
"""

private const val SKY_V = """#version 300 es
void main() { vec2 p = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0; gl_Position = vec4(p, 0.0, 1.0); }
"""
private const val SKY_F = """#version 300 es
precision highp float;
uniform vec2 uRes; uniform float uTime; uniform float uDensity; out vec4 o;
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
void main() {
    vec2 uv = gl_FragCoord.xy / uRes;
    vec3 col = mix(vec3(0.03, 0.025, 0.085), vec3(0.012, 0.015, 0.04), uv.y);
    col += vec3(0.07, 0.04, 0.16) * exp(-pow(length((uv - vec2(0.85, 0.78)) * vec2(1.0, 0.6)) * 1.6, 2.0));
    col += vec3(0.02, 0.05, 0.14) * exp(-pow(length((uv - vec2(0.08, 0.30)) * vec2(1.0, 0.6)) * 1.8, 2.0));
    float cell = 16.0 * uDensity;
    vec2 id = floor(gl_FragCoord.xy / cell);
    float h = hash(id);
    if (h > 0.94) {
        vec2 sp = (id + vec2(hash(id + 3.1), hash(id + 7.7))) * cell;
        float d = length(gl_FragCoord.xy - sp);
        float tw = 0.65 + 0.35 * sin(uTime * (0.4 + h) + h * 90.0);
        col += vec3(0.8, 0.88, 1.0) * smoothstep(1.6 * uDensity, 0.0, d) * (0.25 + 0.55 * fract(h * 37.0)) * tw;
    }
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
    float bright = (0.2 + 0.8 * pow(rim, 1.5)) * (0.35 + 1.0 * fres);
    float hue = clamp(0.5 + (aPos.y - 0.3) * 1.2 + (aH - 0.5) * 0.25, 0.0, 1.0);
    vec3 col = mix(vec3(0.08, 0.42, 1.0), vec3(0.5, 0.18, 1.0), hue);
    float tw = 0.75 + 0.25 * sin(uTime * 2.0 + aH * 60.0);
    float spark = step(0.965, fract(aH * 91.7)) * (0.5 + 0.5 * sin(uTime * 3.0 + aH * 200.0));
    float k = mix(0.25, 1.0, uGlow) * (0.7 + 0.5 * uEnergy);
    vCol = col * bright * tw * k * (1.0 + spark * 4.0);
    gl_PointSize = (uHalo > 0.5 ? 13.0 : 2.7) * uDensity * ps * (1.0 + spark * 1.2);
    if (uHalo > 0.5) vCol *= 0.06;
}
"""
private const val POINT_F = """#version 300 es
precision mediump float;
in vec3 vCol; out vec4 o;
void main() { vec2 d = gl_PointCoord - 0.5; float a = exp(-dot(d, d) * 12.0); o = vec4(vCol * a, 1.0); }
"""

private const val FIBER_V = """#version 300 es
layout(location = 0) in vec3 aPos; layout(location = 1) in float aU; layout(location = 2) in float aPh; layout(location = 3) in float aId;
uniform float uPulse;
""" + COMMON + """
out vec3 vCol;
void main() {
    float ps;
    gl_Position = place(aPos, aId * 0.001, ps);
    float pulse = 0.18 + 0.82 * pow(max(0.0, sin(aU * 9.0 - uTime * uPulse + aPh)), 8.0) * clamp(uEnergy, 0.0, 1.6);
    float a = pulse * (1.0 - 0.5 * aU);
    vec3 col = vec3(0.2 + 0.4 * aU, 0.55 - 0.2 * aU, 1.0);
    vCol = col * a * 0.9 * mix(0.25, 1.0, uGlow);
}
"""
private const val FIBER_F = """#version 300 es
precision mediump float;
in vec3 vCol; out vec4 o;
void main() { o = vec4(vCol, 1.0); }
"""

private const val SPRITE_V = """#version 300 es
uniform vec2 uRes; uniform vec2 uPos; uniform float uSize;
void main() {
    gl_Position = vec4(uPos.x / uRes.x * 2.0 - 1.0, 1.0 - uPos.y / uRes.y * 2.0, 0.0, 1.0);
    gl_PointSize = uSize;
}
"""
private const val SPRITE_F = """#version 300 es
precision mediump float;
uniform vec3 uColor; uniform float uSharp; out vec4 o;
void main() { vec2 d = gl_PointCoord - 0.5; float r2 = dot(d, d) * 4.0; o = vec4(uColor * (exp(-r2 * uSharp) + 0.25 * exp(-r2 * uSharp * 0.25)), 1.0); }
"""

private class FigureRenderer(private val ctx: Context) : GLSurfaceView.Renderer {
    private var pointData = FloatArray(0)
    private var fiberData = FloatArray(0)
    private var w = 1; private var h = 1
    private var sky = 0; private var pointP = 0; private var fiberP = 0; private var spriteP = 0
    private val vbo = IntArray(2)
    private val vao = IntArray(2)
    private var nFiber = 0
    private val t0 = System.nanoTime()
    private var last = 0L
    private var energy = 0.45f; private var glow = 1f; private var yaw = 0f
    private var dens = 3f

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        return s
    }
    private fun program(v: String, f: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, v)); GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, f))
        GLES30.glLinkProgram(p)
        return p
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        if (pointData.isEmpty()) { pointData = floats(ctx, "figure_points.bin"); fiberData = fiberVertices(floats(ctx, "figure_fibers.bin")) }
        sky = program(SKY_V, SKY_F); pointP = program(POINT_V, POINT_F); fiberP = program(FIBER_V, FIBER_F); spriteP = program(SPRITE_V, SPRITE_F)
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

    private fun common(p: Int, t: Float) {
        GLES30.glUseProgram(p)
        GLES30.glUniform2f(u(p, "uRes"), w.toFloat(), h.toFloat())
        GLES30.glUniform1f(u(p, "uTime"), t)
        GLES30.glUniform1f(u(p, "uDensity"), dens)
    }

    override fun onDrawFrame(gl: GL10?) {
        // 30 frames a second at most: the figure is calm, the battery is not
        val now = System.nanoTime()
        val dt = (now - last) / 1_000_000L
        if (dt < 30) try { Thread.sleep(33 - dt) } catch (_: InterruptedException) {}
        last = System.nanoTime()
        val t = (last - t0) / 1e9f
        val lite = FigureState.lite
        energy += (FigureState.energy - energy) * 0.06f
        glow += (FigureState.glow - glow) * 0.04f
        if (!FigureState.dragging) FigureState.dragYaw *= 0.985f
        yaw = 0.32f * sin(t * 0.22f) + FigureState.dragYaw
        dens = max(1f, w / 380f)
        val fig = if (FigureState.fig > 0f) FigureState.fig else h * 0.58f
        val cx = if (FigureState.fig > 0f) FigureState.cx else w / 2f
        val cy = if (FigureState.fig > 0f) FigureState.cy else h / 2f

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 1f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        common(sky, t)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        // the soft outer glow behind it
        GLES30.glUseProgram(spriteP)
        GLES30.glUniform2f(u(spriteP, "uRes"), w.toFloat(), h.toFloat())
        fun sprite(x: Float, y: Float, size: Float, r: Float, g: Float, b: Float, sharp: Float) {
            GLES30.glUniform2f(u(spriteP, "uPos"), x, y); GLES30.glUniform1f(u(spriteP, "uSize"), min(size, 2000f))
            GLES30.glUniform3f(u(spriteP, "uColor"), r, g, b); GLES30.glUniform1f(u(spriteP, "uSharp"), sharp)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, 1)
        }
        val k = 0.25f + 0.75f * glow
        sprite(cx, cy - fig * 0.1f, fig * 1.5f, 0.05f * k, 0.12f * k, 0.38f * k, 5f)

        fun scene(p: Int) {
            common(p, t)
            GLES30.glUniform2f(u(p, "uCenter"), cx, cy); GLES30.glUniform1f(u(p, "uFig"), fig)
            GLES30.glUniform1f(u(p, "uYaw"), yaw); GLES30.glUniform1f(u(p, "uEnergy"), energy); GLES30.glUniform1f(u(p, "uGlow"), glow)
        }
        val nPts = if (lite) 12_000 else pointData.size / 8
        GLES30.glBindVertexArray(vao[0])
        if (!lite) { scene(pointP); GLES30.glUniform1f(u(pointP, "uHalo"), 1f); GLES30.glDrawArrays(GLES30.GL_POINTS, 0, nPts) }
        scene(pointP); GLES30.glUniform1f(u(pointP, "uHalo"), 0f); GLES30.glDrawArrays(GLES30.GL_POINTS, 0, nPts)
        GLES30.glBindVertexArray(vao[1])
        scene(fiberP); GLES30.glUniform1f(u(fiberP, "uPulse"), 1.5f + 2f * energy)
        GLES30.glLineWidth(1.5f)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, if (lite) (nFiber * 2 / 5) and 1.inv() else nFiber)
        GLES30.glBindVertexArray(0)

        // the core in the chest: brighter and faster while Mochi works or talks
        GLES30.glUseProgram(spriteP)
        GLES30.glUniform2f(u(spriteP, "uRes"), w.toFloat(), h.toFloat())
        val beat = 0.5f + 0.5f * sin(t * (1.4f + 1.8f * energy))
        val core = fig * (0.16f + 0.07f * beat * energy)
        sprite(cx, cy - fig * 0.2f, core * 1.9f, 0.10f * k, 0.22f * k, 0.55f * k, 3f)
        sprite(cx, cy - fig * 0.2f, core, 0.9f * k, 0.95f * k, 1f * k, 6f)
    }
}

internal class FigureView(c: Context) : GLSurfaceView(c) {
    private val watcher = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) { this@FigureView.onResume() }
        override fun onPause(owner: LifecycleOwner) { this@FigureView.onPause() }
    }
    private var owner: LifecycleOwner? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.OPAQUE)
        setRenderer(FigureRenderer(c.applicationContext))
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner = findViewTreeLifecycleOwner()?.also { it.lifecycle.addObserver(watcher) }
    }

    override fun onDetachedFromWindow() {
        owner?.lifecycle?.removeObserver(watcher)
        owner = null
        super.onDetachedFromWindow()
    }
}

/** The figure and its sky, filling [modifier]'s box. It stops drawing whenever the screen isn't showing. */
@Composable
internal fun FigureGL(modifier: Modifier = Modifier) {
    AndroidView(factory = { FigureView(it) }, modifier = modifier)
}
