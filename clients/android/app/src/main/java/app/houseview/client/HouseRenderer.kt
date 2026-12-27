package app.houseview.client

import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

internal data class Block(val x: Float, val y: Float, val z: Float, val x2: Float, val y2: Float, val z2: Float, val rgb: Int)

/** Treat the arrays as immutable once published. The matrix must be a standard, non-mirrored orthographic view. */
internal data class SceneFrame(val matrix: FloatArray, val offsets: FloatArray, val tints: FloatArray, val sun: FloatArray, val car: Boolean)

private const val EXTENT = 54f          // Half width of the height maps, in feet; includes the longest shadow shear.
private const val SUN_SIZE = 1024
private const val CONTACT_SIZE = SUN_SIZE
private const val STRIDE = 36           // position 3f, normal 4b, colour 4ub, edge distances 4f
private const val EPS = 0.02f
private const val MAX_QUADS = 16384     // Limit of unsigned short indices.

/**
 * Host setup: setEGLContextClientVersion(2), a config with a depth buffer, RENDERMODE_WHEN_DIRTY,
 * and requestRender() after each [frame] change. [failed] is called on the GL thread.
 * Each level casts shadows on itself only, because levels may be shown pulled apart.
 */
internal class HouseRenderer(
    val floors: List<List<Block>>, val vehicle: List<Block>, val verified: () -> Unit, val failed: () -> Unit
) : GLSurfaceView.Renderer {
    @Volatile var frame: SceneFrame? = null

    private class Mesh(val buffer: Int, val indexCount: Int)
    private class Level(val mesh: Mesh, val sunMap: Int, val contactMap: Int) {
        var shearX = Float.NaN
        var shearY = Float.NaN
        var car = false
    }
    private class Program(val id: Int) {
        private val uniforms = HashMap<String, Int>()
        fun at(name: String) = uniforms.getOrPut(name) { glGetUniformLocation(id, name) }
    }

    private val buffers = ArrayList<Int>()
    private val textures = ArrayList<Int>()
    private val programs = ArrayList<Int>()
    private var levels = emptyList<Level>()
    private var car: Mesh? = null
    private var scene: Program? = null
    private var heights: Program? = null
    private var indices = 0
    private var framebuffer = 0
    private var depthBuffer = 0
    private var width = 1
    private var height = 1
    private var verifiedPixels = false
    private var ready = false

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        verifiedPixels = false
        forget() // A new context means all old GL names are already gone.
        guarded {
            scene = program(SCENE_VERTEX, SCENE_FRAGMENT)
            heights = program(HEIGHT_VERTEX, HEIGHT_FRAGMENT)
            levels = floors.map { Level(mesh(it), texture(SUN_SIZE, GL_NEAREST), texture(CONTACT_SIZE, GL_LINEAR)) }
            car = if (vehicle.isEmpty()) null else mesh(vehicle)
            indices = indexBuffer(max(levels.maxOfOrNull { it.mesh.indexCount } ?: 0, car?.indexCount ?: 0) / 6)
            val name = IntArray(1)
            glGenFramebuffers(1, name, 0); framebuffer = name[0]
            glGenRenderbuffers(1, name, 0); depthBuffer = name[0]
            glBindRenderbuffer(GL_RENDERBUFFER, depthBuffer)
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, SUN_SIZE, SUN_SIZE)
            for (i in 0..3) glEnableVertexAttribArray(i)
            glEnable(GL_DEPTH_TEST)
            glEnable(GL_CULL_FACE)
            checkGl()
            ready = true
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = max(1, width)
        this.height = max(1, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val f = frame?.takeIf { s -> s.matrix.size >= 16 && s.sun.size >= 3 && s.matrix.all { it.isFinite() } && s.sun.all { it.isFinite() } }
        if (ready && f != null) guarded { updateMaps(f) }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        glClearColor(0.10f, 0.12f, 0.145f, 1f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        if (ready && f != null) guarded {
            drawScene(f)
            checkGl()
            if (!verifiedPixels && width >= 80 && height >= 80) {
                // Validate only the first GL color buffer. No screenshot or image leaves this thread.
                val pixels = ByteBuffer.allocateDirect(64 * 64 * 4)
                var varied = false
                for (i in 1..3) {
                    glReadPixels(width/2-32, height*i/4-32, 64, 64, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
                    checkGl()
                    if ((0 until 4096).any {
                        abs((pixels.get(it*4+1).toInt() and 255) - 31) > 5 ||
                        abs((pixels.get(it*4).toInt() and 255) - 26) > 5
                    }) {
                        varied = true
                        break
                    }
                }
                check(varied)
                verifiedPixels = true
                verified()
            }
        }
    }

    /** Call through GLSurfaceView.queueEvent when discarding the renderer before its context is destroyed. */
    fun release() {
        buffers.toIntArray().let { glDeleteBuffers(it.size, it, 0) }
        textures.toIntArray().let { glDeleteTextures(it.size, it, 0) }
        programs.forEach { glDeleteProgram(it) }
        glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
        glDeleteRenderbuffers(1, intArrayOf(depthBuffer), 0)
        forget()
    }

    private fun forget() {
        ready = false
        buffers.clear(); textures.clear(); programs.clear()
        levels = emptyList(); car = null; scene = null; heights = null
        indices = 0; framebuffer = 0; depthBuffer = 0
    }

    private inline fun guarded(work: () -> Unit) {
        try { work() } catch (e: Throwable) { release(); failed() }
    }

    private fun visible(f: SceneFrame, i: Int) = f.offsets.getOrElse(i) { Float.NaN }.isFinite()

    /** Height maps are redrawn only when the sun or vehicle changes, not when the camera moves. */
    private fun updateMaps(f: SceneFrame) {
        val sunZ = max(f.sun[2], 0.4f) // Limits shadow length near sunrise and sunset.
        val shearX = if (f.sun[2] > 0f) f.sun[0] / sunZ else 0f
        val shearY = if (f.sun[2] > 0f) f.sun[1] / sunZ else 0f
        levels.forEachIndexed { i, level ->
            val hasCar = f.car && i == 1
            if (visible(f, i) && (level.shearX != shearX || level.shearY != shearY || level.car != hasCar)) {
                drawMap(level, level.sunMap, SUN_SIZE, shearX, shearY, hasCar)
                drawMap(level, level.contactMap, CONTACT_SIZE, 0f, 0f, hasCar)
                level.shearX = shearX; level.shearY = shearY; level.car = hasCar
            }
        }
    }

    private fun drawMap(level: Level, target: Int, size: Int, shearX: Float, shearY: Float, hasCar: Boolean) {
        val p = heights ?: return
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0)
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depthBuffer)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        glViewport(0, 0, size, size)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glUseProgram(p.id)
        glUniform2f(p.at("uShear"), shearX, shearY)
        draw(level.mesh)
        if (hasCar) car?.let(::draw)
    }

    private fun drawScene(f: SceneFrame) {
        val p = scene ?: return
        val m = f.matrix
        val day = ((f.sun[2] + 0.1f) / 0.4f).coerceIn(0f, 1f)
        val pixelsPerFoot = sqrt(m[0] * m[0] + m[4] * m[4] + m[8] * m[8]) * width / 2f
        glUseProgram(p.id)
        glUniformMatrix4fv(p.at("uMatrix"), 1, false, m, 0)
        glUniform3f(p.at("uSun"), f.sun[0], f.sun[1], f.sun[2])
        glUniform2f(p.at("uLight"), day, (f.sun[2] / 0.2f).coerceIn(0f, 1f))
        glUniform1f(p.at("uLine"), 1.5f / max(pixelsPerFoot, 0.01f))
        glUniform1i(p.at("uSunMap"), 0)
        glUniform1i(p.at("uContactMap"), 1)
        levels.forEachIndexed { i, level ->
            if (!visible(f, i)) return@forEachIndexed
            val tint = f.tints.getOrElse(i) { 0f }.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
            glUniform1f(p.at("uOffset"), f.offsets[i])
            glUniform2f(p.at("uShear"), level.shearX, level.shearY)
            glUniform3f(p.at("uTint"), 1f + 0.10f * tint, 1f + 0.01f * tint, 1f - 0.12f * tint)
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, level.sunMap)
            glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, level.contactMap)
            draw(level.mesh)
            if (level.car) car?.let(::draw)
        }
    }

    private fun draw(mesh: Mesh) {
        if (mesh.indexCount == 0) return
        glBindBuffer(GL_ARRAY_BUFFER, mesh.buffer)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, STRIDE, 0)
        glVertexAttribPointer(1, 3, GL_BYTE, true, STRIDE, 12)
        glVertexAttribPointer(2, 3, GL_UNSIGNED_BYTE, true, STRIDE, 16)
        glVertexAttribPointer(3, 4, GL_FLOAT, false, STRIDE, 20)
        glDrawElements(GL_TRIANGLES, mesh.indexCount, GL_UNSIGNED_SHORT, 0)
    }

    private fun mesh(blocks: List<Block>): Mesh {
        require(blocks.size * 6 <= MAX_QUADS)
        val out = ByteBuffer.allocateDirect(max(1, blocks.size) * 24 * STRIDE).order(ByteOrder.nativeOrder())
        val boxes = blocks.map(::Solid)
        for (box in boxes) {
            val near = boxes.filter { it !== box && it.touches(box) }
            for (axis in 0..2) for (positive in listOf(false, true)) box.writeFace(out, axis, positive, near)
        }
        val size = out.position()
        out.flip()
        return Mesh(buffer(GL_ARRAY_BUFFER, size, out), size / (4 * STRIDE) * 6)
    }

    private fun indexBuffer(quads: Int): Int {
        val out = ByteBuffer.allocateDirect(max(1, quads) * 12).order(ByteOrder.nativeOrder())
        for (q in 0 until quads) for (corner in QUAD) out.putShort((q * 4 + corner).toShort())
        out.flip()
        return buffer(GL_ELEMENT_ARRAY_BUFFER, out.limit(), out)
    }

    private fun buffer(target: Int, size: Int, data: ByteBuffer): Int {
        val name = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
        buffers += name
        glBindBuffer(target, name)
        glBufferData(target, size, data, GL_STATIC_DRAW)
        return name
    }

    private fun texture(size: Int, filter: Int): Int {
        val name = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        textures += name
        glBindTexture(GL_TEXTURE_2D, name)
        for (key in intArrayOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, key, filter)
        for (key in intArrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, key, GL_CLAMP_TO_EDGE)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, size, size, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        return name
    }

    private fun program(vertex: String, fragment: String): Program {
        val id = glCreateProgram().also { programs += it }
        val status = IntArray(1)
        for ((type, source) in listOf(GL_VERTEX_SHADER to vertex, GL_FRAGMENT_SHADER to fragment)) {
            val shader = glCreateShader(type)
            glShaderSource(shader, source); glCompileShader(shader)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            glAttachShader(id, shader); glDeleteShader(shader) // Now freed along with the program.
            check(status[0] == GL_TRUE)
        }
        listOf("aPos", "aNormal", "aColor", "aEdge").forEachIndexed { i, name -> glBindAttribLocation(id, i, name) }
        glLinkProgram(id)
        glGetProgramiv(id, GL_LINK_STATUS, status, 0)
        check(status[0] == GL_TRUE)
        return Program(id)
    }

    private fun checkGl() = check(glGetError() == GL_NO_ERROR)
}

