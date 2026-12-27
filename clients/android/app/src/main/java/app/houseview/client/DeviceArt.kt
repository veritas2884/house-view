package app.houseview.client

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlin.math.*

private val Gold = listOf(0xFFB89B6A, 0xFFF3E0BC, 0xFF8A7048, 0xFFD9BF8F, 0xFF7C6440, 0xFFFFF4DC, 0xFFA5895A, 0xFFE6CFA2, 0xFFB89B6A).map { Color(it) }
private val Bolt = floatArrayOf(0.62f, 0f, 0.12f, 0.58f, 0.46f, 0.58f, 0.34f, 1f, 0.88f, 0.4f, 0.54f, 0.4f)
private const val TAU = 6.2831855f

/** Seconds (0–60, wrapping) advanced at ~24 fps while [active] and system animators are on; otherwise parked at 0, no frame work. */
@Composable
private fun rememberAmbientPhase(active: Boolean): FloatState {
    val phase = remember { mutableFloatStateOf(0f) }
    val reduced=LocalCoolDown.current
    LaunchedEffect(active,reduced) {
        phase.floatValue = 0f
        if (!active || reduced) return@LaunchedEffect
        val t0 = withFrameNanos { it }
        while (true) {
            if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) { phase.floatValue = 0f; delay(2000); continue }
            delay(36) // plus the wait for the next vsync: 20–24 fps depending on panel refresh
            withFrameNanos { phase.floatValue = ((it - t0) % 60_000_000_000L) / 1e9f } // every loop period divides 60 s
        }
    }
    return phase
}

@Composable
internal fun ClimateDial(value: String, activity: String, modifier: Modifier = Modifier) {
    val mode = activity.lowercase().let { if (it=="heating") 1 else if (it=="cooling") -1 else 0 }
    val accent = when (mode) { 1 -> Color(0xFFFF9340); -1 -> Color(0xFF8ADCFF); else -> Color(0xFFD8C6A2) }
    val fraction = remember(value) { // arc = the reading itself on a fixed 10–32 °C / 50–90 °F scale; no setpoint is invented
        val n = Regex("[-−]?\\d+(?:[.,]\\d+)?").find(value)?.value?.replace('−', '-')?.replace(',', '.')?.toFloatOrNull()
        val celsius = !value.contains('F', true) && (value.contains('C', true) || (n ?: 0f) < 45f)
        n?.let { if (celsius) (it - 10f) / 22f else (it - 50f) / 40f }?.coerceIn(0f, 1f)
    }
    val phase = rememberAmbientPhase(mode != 0 && fraction != null)
    BoxWithConstraints(modifier.semantics { contentDescription="Thermostat dial" }, contentAlignment = Alignment.Center) {
        val d = minOf(maxWidth, maxHeight)
        Canvas(Modifier.size(d).graphicsLayer { }) { drawDial(fraction, accent, mode != 0, phase.floatValue) }
        val cut = value.indexOfFirst { it == '°' || it.isLetter() }.let { if (it <= 0) value.length else it }
        var shrink by remember(value, d) { mutableFloatStateOf(1f) } // safety net if the font runs wider than estimated
        val ems = cut * 0.5f + (value.length - cut) * 0.25f
        val (font, glow) = with(LocalDensity.current) { (d * (minOf(0.3f, 0.55f / ems) * shrink)).toSp() to (d * 0.07f).toPx() }
        BasicText(
            text = buildAnnotatedString {
                append(value.take(cut))
                withStyle(SpanStyle(Color(0xFFE6D8BC), 0.5.em, baselineShift = BaselineShift(0.4f))) { append(value.drop(cut)) }
            },
            modifier = Modifier.width(d * 0.55f), softWrap = false, maxLines = 1, onTextLayout = { if (it.didOverflowWidth && shrink > 0.4f) shrink *= 0.92f },
            style = TextStyle(Color(0xFFFFF8EC), font, FontWeight.SemiBold, textAlign = TextAlign.Center,
                shadow = Shadow(accent.copy(alpha = if (mode != 0) 0.6f else 0f), blurRadius = glow)),
        )
    }
}

