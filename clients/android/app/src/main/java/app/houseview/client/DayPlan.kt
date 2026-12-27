package app.houseview.client

import android.text.format.DateFormat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.text.SimpleDateFormat
import java.time.*
import java.util.Date
import kotlin.math.*
import kotlinx.coroutines.delay
import org.json.JSONObject

private val PlanIce = Color(0xFFB9D3DC)
private val PlanJade = Color(0xFF86B9A4)

/** Indices of timed events sharing any time; touching endpoints do not count. */
internal fun collisionIndices(events: List<WallEvent>): Set<Int> {
    val order = events.indices.filter { !events[it].allDay && events[it].end > events[it].start }.sortedBy { events[it].start }
    val hits = mutableSetOf<Int>()
    var latestEnd = Long.MIN_VALUE
    order.forEachIndexed { position, index ->
        val event = events[index]
        val next = order.getOrNull(position + 1)?.let { events[it].start }
        if (latestEnd > event.start || (next != null && next < event.end)) hits += index
        latestEnd = max(latestEnd, event.end)
    }
    return hits
}

internal fun leaveTime(event: WallEvent, minutes: Int): Long? =
    if (event.allDay) null else event.start - minutes.coerceAtLeast(0) * 60_000L

// Forecast keys read: "condition", "temp", "low". Missing values are never filled in.
private fun JSONObject?.planText(key: String): String? = this?.takeUnless { it.isNull(key) }?.optString(key)?.trim()
    ?.takeIf { it.isNotEmpty() && it.lowercase() !in setOf("unknown", "unavailable", "null") }

private fun degrees(value: String) = if (value.toDoubleOrNull() != null) "$value°" else value

