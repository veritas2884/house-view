package app.houseview.client

import androidx.compose.material3.Button
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import org.json.JSONObject

private val Teal = Color(0xFF5BD6B2)
private val Bone = Color(0xFFF0F3FF)
private val Mist = Color(0xFFA6B1C8)
private val MeterTrack = Color(0xFF2D354B)
private val PercentRx = Regex("(\\d+(?:\\.\\d+)?)\\s*%")
private val NumberRx = Regex("\\d+(?:\\.\\d+)?")
private val TargetRx = Regex("target|set ?point|heat to|cool to", RegexOption.IGNORE_CASE)

@Composable
internal fun AnswerPanels(d: Display, panel: JSONObject, m: HomeSnapshot) {
    when (panel.str("kind")) {
        "game" -> GamePanel(panel)
        "climate" -> ClimatePanel(d, panel, m)
        "server" -> ServerPanel(d, panel, m)
        "car" -> CarPanel(d, m)
        "news" -> NewsPanel(panel)
        "weather" -> WeatherPanel(m,panel)
    }
}

private fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key).trim()
private fun clean(v: Any?) = v?.toString()?.trim()?.takeUnless { it == "null" }.orEmpty()
private fun degrees(s: String) = if (s.toDoubleOrNull() != null) "$s°" else s
private fun num(v: Float) = if (v % 1f == 0f) v.toInt().toString() else "%.1f".format(v)
private fun percent(s: String) = PercentRx.find(s)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it in 0f..100f }
private fun split(row: String) = row.substringBefore(" · ").trim() to row.substringAfter(" · ", "").trim()
private fun JSONObject.series(key: String): List<Float?> =
    optJSONObject("history")?.optJSONArray(key)?.let { a ->
        List(a.length()) { i -> a.optDouble(i).toFloat().takeIf { it.isFinite() } }
    }.orEmpty()

@Composable
private fun Glass(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 8.dp, bottomEnd = 22.dp, bottomStart = 8.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(listOf(Deep, Ink)))
            .border(1.dp, Brush.linearGradient(listOf(Ice.copy(alpha = .55f), Teal.copy(alpha = .12f))), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title.uppercase(), Modifier.semantics { heading() }, color = Teal, fontSize = 12.sp,
            letterSpacing = 1.6.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun Note(s: String) = Text(s, color = Mist, fontSize = 13.sp, lineHeight = 18.sp)

@Composable
private fun Hero(s: String) =
    Text(s, color = Bone, fontSize = 32.sp, lineHeight = 38.sp, fontFamily = FontFamily.Serif)

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = Mist, fontSize = 14.sp)
        if (value.isNotBlank())
            Text(value, Modifier.weight(1f), color = Bone, fontSize = 14.sp, textAlign = TextAlign.End)
    }
}

@Composable
private fun Action(d: Display, m: HomeSnapshot, route: String, label: String) {
    if (route != "system" && "devices" !in m.actions) return
    OutlinedButton(onClick = { d.open(route) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Ice.copy(alpha = .6f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ice)
    ) { Text(label, textAlign = TextAlign.Center) }
}

@Composable
private fun Gauge(label: String, value: String, pct: Float, tint: Color) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(6.dp)) {
        Fact(label, value)
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(MeterTrack)) {
            Box(Modifier.fillMaxWidth(pct / 100f).fillMaxHeight().clip(RoundedCornerShape(4.dp))
                .background(Brush.horizontalGradient(listOf(tint.copy(alpha = .55f), tint))))
        }
    }
}