private fun DrawScope.drawDial(fraction: Float?, accent: Color, active: Boolean, t: Float) {
    val d = size.minDimension; val c = center; val r = d * 0.46f; val g = d * 0.375f
    val pulse = if (active) 0.5f + 0.5f * sin(t * TAU / 4f) else 0f
    softShadow(c + Offset(0f, d * 0.022f), d * 0.478f, 1f, 0.8f)
    drawCircle(Brush.sweepGradient(Gold, c), r, c) // lathe-brushed champagne ring
    drawCircle(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.38f), Color.Transparent, Color.Black.copy(alpha = 0.45f)), c.y - r, c.y + r), r, c)
    for (i in 1..5) drawCircle(if (i % 2 == 0) Color.White else Color.Black, g + (r - g) * i / 6f, c, 0.08f, Stroke(d * 0.004f))
    drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFF7E6), Color(0xFF4A3B24)), c.y - r, c.y + r), r - d * 0.004f, c, style = Stroke(d * 0.008f))
    drawCircle(Brush.verticalGradient(listOf(Color(0xFF33281A), Color(0xFFF3E2BE)), c.y - g, c.y + g), g + d * 0.016f, c) // inner chamfer
    drawCircle(Brush.radialGradient(listOf(Color(0xFF1B1E23), Color(0xFF040506)), c - Offset(0f, g * 0.35f), g * 1.35f), g, c) // black glass
    for (i in 0..40) rotate(135f + 6.75f * i, c) {
        val major = i % 5 == 0; val on = fraction != null && i / 40f <= fraction
        drawLine(if (on) accent else Color.White.copy(alpha = if (major) 0.42f else 0.2f),
            Offset(c.x + g * (if (major) 0.78f else 0.81f), c.y), Offset(c.x + g * 0.86f, c.y), d * 0.007f, StrokeCap.Round)
    }
    val ar = g * 0.93f; val tl = c - Offset(ar, ar); val box = Size(ar * 2f, ar * 2f); val w = d * 0.018f
    rotate(135f, c) {
        drawArc(Color.White.copy(alpha = 0.08f), 0f, 270f, false, tl, box, style = Stroke(w, cap = StrokeCap.Round))
        if (fraction != null) {
            val sweep = 270f * fraction; val dim = lerp(accent, Color.Black, 0.55f)
            val tip = c + Offset(cos(sweep / 360f * TAU), sin(sweep / 360f * TAU)) * ar
            if (active) for (k in 1..2) drawArc(accent, 0f, sweep, false, tl, box, (0.08f + 0.1f * pulse) / k, Stroke(w * (1f + 1.2f * k), cap = StrokeCap.Round))
            drawArc(Brush.sweepGradient(0f to dim, max(0.02f, 0.75f * fraction) to accent, 1f to dim, center = c), 0f, sweep, false, tl, box, style = Stroke(w, cap = StrokeCap.Round))
            drawCircle(Brush.radialGradient(listOf(Color.White, accent, Color.Transparent), tip, w * (1.3f + 0.5f * pulse)), w * 1.8f, tip)
        }
    }
    clipPath(Path().apply { addOval(Rect(c, g)) }) { // soft window reflection across the upper glass
        drawCircle(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.02f)), c.y - g, c.y), g * 1.6f, c + Offset(-g * 0.3f, -g * 1.75f))
    }
    drawArc(Color.White, 208f, 34f, false, c - Offset(r, r) * 0.92f, Size(r, r) * 1.84f, 0.55f, Stroke(d * 0.006f, cap = StrokeCap.Round)) // bevel glint
}