private val QUAD = intArrayOf(0, 1, 2, 0, 2, 3)

private class Solid(b: Block) {
    val lo = floatArrayOf(min(b.x, b.x2), min(b.y, b.y2), min(b.z, b.z2))
    val hi = floatArrayOf(max(b.x, b.x2), max(b.y, b.y2), max(b.z, b.z2))
    val rgb = b.rgb

    fun touches(o: Solid) = (0..2).all { lo[it] <= o.hi[it] + EPS && hi[it] >= o.lo[it] - EPS }
    fun contains(p: FloatArray) = (0..2).all { p[it] >= lo[it] - 0.001f && p[it] <= hi[it] + 0.001f }

    fun writeFace(out: ByteBuffer, axis: Int, positive: Boolean, near: List<Solid>) {
        val u = (axis + 1) % 3
        val v = (axis + 2) % 3
        val sign = if (positive) 1 else -1
        val plane = if (positive) hi[axis] else lo[axis]
        fun point(a: Float, pu: Float, pv: Float) = FloatArray(3).also { it[axis] = a; it[u] = pu; it[v] = pv }
        val first = point(plane + sign * EPS, lo[u], lo[v])
        val last = point(plane + sign * EPS, hi[u], hi[v])
        if (near.any { it.contains(first) && it.contains(last) }) return // Buried inside a neighbour.

        // An edge is outlined unless neighbouring solid continues past it (flush joint or inside corner).
        fun exposed(along: Int, across: Int, edge: Float) = floatArrayOf(0.1f, 0.5f, 0.9f).any { t ->
            val p = FloatArray(3)
            p[axis] = plane - sign * EPS
            p[across] = edge
            p[along] = lo[along] + (hi[along] - lo[along]) * t
            near.none { it.contains(p) }
        }
        val edges = booleanArrayOf(exposed(v, u, lo[u] - EPS), exposed(v, u, hi[u] + EPS), exposed(u, v, lo[v] - EPS), exposed(u, v, hi[v] + EPS))
        for (corner in if (positive) intArrayOf(0, 1, 3, 2) else intArrayOf(0, 2, 3, 1)) {
            val p = point(plane, if (corner and 1 == 0) lo[u] else hi[u], if (corner and 2 == 0) lo[v] else hi[v])
            p.forEach { out.putFloat(it) }
            for (i in 0..3) out.put((if (i == axis) sign * 127 else 0).toByte())
            out.put((rgb shr 16).toByte()).put((rgb shr 8).toByte()).put(rgb.toByte()).put(-1)
            val distances = floatArrayOf(p[u] - lo[u], hi[u] - p[u], p[v] - lo[v], hi[v] - p[v])
            for (i in 0..3) out.putFloat(if (edges[i]) distances[i] else 99f)
        }
    }
}

