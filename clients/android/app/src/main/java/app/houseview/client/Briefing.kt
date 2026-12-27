package app.houseview.client

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.*
import java.util.Date
import org.json.JSONObject

internal data class Agenda(val date:LocalDate,val event:WallEvent?,val leave:Long?,val overlap:Boolean)
internal fun agenda(now:ZonedDateTime,days:Map<LocalDate,List<WallEvent>>,pin:Long,minutes:Int,eventId:Long=0L):Agenda {
    val today=now.toLocalDate()
    val tomorrow=today.plusDays(1)
    val ms=now.toInstant().toEpochMilli()
    fun starts(date:LocalDate)=days[date].orEmpty().filter {
        !it.allDay && it.start>ms && Instant.ofEpochMilli(it.start).atZone(now.zone).toLocalDate()==date
    }.sortedBy { it.start }
    val pending=starts(today)
    val later=starts(tomorrow)
    val reminder=(pending+later).singleOrNull { it.start==pin && it.eventId==eventId && minutes in 1..1440 }
    val leave=reminder?.let { leaveTime(it,minutes) }
    val due=leave!=null && leave<=ms+20*60000L
    val next=if(due) reminder else pending.firstOrNull() ?: later.firstOrNull()?.takeIf { now.hour>=17 }
    val date=next?.let { Instant.ofEpochMilli(it.start).atZone(now.zone).toLocalDate() }
        ?: if(now.hour>=17) tomorrow else today
    val list=days[date].orEmpty()
    return Agenda(date,next,leave?.takeIf { next==reminder },next!=null && list.indexOf(next) in collisionIndices(list))
}

internal fun departurePrefs(context:Context)=context.getSharedPreferences("wall_departure",Context.MODE_PRIVATE)

@Composable internal fun PinDeparture(event:WallEvent,buffer:Int) {
    val prefs=departurePrefs(LocalContext.current)
    var pinned by remember(event) { mutableLongStateOf(prefs.getLong("at",0)) }
    var id by remember(event) { mutableLongStateOf(prefs.getLong("id",-1)) }
    var saved by remember(event) { mutableIntStateOf(prefs.getInt("minutes",0)) }
    val active=event.start==pinned && id==event.eventId
    if(event.start>System.currentTimeMillis() && (buffer>0 || active)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            if(buffer>0 && (!active || saved!=buffer)) TextButton(onClick={
                prefs.edit().putLong("id",event.eventId).putLong("at",event.start).putInt("minutes",buffer).apply()
                id=event.eventId
                pinned=event.start
                saved=buffer
            }) {Text(if(pinned>System.currentTimeMillis()) "Replace wall reminder" else "Pin departure to wall")}
            if(active) TextButton(onClick={prefs.edit().clear().apply();pinned=0}) { Text("Remove reminder") }
        }
    }
}

internal fun forecastLine(row:JSONObject?):String? {
    if(row==null) return null
    val text=row.optString("condition").trim()
    if(text.lowercase() in setOf("","unknown","unavailable","null")) return null
    val temp=row.optString("temp").takeIf { it.any(Char::isDigit) }
    return listOfNotNull(when(text.lowercase()) {
        "partlycloudy" -> "Partly cloudy"
        "rainy","pouring","lightning rainy" -> "Rain expected · bring an umbrella"
        "snowy rainy" -> "Wintry mix"
        else -> text
    },temp).joinToString(" · ")
}

