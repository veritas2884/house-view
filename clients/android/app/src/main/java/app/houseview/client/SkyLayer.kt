package app.houseview.client

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val SKY_LEVELS = 6
private const val SKY_FRAME_MS = 41L
private val SkyRainColor = Color(0xFFDCE8FF)
private val SkySnowColor = Color.White

@Composable
fun SkyLayer(particles: List<Track>, snow: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }
    val clock = remember { mutableStateOf(skyNowSeconds()) }
    if (!reduceMotion) {
        LaunchedEffect(Unit) {
            while (isActive) {
                withFrameMillis { }
                clock.value = skyNowSeconds()
                delay(SKY_FRAME_MS)
            }
        }
    }
    val buckets = remember { SkyBuckets() }
    Canvas(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .clearAndSetSemantics { }
    ) {
        val time = if (reduceMotion) 0.0 else clock.value
        drawSky(particles, snow, time, buckets)
    }
}

// The portrait landscape drives all three planes with one lifecycle-aware clock.
@Composable internal fun MappedSky(particles:List<Track>, snow:Boolean, clock:State<Float>) {
    val buckets = remember { SkyBuckets() }
    Canvas(Modifier.fillMaxSize().clipToBounds().clearAndSetSemantics { }) {
        drawSky(particles, snow, clock.value.coerceAtLeast(0f).toDouble(), buckets)
    }
}

private fun skyNowSeconds(): Double = System.currentTimeMillis() / 1000.0

private class SkyBuckets {
    val primary = Array(SKY_LEVELS) { Path() }
    val rings = Array(SKY_LEVELS) { Path() }
    val drops = Array(SKY_LEVELS) { Path() }

    fun reset() {
        for (i in 0 until SKY_LEVELS) {
            primary[i].reset()
            rings[i].reset()
            drops[i].reset()
        }
    }
}

private fun skyFract(v: Double): Double = v - floor(v)

private fun skySmooth(x: Float): Float {
    val c = x.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
}

private fun skyLevel(a: Float): Int {
    if (a <= 0.03f) return -1
    return min(SKY_LEVELS - 1, (a.coerceAtMost(1f) * SKY_LEVELS).toInt())
}

private fun DrawScope.drawSky(particles: List<Track>, snow: Boolean, time: Double, b: SkyBuckets) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f || particles.isEmpty()) return
    b.reset()

    val unit = max(0.5f, min(w, h) / 360f)
    val fall = if (snow) 0.76f else 0.86f
    val pi = PI.toFloat()

    for (t in particles) {
        if (!t.period.isFinite() || t.period <= 0.05f ||
            !t.x.isFinite() || !t.y.isFinite() || !t.dx.isFinite() || !t.dy.isFinite()
        ) continue
        val s = (if (t.size.isFinite()) t.size else 1f).coerceIn(0.4f, 1.5f)
        val phase = if (t.phase.isFinite()) t.phase else 0f
        val c = skyFract(time / t.period + phase).toFloat()
        val sx = t.x * w
        val sy = t.y * h
        val vx = t.dx * w
        val vy = t.dy * h
        val ex = sx + vx
        val ey = sy + vy
        val weight = 0.55f + 0.45f * (s - 0.4f) / 1.1f

        if (snow) {
            val r = (0.9f + 1.1f * s) * unit
            if (c < fall) {
                val u = c / fall
                val env = min(1f, (1f - u) * 4f)
                val sway = sin(2f * pi * (u * 1.3f + phase)) * 3.5f * unit * s * env
                val px = sx + vx * u + sway
                val py = sy + vy * u
                val i = skyLevel(skySmooth(min(1f, u / 0.12f)) * weight)
                if (i >= 0) b.primary[i].addOval(Rect(px - r, py - r, px + r, py + r))
            } else {
                val v = (c - fall) / (1f - fall)
                val k = skySmooth(min(1f, v / 0.2f))
                val cw = r * (2f + 0.8f * k)
                val ch = r * (2f - 1.2f * k)
                val cy = ey - ch / 2f + r * (1f - k)
                val fade = 1f - skySmooth(max(0f, (v - 0.4f) / 0.6f))
                val i = skyLevel(weight * fade)
                if (i >= 0) {
                    b.primary[i].addOval(Rect(ex - cw / 2f, cy - ch / 2f, ex + cw / 2f, cy + ch / 2f))
                }
            }
        } else {
            if (c < fall) {
                val u = c / fall
                val len = hypot(vx, vy)
                val ux = if (len > 0.001f) vx / len else 0f
                val uy = if (len > 0.001f) vy / len else 1f
                val hx = sx + vx * u
                val hy = sy + vy * u
                val tail = min((6f + 8f * s) * unit, u * len)
                val i = skyLevel(skySmooth(min(1f, u / 0.12f)) * weight)
                if (tail > 0.25f && i >= 0) {
                    b.primary[i].moveTo(hx - ux * tail, hy - uy * tail)
                    b.primary[i].lineTo(hx, hy)
                }
            } else {
                val v = (c - fall) / (1f - fall)
                val e = 1f - (1f - v) * (1f - v)
                val fade = (1f - v) * (1f - v) * weight
                val i = skyLevel(fade)
                if (i >= 0) {
                    val rx = (1.5f + 5f * e) * unit * s
                    val ry = rx * 0.32f
                    b.rings[i].addOval(Rect(ex - rx, ey - ry, ex + rx, ey + ry))
                    val lift = sin(pi * v) * 3.5f * unit * s
                    val dr = 0.55f * unit * (0.6f + 0.4f * s)
                    for (k in 0..1) {
                        val side = if (k == 0) -1f else 1f
                        val qx = ex + side * (1f + 4.5f * e) * unit * s
                        val qy = ey - lift
                        b.drops[i].addOval(Rect(qx - dr, qy - dr, qx + dr, qy + dr))
                    }
                }
            }
        }
    }

    val dropStroke = Stroke(width = unit, cap = StrokeCap.Round)
    val ringStroke = Stroke(width = 0.8f * unit, cap = StrokeCap.Round)
    for (i in 0 until SKY_LEVELS) {
        val lv = (i + 0.5f) / SKY_LEVELS
        if (snow) {
            if (!b.primary[i].isEmpty) drawPath(b.primary[i], SkySnowColor, alpha = 0.85f * lv)
        } else {
            if (!b.primary[i].isEmpty) {
                drawPath(b.primary[i], SkyRainColor, alpha = 0.42f * lv, style = dropStroke)
            }
            if (!b.rings[i].isEmpty) {
                drawPath(b.rings[i], SkyRainColor, alpha = 0.32f * lv, style = ringStroke)
            }
            if (!b.drops[i].isEmpty) {
                drawPath(b.drops[i], SkyRainColor, alpha = 0.38f * lv)
            }
        }
    }
}