@Composable
private fun Spark(name: String, values: List<Float?>, unit: String, tint: Color,
    guides: List<Float> = emptyList(), percentScale: Boolean = false) {
    val real = values.filterNotNull()
    if (real.size < 2) return Note("More readings needed for $name")
    val all = real + guides
    val pad = maxOf((all.max() - all.min()) * .12f, .5f)
    val lo = if (percentScale) 0f else all.min() - pad
    val hi = if (percentScale) 100f else all.max() + pad
    Canvas(Modifier.fillMaxWidth().height(58.dp)) {
        val inset = 3.dp.toPx()
        fun x(i: Int) = inset + (size.width - 2 * inset) * i / (values.size - 1)
        fun y(v: Float) = inset + (size.height - 2 * inset) * (1f - ((v - lo) / (hi - lo)).coerceIn(0f, 1f))
        drawLine(MeterTrack, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        guides.forEach {
            drawLine(Bone.copy(alpha = .6f), Offset(0f, y(it)), Offset(size.width, y(it)), 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))
        }
        val path = Path()
        values.forEachIndexed { i, v ->
            if (v != null) {
                val joined = values.getOrNull(i - 1) != null
                if (joined) path.lineTo(x(i), y(v)) else path.moveTo(x(i), y(v))
                if (!joined && values.getOrNull(i + 1) == null) drawCircle(tint, 2.dp.toPx(), Offset(x(i), y(v)))
            }
        }
        drawPath(path, tint, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    Note("$name · low ${num(real.min())}$unit, high ${num(real.max())}$unit, last reading ${num(real.last())}$unit" +
        if (guides.isEmpty()) "" else ". Dashed line shows target")
}

@Composable
private fun Team(name: String, side: String, tint: Color, modifier: Modifier) {
    val words = name.split(' ', '-').filter { it.firstOrNull()?.isLetterOrDigit() == true }
    val mark = (if (words.size > 1) words.take(3).joinToString("") { it.take(1) } else name.take(3)).uppercase()
    val markSize = with(LocalDensity.current) { 21.dp.toSp() } // Decorative: the full name below scales.
    Column(modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(68.dp, 76.dp).clearAndSetSemantics {}.drawBehind {
            val w = size.width; val h = size.height
            val p = Path().apply {
                moveTo(w * .06f, h * .12f); lineTo(w * .5f, h * .02f); lineTo(w * .94f, h * .12f); lineTo(w * .94f, h * .55f)
                cubicTo(w * .94f, h * .78f, w * .7f, h * .92f, w * .5f, h * .98f)
                cubicTo(w * .3f, h * .92f, w * .06f, h * .78f, w * .06f, h * .55f); close()
            }
            drawPath(p, Brush.verticalGradient(listOf(tint.copy(alpha = .32f), tint.copy(alpha = .05f))))
            drawPath(p, tint, style = Stroke(1.5.dp.toPx()))
        }, Alignment.Center) {
            Text(mark.ifBlank { "–" }, color = Bone, fontSize = markSize, fontFamily = FontFamily.Serif, maxLines = 1)
        }
        Text(name.ifBlank { "Team not listed" }, color = Bone, fontSize = 15.sp, textAlign = TextAlign.Center)
        Note(side)
    }
}

@Composable
private fun GamePanel(p: JSONObject) = Glass("Matchup") {
    val start = p.optLong("start")
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(start) {
        now = System.currentTimeMillis() / 1000
        while (start > now) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            now = System.currentTimeMillis() / 1000
        }
    }
    val versus = @Composable { Text("VS", color = Mist, fontFamily = FontFamily.Serif, letterSpacing = 2.sp) }
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Team(p.str("away"), "Away", Ice, Modifier.fillMaxWidth()); versus()
            Team(p.str("home"), "Home", Teal, Modifier.fillMaxWidth())
        }
    } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Team(p.str("away"), "Away", Ice, Modifier.weight(1f))
        Box(Modifier.height(76.dp), Alignment.Center) { versus() }
        Team(p.str("home"), "Home", Teal, Modifier.weight(1f))
    }
    if (start > now) {
        val mins = (start - now + 59) / 60
        val parts = listOf(mins / 1440 to "day", mins / 60 % 24 to "hour", mins % 60 to "minute").filter { it.first > 0 }
        val spoken = parts.joinToString(" ") { (n, u) -> "$n $u${if (n == 1L) "" else "s"}" }
        Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Starts in $spoken" },
            horizontalAlignment = Alignment.CenterHorizontally) {
            Note("Starts in")
            Hero(parts.joinToString(" ") { (n, u) -> "$n${u.first()}" })
        }
    } else Note(if (start <= 0) "Start time TBA" else "Scheduled start time has passed")
    listOf("When" to "when", "Channel" to "channel", "Venue" to "venue").forEach { (label, key) ->
        p.str(key).takeIf { it.isNotBlank() }?.let { Fact(label, it) }
    }
}