@Composable internal fun WallBriefing(
    d:Display,days:Map<LocalDate,List<WallEvent>>,forecast:Map<LocalDate,JSONObject>,open:(LocalDate)->Unit
) {
    val context=LocalContext.current
    val now=wallMinute().toInstant().atZone(ZoneId.systemDefault())
    val today=now.toLocalDate()
    val prefs=departurePrefs(context)
    val a=agenda(now,days,prefs.getLong("at",0),prefs.getInt("minutes",0),prefs.getLong("id",-1))
    val date=a.date
    val event=a.event
    fun time(ms:Long)=DateFormat.getTimeFormat(context).format(Date(ms))
    val label=if(date==today) "Today" else "Tomorrow"
    val lines=mutableListOf<String>()
    a.leave?.let { t ->
        val diff=t-now.toInstant().toEpochMilli()
        val prefix=if(Instant.ofEpochMilli(t).atZone(now.zone).toLocalDate()>today) "tomorrow " else ""
        lines+=when {
            diff<=0 -> "Departure time reached · "+time(t)
            diff<=1200000 -> "Leave in "+((diff+59999)/60000)+" min · "+time(t)
            else -> "Leave by "+prefix+time(t)
        }
    }
    if(event!=null) lines+=time(event.start)+" · "+event.title+(if(a.overlap) " · Overlap" else "")
    val forecastText=forecastLine(forecast[date])
    if(forecastText!=null) lines+=forecastText
    val outlook=d.outlook
    val level=outlook?.optDouble("battery")?.takeIf { it in 0.0..100.0 }
    if(level!=null && (outlook.optInt("seconds",-1) in 0..1499)) lines+="EV "+level.toInt()+"%"
    val plan=d.familyPlan.items
    val due=plan.filter { it.kind!="Grocery" && it.occurs(date) && !it.completed(date) }
    val countdown=plan.filter { it.kind=="Countdown" && it.start.isAfter(date) }.minByOrNull { it.start }
    val family=due.sortedBy { if(it.kind=="Dinner" && now.hour>=14) 0 else 1 }.map { it.line(date) }
    lines.addAll(if(event!=null) minOf(lines.size,if(a.leave==null)1 else 2) else 0,family)
    countdown?.let { lines+=it.line(date) }
    val shopping=plan.count { it.kind=="Grocery" && it.done==null }
    if(shopping>0) lines+="Shopping list · $shopping"
    val count=d.pins.size
    if(count>0) lines+=if(count==1) "1 family note" else "$count family notes"
    if(date==today && now.hour>=17) {
        days[today.plusDays(1)]?.filter { !it.allDay && it.start>=today.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli() }
            ?.minByOrNull { it.start }?.let { lines+="Tomorrow · "+time(it.start)+" · "+it.title }
    }
    val insight=d.model?.insights?.firstOrNull { it.isNotBlank() }
    if(insight!=null) lines+=insight
    if(lines.isEmpty())return
    var expanded by remember { mutableStateOf(false) }
    val key="$date/${event?.eventId}/${event?.start}/${a.leave}/${now.hour/6}"
    var hidden by remember(key) { mutableStateOf(false) }
    if(hidden)return
    Row(Modifier.fillMaxWidth().background(Selected.copy(.79f),RoundedCornerShape(11.dp))
        .clickable { expanded=true }.padding(horizontal=12.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(label,color=Ice,fontWeight=FontWeight.SemiBold,fontSize=15.sp)
        Text(lines.joinToString("   ·   "),Modifier.weight(1f),color=Frost,maxLines=1,
            overflow=TextOverflow.Ellipsis,fontSize=15.sp)
        Text("›",color=Ice,fontSize=21.sp)
    }
    if(expanded)AlertDialog(onDismissRequest={expanded=false},title={Text("$label at a glance")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            lines.forEach { Text(it,style=MaterialTheme.typography.titleMedium) }
            if(family.isNotEmpty() || shopping>0 || countdown!=null) TextButton(onClick={
                expanded=false;d.board();d.planDate=date
            }){Text("Family planner")}
            if(a.leave!=null) Text("Uses your travel buffer. Traffic is not included.",color=Muted)
            if(a.leave!=null && a.leave<=now.toInstant().toEpochMilli()+1200000) {
                Button(onClick={expanded=false;d.board(checkDoor=true)}){Text("Leaving Check")}
            }
        }},confirmButton={Button(onClick={ expanded=false;open(date) }){Text("Day plan")}},
        dismissButton={TextButton(onClick={expanded=false;hidden=true}){Text("Dismiss")}})
}
