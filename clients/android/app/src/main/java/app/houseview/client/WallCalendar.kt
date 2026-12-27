package app.houseview.client

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract as Calendar
import android.provider.CalendarContract.Calendars as Calendars
import android.provider.CalendarContract.Events as Events
import android.provider.CalendarContract.Instances as Instances
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Date

private const val permission = Manifest.permission.READ_CALENDAR
private const val sourcesKey = "selected_google_calendars"
private val palette = listOf(0xffa8b9ff,0xffce9eff,0xff5bd6b2,0xffffcf91,0xffffa598,0xff94dafa).map {Color(it)}
internal data class Source(val id:Long,val key:String,val label:String,val syncing:Boolean,val details:Boolean,val writable:Boolean)
internal data class WallEvent(val title:String,val time:String,val start:Long,val color:Color,val end:Long=start,val allDay:Boolean=false,val eventId:Long=0L)
private data class Schedule(val sources:List<Source>, val days:Map<LocalDate,List<WallEvent>>,val checked:String)

// Only this module can read CalendarContract. There is no reference to a network client.
internal fun sources(ctx:Context):List<Source> {
    val columns=arrayOf(Calendars._ID,Calendars.CALENDAR_DISPLAY_NAME,Calendars.SYNC_EVENTS,
        Calendars.CALENDAR_ACCESS_LEVEL,Calendars.ACCOUNT_NAME,Calendars.NAME)
    return checkNotNull(ctx.contentResolver.query(Calendars.CONTENT_URI,columns,
        Calendars.ACCOUNT_TYPE+"=?",arrayOf("com.google"), null)).use { c ->
        buildList {
            while(c.moveToNext()) {
                val id=c.getLong(0)
                val key=MessageDigest.getInstance("SHA-256").digest(
                    listOf(id.toString(),c.getString(4),c.getString(5)).joinToString("\u0000").toByteArray()
                ).joinToString(""){"%02x".format(it)}
                add(Source(id,key,c.getString(1) ?: "Google calendar",c.getInt(2)==1,
                    c.getInt(3)>=Calendars.CAL_ACCESS_READ,
                    c.getInt(3)>=Calendars.CAL_ACCESS_CONTRIBUTOR))
            }
        }.sortedBy { it.label.lowercase() }
    }
}

internal fun sharedTitle(level:Int?,readable:Boolean,title:()->String?):String {
    if(!readable || (level!=Events.ACCESS_DEFAULT && level!=Events.ACCESS_PUBLIC))return "Busy"
    return title()?.trim()?.takeIf {it.isNotEmpty()}?:"Busy"
}

internal fun coveredDays(start:Long,end:Long,allDay:Boolean,zone:ZoneId,first:LocalDate):List<LocalDate> {
    val tz=if(allDay) ZoneOffset.UTC else zone
    fun day(ms:Long)=Instant.ofEpochMilli(ms).atZone(tz).toLocalDate()
    val from=maxOf(first,day(start))
    val until=minOf(first.plusDays(27),day(if(end>start)end-1 else start))
    if(until<from)return emptyList()
    return (0..(until.toEpochDay()-from.toEpochDay())).map {from.plusDays(it)}
}

private fun schedule(ctx:Context,chosen:Set<String>,first:LocalDate):Schedule {
    val all=sources(ctx)
    val ids=all.filter {it.key in chosen && it.syncing}.associateBy {it.id}
    val time=DateFormat.getTimeFormat(ctx)
    val result=mutableMapOf<LocalDate,MutableList<WallEvent>>()
    if(ids.isNotEmpty()) {
        val zone=ZoneId.systemDefault()
        val range=Instances.CONTENT_URI.buildUpon()
        // Pad both sides to cover all-day UTC dates and local DST boundaries.
        for(offset in listOf(-1L,29L))ContentUris.appendId(range,first.plusDays(offset).atStartOfDay(zone).toInstant().toEpochMilli())
        val columns=arrayOf(Instances.CALENDAR_ID,Instances.BEGIN,Instances.END,Instances.ALL_DAY,
            Instances.ACCESS_LEVEL,Instances.STATUS,Instances.SELF_ATTENDEE_STATUS,Instances.TITLE,Instances.EVENT_ID)
        val where=Instances.CALENDAR_ID+" IN ("+List(ids.size){"?"}.joinToString(",")+")"
        val args=ids.keys.map {it.toString()}.toTypedArray()
        checkNotNull(ctx.contentResolver.query(range.build(),columns,where,args,Instances.BEGIN+" ASC")).use {c->
            while(c.moveToNext()){
                val source=ids[c.getLong(0)]?:continue
                if(c.getInt(5)==Events.STATUS_CANCELED || c.getInt(6)==Calendar.Attendees.ATTENDEE_STATUS_DECLINED)continue
                val begin=c.getLong(1)
                val end=c.getLong(2)
                val day=c.getInt(3)==1
                val title=sharedTitle(if(c.isNull(4))null else c.getInt(4),source.details){c.getString(7)}
                val tint=palette[chosen.sorted().indexOf(source.key)%palette.size]
                for(date in coveredDays(begin,end,day,zone,first)){
                    val startOf=date.atStartOfDay(zone).toInstant().toEpochMilli()
                    val endOf=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val whenText=when {
                        day || (begin<=startOf && end>=endOf)->"All day"
                        begin<startOf->"Until "+time.format(Date(end))
                        end>endOf->"From "+time.format(Date(begin))
                        end<=begin->time.format(Date(begin))
                        else->time.format(Date(begin))+" – "+time.format(Date(end))
                    }
                    result.getOrPut(date){mutableListOf()}.add(WallEvent(title,whenText,if(day)Long.MIN_VALUE else begin,tint,end,day,c.getLong(8)))
                }
            }
        }
    }
    return Schedule(all,result.mapValues {it.value.sortedBy(WallEvent::start)},time.format(Date()))
}