// Sheared top view: every sun ray collapses to one texel, which stores the highest surface on that ray.
private const val HEIGHT_VERTEX = """
attribute vec3 aPos; uniform vec2 uShear; varying mediump float vHeight;
void main() {
    vHeight = (aPos.z + 2.0) / 12.0;
    gl_Position = vec4((aPos.xy - uShear * aPos.z) / $EXTENT, 1.0 - 2.0 * vHeight, 1.0);
}"""
private const val HEIGHT_FRAGMENT = """
precision mediump float; varying mediump float vHeight;
void main() { gl_FragColor = vec4(vHeight, 0.0, 0.0, 1.0); }"""

private const val PRECISION = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
#define Q highp
#else
#define Q mediump
#endif
"""
private const val SCENE_VERTEX = """
$PRECISION
attribute vec3 aPos; attribute vec3 aNormal; attribute vec3 aColor; attribute vec4 aEdge;
uniform mat4 uMatrix; uniform float uOffset; uniform vec2 uShear;
varying mediump vec3 vNormal; varying mediump vec3 vColor; varying mediump vec4 vEdge; varying Q float vZ; varying Q vec2 vSunUv; varying Q vec2 vContactUv;
void main() {
    vNormal = aNormal; vColor = aColor; vEdge = aEdge; vZ = aPos.z;
    vec3 p = aPos + aNormal * 0.18; // Normal offset prevents self-shadowing.
    vSunUv = (p.xy - uShear * p.z) / $EXTENT * 0.5 + 0.5;
    vContactUv = (aPos.xy + aNormal.xy * 0.9) / $EXTENT * 0.5 + 0.5;
    gl_Position = uMatrix * vec4(aPos.xy, aPos.z + uOffset, 1.0);
}"""
private const val SCENE_FRAGMENT = """
$PRECISION
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uSunMap; uniform sampler2D uContactMap;
uniform vec3 uSun; uniform vec3 uTint; uniform vec2 uLight; uniform float uLine;
varying mediump vec3 vNormal; varying mediump vec3 vColor; varying mediump vec4 vEdge; varying Q float vZ; varying Q vec2 vSunUv; varying Q vec2 vContactUv;
float lit(vec2 o) { return step(texture2D(uSunMap, vSunUv + o).r * 12.0 - 2.0, vZ + vNormal.z * 0.18 + 0.08); }
float nearby(vec2 feet) {
    float h = texture2D(uContactMap, vContactUv + feet / ${EXTENT * 2f}).r * 12.0 - 2.0;
    return clamp((h - vZ - 0.1) * 0.35, 0.0, 1.0);
}
void main() {
    vec3 n = normalize(vNormal);
    float t = 0.75 / $SUN_SIZE.0;
    float sun = (lit(vec2(t, t)) + lit(vec2(-t, t)) + lit(vec2(t, -t)) + lit(vec2(-t, -t))) * 0.25;
    float contact = nearby(vec2(0.4, 0.4)) + nearby(vec2(-0.4, 0.4)) + nearby(vec2(0.4, -0.4)) + nearby(vec2(-0.4, -0.4))
        + nearby(vec2(1.1, 0.0)) + nearby(vec2(-1.1, 0.0)) + nearby(vec2(0.0, 1.1)) + nearby(vec2(0.0, -1.1));
    float base = mix(mix(0.68, 1.0, smoothstep(0.0, 2.0, vZ)), 1.0, abs(n.z));
    float ao = base * (1.0 - 0.07 * contact);
    float grey = dot(vColor, vec3(0.30, 0.59, 0.11));
    vec3 albedo = mix(vColor, grey * vec3(0.87, 0.96, 1.07), 0.38) * uTint;
    vec3 sky = mix(vec3(0.24, 0.32, 0.47), vec3(0.42, 0.48, 0.56), uLight.x);
    vec3 light = sky * (0.74 + 0.26 * n.z + 0.06 * n.y) * ao;
    light += vec3(0.95, 0.85, 0.71) * uLight.y * max(dot(n, uSun), 0.0) * sun;
    vec3 color = sqrt(albedo * albedo * light);
    float d = min(min(vEdge.x, vEdge.y), min(vEdge.z, vEdge.w));
    float edge = 1.0 - smoothstep(uLine * 0.4, uLine, d);
    gl_FragColor = vec4(mix(color, color * 1.25 + 0.05, edge * 0.7), 1.0);
}"""
