package app.houseview.client

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Events
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter

internal fun writableCalendars(all: List<Source>, chosen: Set<String>) =
    all.filter { it.key in chosen && it.syncing && it.writable }

internal data class EventDraft(
    val title: String, val day: LocalDate, val from: LocalTime, val until: LocalTime,
    val allDay: Boolean, val privateEvent: Boolean, val zone: ZoneId
) {
    // Reject ambiguous and non-existent wall times rather than shifting them.
    fun interval(): Pair<Long,Long>? {
        val tz = if (allDay) ZoneOffset.UTC else zone
        val start = if (allDay) day.atStartOfDay() else day.atTime(from)
        val end = if (allDay) day.plusDays(1).atStartOfDay() else day.atTime(until)
        fun instant(t: LocalDateTime): Long? {
            val offset = tz.rules.getValidOffsets(t).singleOrNull() ?: return null
            return t.toInstant(offset).toEpochMilli()
        }
        if (end <= start) return null
        return Pair(instant(start) ?: return null, instant(end) ?: return null)
    }

    fun values(calendar: Long): ContentValues {
        val (start,end) = requireNotNull(interval())
        require(title.isNotBlank() && title.length <= 180)
        return ContentValues().apply {
            put(Events.CALENDAR_ID, calendar)
            put(Events.TITLE, title.trim())
            put(Events.DTSTART, start)
            put(Events.DTEND, end)
            put(Events.ALL_DAY, if (allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (allDay) "UTC" else zone.id)
            put(Events.ACCESS_LEVEL, if (privateEvent) Events.ACCESS_PRIVATE else Events.ACCESS_DEFAULT)
        }
    }
}

private fun saveEvent(context: Context, chosen: Set<String>, key: String, draft: EventDraft): String {
    val denied = "Calendar unavailable. Check permissions and selected calendars."
    if (listOf(Manifest.permission.READ_CALENDAR,Manifest.permission.WRITE_CALENDAR).any {
            context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return denied
    val calendar = runCatching { writableCalendars(sources(context),chosen).singleOrNull { it.key == key } }
        .getOrNull() ?: return denied
    val uncertain = "Could not verify the save. Check the calendar before trying again."
    return try {
        val uri = context.contentResolver.insert(Events.CONTENT_URI,draft.values(calendar.id)) ?: return uncertain
        val confirmed = context.contentResolver.query(uri,arrayOf(Events.CALENDAR_ID),null,null,null)?.use {
            it.moveToFirst() && it.getLong(0) == calendar.id
        }
        if (confirmed == true) "Saved on this tablet. Google Calendar handles sync." else uncertain
    } catch (_: Exception) { uncertain }
}

@Composable internal fun AddEvent(initial: LocalDate, chosen: Set<String>, finish: (String?)->Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf<List<Source>?>(null) }
    var selection by remember { mutableStateOf<Source?>(null) }
    var menu by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(initial) }
    val now = remember { LocalDateTime.now() }
    var from by remember { mutableStateOf(LocalTime.of(if (initial == now.toLocalDate()) (now.hour+1).coerceAtMost(22) else 9,0)) }
    var until by remember { mutableStateOf(from.plusHours(1)) }
    var allDay by remember { mutableStateOf(false) }
    var privateEvent by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val draft = EventDraft(title,day,from,until,allDay,privateEvent,ZoneId.systemDefault())
    val ready = !saving && selection != null && title.isNotBlank() && draft.interval() != null
    LaunchedEffect(chosen) {
        val valid = withContext(Dispatchers.IO) {
            runCatching { writableCalendars(sources(context),chosen) }.getOrDefault(emptyList())
        }
        selection = valid.singleOrNull()
        choices = valid
    }
    fun timePicker(value: LocalTime, set: (LocalTime)->Unit) {
        TimePickerDialog(context,{ _,h,m -> set(LocalTime.of(h,m)) },value.hour,value.minute,
            DateFormat.is24HourFormat(context)).show()
    }
    AlertDialog(
        onDismissRequest = { if(!saving) finish(null) },title = { Text("New event") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                val valid=choices
                if (valid == null) LinearProgressIndicator()
                else if (valid.isEmpty()) Text("None of the selected calendars allow adding events.")
                else {
                    Text(valid.size.toString()+" writable "+if(valid.size==1) "calendar" else "calendars",
                        style=MaterialTheme.typography.labelMedium)
                    Box {
                        OutlinedButton(onClick={menu=true},enabled=!saving,modifier=Modifier.fillMaxWidth()){
                            Text(selection?.label ?: "Choose calendar")
                        }
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                            valid.forEach { item ->
                                DropdownMenuItem(text={Text(item.label)},onClick={selection=item;menu=false})
                            }
                        }
                    }
                    OutlinedTextField(title,{title=it.take(180)},label={Text("Event title")},singleLine=true,
                        enabled=!saving,modifier=Modifier.fillMaxWidth())
                    OutlinedButton(onClick={
                        DatePickerDialog(context,{_,yr,mo,d -> day=LocalDate.of(yr,mo+1,d)},
                            day.year,day.monthValue-1,day.dayOfMonth).show()
                    },enabled=!saving,modifier=Modifier.fillMaxWidth()){
                        Text(day.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy")))
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("All day",Modifier.weight(1f))
                        Switch(checked=allDay,onCheckedChange={allDay=it},enabled=!saving)
                    }
                    if (!allDay) {
                        val fmt=DateTimeFormatter.ofPattern(if(DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a")
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            TextButton(onClick={timePicker(from){from=it}},enabled=!saving){Text("Start "+from.format(fmt))}
                            TextButton(onClick={timePicker(until){until=it}},enabled=!saving){Text("End "+until.format(fmt))}
                        }
                        if (draft.interval()==null) Text("Choose valid local times with the end later on the same day.",
                            color=MaterialTheme.colorScheme.error)
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Private · show as Busy",Modifier.weight(1f))
                        Switch(checked=privateEvent,onCheckedChange={privateEvent=it},enabled=!saving)
                    }
                    Text("Saves to the selected calendar. Anyone at this screen can add events.",
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(enabled=ready,onClick={
                val selected=selection
                if(ready && !saving && selected!=null) {
                    saving=true
                    scope.launch {
                        val result=withContext(Dispatchers.IO){saveEvent(context,chosen,selected.key,draft)}
                        finish(result)
                    }
                }
            }){Text(if(saving)"Saving…" else "Save")}
        },
        dismissButton={TextButton(onClick={finish(null)},enabled=!saving){Text("Cancel")}}
    )
}