@Composable
internal fun DayPlan(date: LocalDate, events: List<WallEvent>, forecast: JSONObject?, battery: String, charging: String, seconds:Int) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scheme = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val zone = ZoneId.systemDefault()
    val snapshot = events.toList()
    val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val timed = remember(snapshot, dayStart, dayEnd) {
        snapshot.filter { !it.allDay && it.start < dayEnd && (it.end > dayStart || it.start >= dayStart) }.sortedBy { it.start }
    }
    val conflicts = remember(timed) { collisionIndices(timed) }
    val choices = timed.filter { it.start >= dayStart }
    var selected by remember(date, snapshot, zone) { mutableStateOf<WallEvent?>(null) }
    var buffer by remember(date, snapshot, zone) { mutableIntStateOf(0) }
    var minimum by remember(date, zone) { mutableIntStateOf(0) }
    var menuOpen by remember(date, snapshot, zone) { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(60_000L - now % 60_000L); now = System.currentTimeMillis() }
    }
    fun clock(millis: Long): String = DateFormat.getTimeFormat(context).format(Date(millis))
    fun pattern(skeleton: String, millis: Long): String =
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(millis))
    val hourSkeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "ha"

    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp), PlanIce.copy(alpha = .06f).compositeOver(scheme.surface),
        scheme.onSurface, border = BorderStroke(1.dp, PlanIce.copy(alpha = .18f))) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Day planner", Modifier.weight(1f).semantics { heading() }, style = type.headlineSmall, fontWeight = FontWeight.Medium)
                val weather = listOfNotNull(forecast.planText("condition")?.replaceFirstChar { it.titlecase(locale) },
                    forecast.planText("temp")?.let(::degrees), forecast.planText("low")?.let { "Low ${degrees(it)}" })
                Text(weather.joinToString(" · ").ifEmpty { "Weather unknown" }, Modifier.weight(1f, fill = false),
                    color = PlanIce, style = type.titleSmall)
            }
            val allDay = snapshot.count { it.allDay }
            val crossing = timed.count { it.start < dayStart || it.end > dayEnd }
            val summary = listOfNotNull(if (timed.isEmpty()) "No timed events" else "${timed.size} timed",
                "$allDay all-day".takeIf { allDay > 0 }, "$crossing crossing midnight".takeIf { crossing > 0 }).joinToString(" · ")
            Text(summary, color = scheme.onSurfaceVariant, style = type.bodyMedium)
            if (timed.isNotEmpty()) {
                val overlapText = timed.filterIndexed { i, _ -> i in conflicts }.joinToString { "${it.title} at ${clock(it.start)}" }
                PlanTimeline(date, zone, dayStart, dayEnd, timed, conflicts, now, { pattern(hourSkeleton, it) },
                    "Day timeline, $summary. " + if (conflicts.isEmpty()) "No overlapping times." else "Overlap · $overlapText.")
                if (conflicts.isNotEmpty()) Text("● ${conflicts.size} events have overlapping times (outlined)",
                    color = scheme.error, style = type.labelLarge)
            }
            if (choices.isNotEmpty()) {
                HorizontalDivider(color = PlanIce.copy(alpha = .14f))
                Text("Departure", Modifier.semantics { heading() }, color = PlanJade, style = type.titleMedium)
                Box {
                    OutlinedButton({ menuOpen = true }, Modifier.fillMaxWidth()) {
                        Text(selected?.let { "${clock(it.start)} · ${it.title}" } ?: "Choose an appointment",
                            color = PlanIce, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DropdownMenu(menuOpen, { menuOpen = false }) {
                        DropdownMenuItem({ Text("None") }, { selected = null; buffer = 0; menuOpen = false })
                        choices.forEach { event ->
                            DropdownMenuItem({ Text("${clock(event.start)} · ${event.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                { if (selected !== event) buffer = 0; selected = event; menuOpen = false })
                        }
                    }
                }
                selected?.let { event ->
                    Row(Modifier.fillMaxWidth()) {
                        listOf(-15, -5, 5, 15, 60).forEach { step ->
                            TextButton({ buffer = (buffer + step).coerceIn(0, 1440) }, Modifier.weight(1f).semantics {
                                contentDescription = "${if (step > 0) "Add" else "Remove"} ${abs(step)} minutes of travel buffer"
                            }, enabled = if (step > 0) buffer < 1440 else buffer > 0, contentPadding = PaddingValues(0.dp)) {
                                Text(if (step > 0) "+$step" else "−${-step}")
                            }
                        }
                    }
                    val leave = leaveTime(event, buffer)
                    val message = if (buffer == 0 || leave == null) "Set a travel buffer in minutes to see a departure time." else {
                        val leaveDate = Instant.ofEpochMilli(leave).atZone(zone).toLocalDate()
                        val day = if (leaveDate == date) "" else " on ${pattern("EEEMMMd", leave)}"
                        val shift = zone.rules.getOffset(Instant.ofEpochMilli(leave)) != zone.rules.getOffset(Instant.ofEpochMilli(event.start))
                        "Leave by ${clock(leave)}$day" + (if (shift) " (clock change included)" else "") +
                            if (leave < now) ". This time has passed." else ""
                    }
                    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.titleLarge)
                    PinDeparture(event,buffer)
                    val length = listOfNotNull("${buffer / 60} hr".takeIf { buffer >= 60 }, "${buffer % 60} min".takeIf { buffer % 60 > 0 })
                    if (buffer > 0) Text("Uses only your ${length.joinToString(" ")} buffer. Route and traffic are not checked.",
                        color = scheme.onSurfaceVariant, style = type.bodySmall)
                }
            }
            HorizontalDivider(color = PlanIce.copy(alpha = .14f))
            val level = battery.trim().removeSuffix("%").trim().toFloatOrNull()?.takeIf { it in 0f..100f }
            Text("EV charge", Modifier.semantics { heading() }, color = PlanJade, style = type.titleMedium)
            Text("Battery ${level?.let { "${floor(it).toInt()}%" } ?: "unknown"} · ${charging.trim().ifEmpty { "unknown" }}",
                style = type.bodyLarge)
            if (seconds >= 0) Text("Report age at refresh · "+(seconds/60)+" min", style=type.bodySmall)
            Slider(minimum.toFloat(), { minimum = it.roundToInt() }, Modifier.fillMaxWidth().semantics {
                contentDescription = "Minimum charge you want"
                stateDescription = if (minimum == 0) "No minimum" else "$minimum percent"
            }, valueRange = 0f..100f, steps = 19, colors = SliderDefaults.colors(thumbColor = PlanJade, activeTrackColor = PlanJade))
            Text(when {
                minimum == 0 -> "Slide to set the minimum charge you want."
                level == null -> "Your minimum is $minimum%. It can't be compared without a battery reading."
                level >= minimum -> "If this reading is current, the battery meets your $minimum% minimum."
                else -> "If this reading is current, the battery is ${ceil(minimum - level).toInt()} points below your $minimum% minimum."
            }, style = type.bodyMedium)
            Text("Comparison only. It does not estimate range or control charging.", color = scheme.onSurfaceVariant, style = type.bodySmall)
        }
    }
}

@Composable
private fun PlanTimeline(date: LocalDate, zone: ZoneId, dayStart: Long, dayEnd: Long, events: List<WallEvent>, conflicts: Set<Int>,
    now: Long, hourLabel: (Long) -> String, description: String) {
    val measurer = rememberTextMeasurer()
    val scheme = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelMedium
    val laneEnds = mutableListOf<Long>()
    val lanes = events.map { event ->
        val end = max(event.end, event.start + 20 * 60_000L)
        val lane = laneEnds.indexOfFirst { it <= event.start }
        if (lane >= 0) lane.also { laneEnds[it] = end } else { laneEnds += end; laneEnds.lastIndex }
    }
    val laneHeight = with(LocalDensity.current) { max(30.dp.toPx(), 26.sp.toPx()).toDp() }
    val labelHeight = with(LocalDensity.current) { 24.sp.toDp() }
    Canvas(Modifier.fillMaxWidth().height(laneHeight * laneEnds.size + labelHeight).clipToBounds()
        .semantics { contentDescription = description }) {
        val bottom = size.height - labelHeight.toPx()
        fun x(millis: Long) = ((millis - dayStart).toDouble() / (dayEnd - dayStart) * size.width).toFloat()
        var labelEnd = Float.NEGATIVE_INFINITY
        for (hour in 0..24 step 3) {
            val tick = if (hour == 0) dayStart else if (hour == 24) dayEnd else date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
            drawLine(PlanIce.copy(alpha = if (hour % 6 == 0) .28f else .12f), Offset(x(tick), 0f), Offset(x(tick), bottom), 1.dp.toPx())
            if (hour % 6 == 0) {
                val label = measurer.measure(hourLabel(tick), style, maxLines = 1)
                val left = (x(tick) - label.size.width / 2f).coerceIn(0f, max(0f, size.width - label.size.width))
                if (left > labelEnd) drawText(label, scheme.onSurfaceVariant, Offset(left, bottom + 4.dp.toPx()))
                if (left > labelEnd) labelEnd = left + label.size.width + 4.dp.toPx()
            }
        }
        events.forEachIndexed { index, event ->
            val overhang = 12.dp.toPx() // Bars crossing midnight run off the edge.
            val left = if (event.start < dayStart) -overhang else x(event.start).coerceAtMost(size.width - 8.dp.toPx())
            val right = max(if (event.end > dayEnd) size.width + overhang else x(event.end), left + 8.dp.toPx())
            val origin = Offset(left, lanes[index] * laneHeight.toPx() + 3.dp.toPx())
            val bar = Size(right - left, laneHeight.toPx() - 6.dp.toPx())
            val fill = event.color.compositeOver(scheme.surface)
            drawRoundRect(fill, origin, bar, CornerRadius(7.dp.toPx()))
            if (index in conflicts) {
                drawRoundRect(scheme.error, origin, bar, CornerRadius(7.dp.toPx()), Stroke(2.dp.toPx()))
                drawCircle(scheme.error, 4.dp.toPx(), Offset(max(left, 0f) + 4.dp.toPx(), origin.y + 2.dp.toPx()))
            }
            val textLeft = max(left, 0f) + 10.dp.toPx()
            val room = (min(right, size.width) - textLeft - 6.dp.toPx()).toInt()
            if (room > 36.dp.toPx()) {
                val title = measurer.measure(event.title, style, TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room))
                drawText(title, if (fill.luminance() > .2f) Color(0xFF10201F) else Color.White,
                    Offset(textLeft, origin.y + (bar.height - title.size.height) / 2f))
            }
        }
        if (now in dayStart until dayEnd) drawLine(PlanJade, Offset(x(now), 0f), Offset(x(now), bottom), 2.dp.toPx())
    }
}