@Composable
internal fun VehicleArt(image: Bitmap?, charge: String, charging: Boolean, modifier: Modifier = Modifier) {
    val car = remember(image) { image?.let { it.asImageBitmap() to contentBounds(it) } }
    val level = remember(charge) { charge.trim().removeSuffix("%").trim().replace(',', '.').toFloatOrNull()?.takeIf { it in 0f..100f } }
    val phase = rememberAmbientPhase(charging)
    Canvas(modifier.semantics { if (car!=null) contentDescription="Vehicle artwork" }.graphicsLayer { }) {
        if (car != null && image?.isRecycled == false) { // no bitmap, no car: nothing is substituted
            val src = car.second; val floor = size.height * 0.78f; val k = min(size.width * 0.98f / src.width, floor * 0.97f / src.height)
            val dw = src.width * k; val dh = src.height * k; val foot = Offset(size.width / 2f, floor - dh * 0.03f)
            softShadow(foot, dw * 0.5f, 0.08f, 0.35f) // contact shadow seats the cutout on the dark surface
            drawImage(car.first, src.topLeft, src.size, IntOffset(((size.width - dw) / 2f).roundToInt(), (floor - dh).roundToInt()),
                IntSize(dw.roundToInt(), dh.roundToInt()), filterQuality = FilterQuality.High)
        }
        drawBattery(level, charging, phase.floatValue)
    }
}

internal fun contentBounds(b: Bitmap): IntRect = runCatching { // opaque extent on a coarse grid, so transparent padding never shrinks the car
    val sx = max(1, b.width / 96); val sy = max(1, b.height / 96)
    var l = b.width; var t = b.height; var r = 0; var m = 0
    for (y in 0 until b.height step sy) for (x in 0 until b.width step sx) if (b.getPixel(x, y) ushr 24 > 20) {
        l = min(l, x); t = min(t, y); r = max(r, x); m = max(m, y)
    }
    IntRect(max(0, l - sx), max(0, t - sy), min(b.width, r + sx + 1), min(b.height, m + sy + 1)).takeIf { r >= l && m >= t }
}.getOrNull() ?: IntRect(0, 0, b.width, b.height)

private fun DrawScope.drawBattery(level: Float?, charging: Boolean, t: Float) {
    val bh = size.height * 0.085f; val bw = min(size.width * 0.4f, bh * 9f); val rim = bh * 0.1f
    val x = (size.width - bw) / 2f + (if (charging) bh * 0.55f else 0f); val y = size.height * 0.985f - bh
    drawRoundRect(Color(0xFF05070A), Offset(x, y), Size(bw, bh), CornerRadius(bh / 2f))
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFF3E0BC), Color(0xFF7C6440)), y, y + bh), Offset(x, y), Size(bw, bh), CornerRadius(bh / 2f), style = Stroke(rim))
    drawRoundRect(Color(0xFFC9B083), Offset(x + bw + rim * 1.5f, y + bh * 0.3f), Size(rim * 2f, bh * 0.4f), CornerRadius(rim))
    val pad = rim * 2f; val ih = bh - pad * 2f; val at = Offset(x + pad, y + pad); val fw = max(ih, (bw - pad * 2f) * (level ?: 0f) / 100f)
    if (level != null && level > 0f) { // fill is the reported percentage; an unknown charge leaves the cell empty
        val hue = if (level <= 15f) Color(0xFFFF6A4D) else if (level <= 35f) Color(0xFFFFB454) else Color(0xFF6BE3A8)
        drawRoundRect(Brush.verticalGradient(listOf(lerp(hue, Color.White, 0.4f), hue, lerp(hue, Color.Black, 0.35f)), at.y, at.y + ih), at, Size(fw, ih), CornerRadius(ih / 2f))
        if (charging) { // slow highlight travelling through the charge, 3 s loop, off-screen at phase 0
            val sx = at.x + fw * ((t % 3f) / 3f * 1.6f - 0.3f)
            drawRoundRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.5f), Color.Transparent), sx - fw * 0.25f, sx + fw * 0.25f), at, Size(fw, ih), CornerRadius(ih / 2f))
        }
    }
    if (charging) {
        val s = bh * 1.3f; val o = Offset(x - s * 0.95f, y + (bh - s) / 2f)
        val bolt = Path().apply { for (i in 0..5) (o + Offset(Bolt[i * 2], Bolt[i * 2 + 1]) * s).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) }; close() }
        drawPath(bolt, Color(0xFFFFE9BF), 0.75f + 0.25f * sin(t * TAU / 2f))
    }
}