@Composable internal fun WallCalendar(modifier:Modifier=Modifier, fit:Boolean=false,outlook:org.json.JSONObject?=null,
    showToday:Boolean=false,display:Display?=null,shown:()->Unit={}) {
    val days=outlook?.optJSONArray("days")
    val forecast=remember(days,ZoneId.systemDefault()) {
        List(days?.length()?:0){ days!!.getJSONObject(it) }.associateBy {
            Instant.ofEpochSecond(it.getLong("at")).atZone(ZoneId.systemDefault()).toLocalDate()
        }
    }
    val ctx=LocalContext.current
    val prefs=remember {ctx.getSharedPreferences("local_calendar",Context.MODE_PRIVATE)}
    fun allowed()=ctx.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED
    var permitted by remember {mutableStateOf(allowed())}
    var active by remember {mutableStateOf(false)}
    var chosen by remember {mutableStateOf(prefs.getStringSet(sourcesKey,emptySet()).orEmpty().toSet())}
    var picking by remember {mutableStateOf(false)}
    var denied by remember {mutableStateOf(false)}
    var data by remember {mutableStateOf<Schedule?>(null)}
    var failed by remember {mutableStateOf(false)}
    var version by remember {mutableIntStateOf(0)}
    var offset by remember {mutableLongStateOf(0)}
    val today=wallMinute().toInstant().atZone(ZoneId.systemDefault()).toLocalDate()
    val first=today.plusDays(offset)
    var focus by remember(first) {mutableStateOf<LocalDate?>(null)}
    LaunchedEffect(showToday,active) {
        if(showToday && active) {
            if(permitted && chosen.isNotEmpty())focus=today
            shown()
        }
    }
    var eventDay by remember { mutableStateOf<LocalDate?>(null) }
    var permissionDay by remember { mutableStateOf<LocalDate?>(null) }
    var message by remember { mutableStateOf("") }
    val writeRequest = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) eventDay=permissionDay
        else message="To add events, allow calendar access in Android settings."
        permissionDay=null
    }
    fun addEvent(day:LocalDate) {
        focus=null
        message=""
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR)==PackageManager.PERMISSION_GRANTED) {
            eventDay=day
        } else {
            permissionDay=day
            writeRequest.launch(Manifest.permission.WRITE_CALENDAR)
        }
    }
    LaunchedEffect(message) {
        if(message.isNotEmpty()) { delay(6000); message="" }
    }
    val request=rememberLauncherForActivityResult(RequestPermission()){ok->
        permitted=ok;denied=!ok;picking=ok
    }
    LifecycleResumeEffect(Unit){
        permitted=allowed()
        active=true
        onPauseOrDispose {active=false;data=null;focus=null}
    }
    if(active && permitted){
        DisposableEffect(ctx) {
            val observer=object:ContentObserver(Handler(Looper.getMainLooper())){
                override fun onChange(selfChange:Boolean){ version++ }
            }
            val registered=runCatching{ctx.contentResolver.registerContentObserver(Calendar.CONTENT_URI,true,observer)}.isSuccess
            onDispose {if(registered)ctx.contentResolver.unregisterContentObserver(observer)}
        }
        LaunchedEffect(version,chosen,first){
            delay(300)
            while(true){
                val fresh=withContext(Dispatchers.IO){runCatching{schedule(ctx,chosen,first)}.getOrNull()}
                if(!allowed()) { permitted=false;data=null;break }
                data=fresh
                failed=fresh==null
                delay(15*60*1000L)
            }
        }
    }
    val view=data
    val showingGrid=permitted && view!=null && !picking && chosen.isNotEmpty() && view.sources.any {it.syncing}
    Surface(modifier=modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),border=BorderStroke(1.dp,Hairline),color=if(fit) Deep.copy(.59f) else Deep) {
        val scroll = if(fit && !showingGrid) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.fillMaxWidth().then(scroll).padding(if(fit) 8.dp else 12.dp),
            verticalArrangement=Arrangement.spacedBy(if(fit) 4.dp else 10.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Four weeks",style=MaterialTheme.typography.titleLarge,color=Frost)
                    if(fit && showingGrid) {
                        val fmt=DateTimeFormatter.ofPattern("MMM d")
                        Text(first.format(fmt)+" – "+first.plusDays(27).format(fmt),style=MaterialTheme.typography.bodyMedium,color=Muted)
                    } else if(view!=null)Text(view.sources.size.toString()+" Google calendars · "+view.sources.count{it.syncing}+" syncing",
                        color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                }
                if(showingGrid) {
                    Button(onClick={addEvent(first)},shape=RoundedCornerShape(10.dp),colors=ButtonDefaults.buttonColors(containerColor=Cobalt,contentColor=Color.White),contentPadding=PaddingValues(horizontal=12.dp)){Text("+ Event")}
                }
                if(fit && showingGrid) {
                    TextButton(onClick={offset-=28;data=null}){Text("‹",fontSize=28.sp)}
                    TextButton(onClick={offset=0;version++}){Text("Today")}
                    TextButton(onClick={offset+=28;data=null}){Text("›",fontSize=28.sp)}
                    TextButton(onClick={version++}){
                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            Text("Refresh")
                            Text(view.checked,style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if(permitted && view!=null && chosen.isNotEmpty())TextButton(onClick={picking=true}){
                    Column(horizontalAlignment=Alignment.CenterHorizontally){
                        Text("Calendars")
                        if(fit)Text(chosen.size.toString()+" selected",style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if(message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.primary)
            if(!permitted){
                Text(if(denied)"Calendar access is off. Allow Calendar for House View in Android app permissions."
                     else "Choose Google calendars on this screen. Private events show as Busy.")
                Button(onClick={request.launch(permission)}) {Text("Connect Google Calendar")}
            }else if(failed) {
                Text("Calendar unavailable. Check Android calendar access and sync.")
                OutlinedButton(onClick={version++}){Text("Retry")}
            }else if(view==null){
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }else if(view.sources.none {it.syncing}){
                Text("No Google calendars are syncing on this tablet. Check Google Calendar sync, then refresh.")
                TextButton(onClick={version++}){Text("Refresh")}
            }else if(picking || chosen.isEmpty()){
                var draft by remember(view.sources){mutableStateOf(chosen.intersect(view.sources.filter{it.syncing}.map {it.key}.toSet()))}
                Text("Choose up to six. Anyone using this display can see the selected titles and times.")
                view.sources.forEach {src->
                    val selected=src.key in draft
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Checkbox(checked=selected,onCheckedChange={draft=if(it)draft+src.key else draft-src.key},
                            enabled=src.syncing && (selected||draft.size<6))
                        Text(src.label+if(src.syncing)"" else " · Sync off")
                    }
                }
                Row {
                    Button(onClick={
                        prefs.edit().putStringSet(sourcesKey,draft).apply()
                        data=null;chosen=draft;picking=false;version++
                    },enabled=draft.isNotEmpty() || chosen.isNotEmpty()){Text(if(draft.isEmpty())"Clear selection" else "Show "+draft.size+" calendars")}
                    if(chosen.isNotEmpty()) TextButton(onClick={picking=false}){Text("Cancel")}
                }
            }else{
                val count=view.sources.count {it.syncing && it.key in chosen}
                if(count<chosen.size)Text("Only "+count+" of "+chosen.size+" selected calendars are syncing.")
                if(!fit) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    val fmt=DateTimeFormatter.ofPattern("MMM d")
                    Text(first.format(fmt)+" – "+first.plusDays(27).format(fmt),Modifier.weight(1f),fontWeight=FontWeight.Medium)
                    TextButton(onClick={offset-=28;data=null}){Text("‹")}
                    TextButton(onClick={offset=0;version++}){Text("Today")}
                    TextButton(onClick={offset+=28;data=null}){Text("›")}
                }
                if(fit && first==today && display!=null) WallBriefing(display,view.days,forecast) { focus=it }
                CalendarGrid(first,today,view.days,if(fit)Modifier.weight(1f) else Modifier,glass=fit){focus=it}
                if(!fit) TextButton(onClick={version++}){Text("Refresh  ·  Last read "+view.checked)}
                focus?.let { date ->
                    AlertDialog(onDismissRequest={focus=null},
                        title={Text(date.format(DateTimeFormatter.ofPattern("EEEE, MMM d")))},
                        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            val list=view.days[date].orEmpty()
                            DayPlan(date,list,forecast[date],outlook?.optString("battery").orEmpty(),
                                outlook?.optString("charging").orEmpty(),outlook?.optInt("seconds",-1)?:-1)
                            if(display!=null) {
                                display.familyPlan.items.filter { it.kind!="Grocery" && it.occurs(date) && !it.completed(date) }.forEach {
                                    Text(it.line(date),color=Ice)
                                }
                                OutlinedButton(onClick={focus=null;display.board();display.planDate=date}) {Text("Add family note or meal")}
                            }
                            if(list.isEmpty())Text("No events")
                            list.forEach {entry->
                                Column {Text(entry.time,color=entry.color);Text(entry.title,style=MaterialTheme.typography.titleMedium)}
                            }
                        }},confirmButton={TextButton(onClick={focus=null}){Text("Done")}},
                        dismissButton={Button(onClick={addEvent(date)}){Text("+ Event")}})
                }
            }
        }
    }
    if(permitted && active) eventDay?.let { day ->
        AddEvent(day,chosen) { result ->
            eventDay=null
            if(result!=null) {
                message=result
                version++
            }
        }
    }

}

@Composable internal fun CalendarGrid(
    first:LocalDate, today:LocalDate, events:Map<LocalDate,List<WallEvent>>,
    modifier:Modifier=Modifier, glass:Boolean=false, select:(LocalDate)->Unit
) {
    val fmt=DateTimeFormatter.ofPattern("EEE")
    Column(modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            repeat(7){d->Text(first.plusDays(d.toLong()).format(fmt),Modifier.weight(1f),
                color=Muted,style=MaterialTheme.typography.labelMedium,
                textAlign=TextAlign.Center,maxLines=1)}
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val rowHeight=if(constraints.hasBoundedHeight) (maxHeight-12.dp)/4 else 150.dp
            val scale=LocalDensity.current.fontScale
            val capacity=(((rowHeight.value-10f)/scale-22f)/31f).toInt().coerceIn(0,3)
            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                repeat(4){week->
                    Row(Modifier.fillMaxWidth().height(rowHeight),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        repeat(7){index->
                            val date=first.plusDays((week*7+index).toLong())
                            val list=events[date].orEmpty()
                            val current=date==today
                            val overlap=remember(list){collisionIndices(list).isNotEmpty()}
                            val fill=if(current) Selected.copy(if(glass) .92f else 1f) else Ink.copy(if(glass) .69f else 1f)
                            Column(Modifier.weight(1f).fillMaxHeight().catchWeather(Ledge.Date).clip(RoundedCornerShape(10.dp))
                                .background(fill).then(if(current) Modifier.border(1.dp,Ice,RoundedCornerShape(10.dp)) else Modifier).clickable{select(date)}.padding(5.dp)) {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    Text(if(date.dayOfMonth==1)date.format(DateTimeFormatter.ofPattern("MMM d")) else date.dayOfMonth.toString(),
                                        modifier=Modifier.weight(1f),fontWeight=FontWeight.SemiBold,maxLines=1,
                                        color=if(current) Color(0xFFD6DEFF) else Frost,fontSize=16.sp,lineHeight=20.sp)
                                    if(overlap)Text("!",fontWeight=FontWeight.Bold,color=Warning)
                                    if(list.size>capacity)Text("+"+(list.size-capacity),fontSize=12.sp,lineHeight=15.sp,
                                        color=MaterialTheme.colorScheme.primary,maxLines=1)
                                }
                                list.take(capacity).forEach {entry->
                                    Spacer(Modifier.height(2.dp))
                                    Text(entry.title,color=entry.color,fontSize=13.sp,lineHeight=15.sp,
                                        fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    Text(entry.time.substringBefore(" – "),fontSize=11.sp,lineHeight=13.sp,
                                        color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