@Composable
private fun ClimatePanel(d: Display, p: JSONObject, m: HomeSnapshot) = Glass("Climate") {
    val zones = p.str("zone").let { if (it == "first" || it == "second") listOf(it) else listOf("first", "second") }
    val roomy = LocalDensity.current.fontScale <= 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (zones.size > 1 && roomy && maxWidth >= 520.dp) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            zones.forEach { Zone(d, p, m, it, Modifier.weight(1f)) }
        } else Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
            zones.forEach { Zone(d, p, m, it, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun Zone(d: Display, p: JSONObject, m: HomeSnapshot, id: String, modifier: Modifier) {
    val tile = m.tiles.firstOrNull { it.id == id }
    val name = tile?.label.orEmpty().ifBlank { if (id == "first") "First zone" else "Second zone" }
    val targets = m.details(id).map(::split).filter { TargetRx.containsMatchIn(it.first) && it.second.isNotBlank() }
    val guides = targets.flatMap { t -> NumberRx.findAll(t.second).mapNotNull { it.value.toFloatOrNull() }.toList() }.take(2)
    Column(modifier, Arrangement.spacedBy(8.dp)) {
        Text(name, Modifier.semantics { heading() }, color = Ice, fontSize = 16.sp)
        Hero(degrees(tile?.value.orEmpty()).ifBlank { "Unavailable" })
        tile?.detail?.takeIf { it.isNotBlank() }?.let { Note(it) }
        targets.forEach { Fact(it.first, degrees(it.second)) }
        if (targets.isEmpty() && !TargetRx.containsMatchIn(tile?.detail.orEmpty())) Note("Target not reported")
        Spark("Last six hours", p.series(id), "°", if (id == "first") Ice else Teal, guides)
        if(tile!=null)Action(d, m, "quick/$id", "Open $name controls")
    }
}

@Composable
private fun Rows(rows: List<String>) = rows.filter { it.isNotBlank() }.map(::split).forEach { (label, value) ->
    val pct = percent(value)
    if (pct == null) Fact(label, value)
    else Gauge(label, value, pct, if (label.contains("available", true) || label.contains("free", true)) Ice else Teal)
}

@Composable
private fun ServerPanel(d: Display, p: JSONObject, m: HomeSnapshot) = Glass("System") {
    val rows = m.details("system")
    if (rows.isEmpty()) Note("System readings unavailable") else Rows(rows)
    listOf(Triple("cpu", "CPU history", Teal), Triple("memory", "Memory history", Ice)).forEach { (key, name, tint) ->
        p.series(key).takeIf { it.isNotEmpty() }?.let { Spark(name, it, "%", tint, percentScale = true) }
    }
    Action(d, m, "system", "Open system details")
}

@Composable
private fun CarPanel(d: Display, m: HomeSnapshot) {
    val tile = m.tiles.firstOrNull { it.id == "vehicle" }
    val rows = m.details("vehicle")
    Glass(tile?.label.orEmpty().ifBlank { "Vehicle" }) {
        Hero(tile?.value.orEmpty().ifBlank { "Status unavailable" })
        tile?.detail?.takeIf { it.isNotBlank() }?.let { Note(it) }
        val tilePct = percent(tile?.value.orEmpty())
        if (tilePct != null && rows.none { percent(split(it).second) == tilePct }) Gauge("Charge", "${num(tilePct)}%", tilePct, Teal)
        Rows(rows)
        if(tile!=null)Action(d, m, "quick/vehicle", "Open vehicle controls")
    }
}

@Composable
private fun NewsPanel(p: JSONObject) = Glass("Headlines") {
    val a = p.optJSONArray("titles")
    val titles = List(a?.length() ?: 0) { clean(a?.opt(it)) }.filter { it.isNotBlank() }
    if (titles.isEmpty()) Note("No headlines available")
    titles.forEachIndexed { i, title ->
        Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
            Text("${i + 1}", color = Teal, fontSize = 20.sp, fontFamily = FontFamily.Serif)
            Text(title, Modifier.weight(1f), color = Bone, fontSize = 16.sp, lineHeight = 22.sp)
        }
    }
}

@Composable
private fun WeatherPanel(m: HomeSnapshot,panel:JSONObject) = Glass("Weather") {
    Hero(degrees(clean(m.temperature)).ifBlank { "Temperature unavailable" })
    clean(m.condition).takeIf { it.isNotBlank() }?.let { Text(it, color = Ice, fontSize = 16.sp) }
    val a = panel.optJSONArray("forecast")
    val items = List(a?.length() ?: 0) { a?.optJSONObject(it) }.filterNotNull()
    val daily = items.size > 1 && items.zipWithNext().all { (x, y) -> y.optLong("at") - x.optLong("at") >= 72_000 }
    val day = DateTimeFormatter.ofPattern("EEE")
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    if (items.isEmpty()) Note("Forecast unavailable")
    items.take(8).forEach { f ->
        val at = f.optLong("at").takeIf { it > 0 }?.let { Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()) }
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(at?.let { if (daily) it.format(day) else "${it.format(day)} ${it.format(time)}" } ?: "Time unavailable",
                    color = Bone, fontSize = 14.sp)
                f.str("condition").takeIf { it.isNotBlank() }?.let { Note(it) }
            }
            Text(degrees(f.str("temp")).ifBlank { "—" }, color = Ice, fontSize = 18.sp, fontFamily = FontFamily.Serif)
        }
    }
    if (items.size > 8) Note("Showing 8 of ${items.size} forecast entries")
}