@Composable
internal fun HealthArt(online: Boolean, modifier: Modifier = Modifier) {
    val phase = rememberAmbientPhase(online)
    Canvas(modifier.semantics { contentDescription="Server status" }.graphicsLayer { }) {
        val s = min(size.width / 110f, size.height / 95f); val h = 15f * s
        val u = Offset(0.866f, -0.5f) * (62f * s); val v = Offset(-0.866f, -0.5f) * (44f * s) // isometric right / left edges
        val p = center + Offset(-7.8f * s, 38f * s); val ground = p + (u + v) * 0.5f + Offset(0f, 4f * s)
        softShadow(ground, 55f * s, 0.5f, 0.5f)
        slab(p, u, v, h, online, phase.floatValue, 0)
        slab(p - Offset(0f, h) + (u + v) * 0.07f, u * 0.86f, v * 0.86f, h * 0.9f, online, phase.floatValue, 1)
    }
}

private fun DrawScope.slab(p: Offset, u: Offset, v: Offset, h: Float, lit: Boolean, t: Float, n: Int) {
    val f = p - Offset(0f, h); val hair = h * 0.06f
    quad(Brush.linearGradient(listOf(Color(0xFF4C4F56), Color(0xFF212327)), f + v, f + u), f, f + u, f + u + v, f + v) // top plate
    quad(Brush.verticalGradient(listOf(Color(0xFF2B2D32), Color(0xFF131416)), f.y, p.y), f, f + v, p + v, p) // short side
    quad(Brush.linearGradient(listOf(Color(0xFF17191C), Color(0xFF08090A)), f, p + u), f, f + u, p + u, p) // glossy front panel
    for (i in 1..7) drawLine(Color.White.copy(alpha = 0.06f), f + v * (i / 8f), f + v * (i / 8f) + u, hair * 0.6f) // brushed grain
    for ((e, a) in listOf(u to 0.6f, v to 0.35f, Offset(0f, h) to 0.22f)) drawLine(Color.White.copy(alpha = a), f, f + e, hair) // edge speculars
    for (i in 0..4) (p + u * (0.46f + 0.095f * i) - Offset(0f, h * 0.7f)).let { a -> // port row
        quad(SolidColor(Color.Black), a, a + u * 0.07f, a + u * 0.07f + Offset(0f, h * 0.4f), a + Offset(0f, h * 0.4f))
    }
    for (i in 0..2) {
        val o = p + u * (0.1f + 0.09f * i) - Offset(0f, h * 0.5f); val r = h * 0.12f
        drawCircle(Color(0xFF2A2D32), r, o); if (!lit) continue // dark lens only when offline
        val hue = if (i == 0) Color(0xFF63F0A6) else Color(0xFF8ADCFF)
        val a = if (i == 0) 1f else 0.72f + 0.28f * sin(t * TAU / (2 + i + n) + i * 2f + n)
        drawCircle(Brush.radialGradient(listOf(hue.copy(alpha = 0.5f * a), Color.Transparent), o, r * 3.5f), r * 3.5f, o)
        drawCircle(lerp(hue, Color.White, 0.3f), r, o, a)
    }
}

private fun DrawScope.quad(brush: Brush, a: Offset, b: Offset, c: Offset, d: Offset) =
    drawPath(Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close() }, brush)

private fun DrawScope.softShadow(at: Offset, radius: Float, squash: Float, core: Float) = scale(1f, squash, at) {
    drawCircle(Brush.radialGradient(core to Color.Black.copy(alpha = 0.62f), 1f to Color.Transparent, center = at, radius = radius), radius, at)
}