@Composable internal fun VisualAnswer(d:Display,m:HomeSnapshot){
    val panel=d.panel?:return
    if(!m.wall)return
    when(panel.optString("kind")){
        "events"->Glass("Camera history"){
            val rows=panel.optJSONArray("events")
            repeat(minOf(12,rows?.length()?:0)){i->
                val item=rows?.optJSONObject(i)?:return@repeat
                val slot=m.cameras.firstOrNull{it.slot==item.optString("slot")}?:return@repeat
                val at=item.optLong("at")
                if(at !in (System.currentTimeMillis()/1000-86400)..(System.currentTimeMillis()/1000+10))return@repeat
                val date=Instant.ofEpochSecond(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE h:mm a"))
                OutlinedButton(onClick={
                    d.open("")
                    d.showCamera(CameraFocus(slot.slot,playback=(at-3).coerceAtLeast(System.currentTimeMillis()/1000-86300)))
                },modifier=Modifier.fillMaxWidth()){
                    Text(slot.label+" · "+item.optString("kind")+" · "+date)
                }
            }
        }
        "music"->if(m.raw.optJSONObject("music")?.optBoolean("requests")==true)Glass("Stereo"){
            val q=panel.optString("query")
            val music=m.raw.optJSONObject("music")
            if(q.isNotBlank())Hero(q) else Note(music?.optString("title").orEmpty().ifBlank{"Spotify"})
            OutlinedButton(onClick={d.findMusic(q)}){Text(if(q.isBlank())"Open Spotify" else "Find matches")}
        }
        "notes" -> Button({d.board()}) {Text("Room notes")}
        else-> AnswerPanels(d,panel,m)
    }
}
