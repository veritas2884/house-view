package app.houseview.client

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

private val sections=listOf("Now playing","System","Containers","Storage","Virtual machines","Downloads","History","Upkeep")
private val panelShape=RoundedCornerShape(19.dp)
private val violet=Color(0xffc299ff)
private fun JSONObject.obj(k:String)=optJSONObject(k) ?: JSONObject()
private fun JSONObject.rows(k:String="list"):List<JSONObject> {
    val a=optJSONArray(k) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
private fun JSONObject.samples(k:String):List<Double> {
    val a=optJSONArray(k) ?: return emptyList()
    return List(a.length()){ a.optDouble(it) }
}
private fun JSONObject.s(k:String,otherwise:String="—")=if(isNull(k)) otherwise else optString(k).ifBlank{otherwise}
private fun Double.fmt(unit:String="",digits:Int=0)=if(isFinite())
    String.format(Locale.US,"%."+digits+"f",this)+unit else "—"
private fun JSONObject.n(k:String,unit:String="",digits:Int=0)=optDouble(k).fmt(unit,digits)
private fun JSONObject.bytes(k:String):String {
    var v=optDouble(k)
    var i=0
    while(v>=1024 && i<5){v/=1024;i++}
    return v.fmt(" "+listOf("B","KiB","MiB","GiB","TiB","PiB")[i],1)
}
private fun JSONObject.rate(k:String)=(optDouble(k)*8e-6).fmt(" Mbps",1)
private fun JSONObject.time(k:String="ts")=optLong(k).takeIf { it in 1..4102444800L }?.let {
    Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d · h:mm a"))
} ?: "—"
private fun JSONObject.flag(k:String,yes:String,no:String)=when(opt(k)) { true->yes; false->no; else->"—" }
private fun JSONObject.duration(k:String,scale:Long=1):String {
    if(isNull(k)) return "—"
    val sec=optLong(k)/scale
    return if(sec>=3600) "${sec/3600}h ${sec/60%60}m" else "${sec/60}m"
}
internal fun boardCurrent(data:JSONObject?,now:Long)=data!=null && now-data.optLong("ts") in -5L..15L

private class Posters(val fetch:suspend (String)->ByteArray) {
    private val images=object:LruCache<String,Bitmap>(5*1024*1024) {
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val slots=Semaphore(2)
    suspend fun get(key:String):Bitmap? {
        if(!Regex("[0-9a-f]{16}\\.jpg").matches(key))return null
        return images.get(key) ?: slots.withPermit {
            currentCoroutineContext().ensureActive()
            val bytes=fetch("board/art/"+key)
            withContext(Dispatchers.Default) { decodeFrame(bytes,280) }.also { images.put(key,it) }
        }
    }
}

@Composable internal fun ServerBoard(d:Display,model:HomeSnapshot,fetch:suspend (String)->ByteArray=d::serverData) {
    var section by remember { mutableIntStateOf(0) }
    var sample by remember { mutableStateOf<JSONObject?>(null) }
    var history by remember { mutableStateOf<JSONObject?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
    val posters=remember(failed) { Posters(fetch) }
    val label=model.tiles.find { it.id=="system" }?.label.orEmpty()
    suspend fun read(route:String):JSONObject?=try {
        val data=fetch(route)
        withContext(Dispatchers.Default){JSONObject(String(data))}
    } catch(e:CancellationException){throw e} catch(_:Exception){null}
    LaunchedEffect(retry) {
        while(isActive) {
            val next=read("board")
            failed=next==null
            sample=next
            delay(if(failed) 6000 else 2200)
        }
    }
    LaunchedEffect(Unit) {
        while(isActive) { now=Instant.now().epochSecond;delay(2000) }
    }
    if(section==1 && sample!=null) LaunchedEffect(retry) {
        while(isActive) {
            history=read("board/history")
            delay(10000)
        }
    }
    val live=!failed && boardCurrent(sample,now)
    val json=sample
    val issues=remember(json){json?.let { serverIssues(it) }.orEmpty()}
    var expanded by remember { mutableStateOf(false) }
    val cpu=json?.obj("cpu") ?: JSONObject()
    val plex=json?.obj("plex") ?: JSONObject()
    val net=json?.obj("net") ?: JSONObject()
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Selected,Ink),endY=620f))
        .safeDrawingPadding().padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(top=16.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) {
                Text("HOUSE VIEW   /   MEDIA SERVER",color=Ice,style=MaterialTheme.typography.labelMedium,letterSpacing=1.3.sp)
                Text(label,style=MaterialTheme.typography.headlineLarge,color=Frost)
            }
            Text(when {live->"●  Live";json!=null->"Last sample  "+json.time();failed->"Offline";else->"Connecting…"},
                color=if(live)Positive else Warning,style=MaterialTheme.typography.titleSmall)
            if(failed) TextButton(onClick={d.signal();retry++}) { Text("Retry") }
            FilledTonalButton(onClick={d.open("")}) { Text("Home") }
        }
        if(json!=null) {
            Row(Modifier.fillMaxWidth().background(Deep.copy(.9f),panelShape).border(1.dp,Hairline,panelShape)
                .padding(vertical=13.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                Meter("Streams",plex.s("count"),Ice)
                Meter("CPU",cpu.n("total","%"),Frost)
                Meter("Memory",json.obj("mem").n("pct","%"),Frost)
                Meter("Down",net.rate("rx_bps"),Positive)
                Meter("Up",net.rate("tx_bps"),violet)
            }
        }
        repeat(2) { row ->
            Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                repeat(4) { col ->
                    val index=row*4+col
                    Choice(sections[index],section==index,Modifier.weight(1f)) {section=index;d.signal()}
                }
            }
        }
        if(json==null) {
            Panel(if(failed)"Dashboard unavailable · retrying" else "Connecting to the dashboard") {
                if(!failed)LinearProgressIndicator(Modifier.fillMaxWidth())
                model.details("system").forEach { Text(it,color=Muted) }
            }
        } else key(section) {
            LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(12.dp),
                contentPadding=PaddingValues(top=6.dp,bottom=32.dp)) {
                item {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("0"+(section+1),color=Ice,style=MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.width(12.dp))
                        Text(if(section==5)"Downloads and requests" else sections[section],
                            style=MaterialTheme.typography.headlineSmall,color=Frost)
                    }
                }
                if(issues.isNotEmpty()) item {
                    val tint=if(issues.first().urgent) Warning else Color(0xffffd28b)
                    Surface(onClick={expanded=!expanded;d.signal()},color=tint.copy(.11f),shape=RoundedCornerShape(13.dp)) {
                        Row(Modifier.padding(horizontal=15.dp,vertical=13.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text("●   "+issues.size+" to review",color=tint,style=MaterialTheme.typography.titleSmall)
                            Text(issues.first().message,Modifier.weight(1f).padding(horizontal=16.dp),maxLines=1,
                                overflow=TextOverflow.Ellipsis,color=Frost,style=MaterialTheme.typography.bodyMedium)
                            Text(if(expanded)"Close" else "Review",color=Ice,style=MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if(expanded) items(issues) { issue ->
                    Text("●   "+issue.message,Modifier.padding(horizontal=15.dp),color=if(issue.urgent)Warning else Frost)
                }
                when(section) {
                    0 -> playback(json,posters)
                    1 -> item { SystemPanel(json,history) }
                    2 -> item { Containers(json.obj("containers")) }
                    3 -> storage(json)
                    4 -> {
                        val machines=json.obj("vms").rows()
                        if(machines.isEmpty()) item { Empty("No virtual machines reported") }
                        items(machines) { m ->
                            Panel(m.s("name"),m.s("state")) {
                                Line(m.n("vcpus")+" vCPU",m.n("cpu","%",1)+" CPU")
                                Line("Memory",m.bytes("mem")+" / "+m.bytes("mem_max"))
                                Line("Network","↓ "+m.rate("rx_bps")+"   ↑ "+m.rate("tx_bps"))
                            }
                        }
                    }
                    5 -> downloads(json)
                    6 -> historyPanels(json.obj("tautulli"),posters)
                    7 -> upkeep(json,model.details("system"))
                }
            }
        }
    }
}

@Composable private fun Choice(label:String,selected:Boolean,modifier:Modifier=Modifier,act:()->Unit) {
    Surface(onClick=act,modifier=modifier.heightIn(min=48.dp),color=if(selected)Cobalt else Raised,
        shape=RoundedCornerShape(13.dp)) {
        Box(Modifier.padding(8.dp),contentAlignment=Alignment.Center) {
            Text(label,style=MaterialTheme.typography.labelLarge,color=if(selected)Color.White else Frost,maxLines=1,
                overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable private fun Panel(title:String,tag:String="",body:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().background(Deep,panelShape).border(1.dp,Hairline,panelShape).padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(11.dp)) {
        if(title.isNotEmpty()) Row(verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,color=Frost)
            Text(tag,color=Ice,style=MaterialTheme.typography.titleSmall)
        }
        body()
    }
}

@Composable private fun Empty(text:String)=Panel(""){ Text(text,color=Muted) }
@Composable private fun Line(title:String,value:String,color:Color=Frost) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(title,Modifier.weight(1f),color=Muted,style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
        Text(value,Modifier.fillMaxWidth(.59f),color=color,style=MaterialTheme.typography.titleSmall,
            textAlign=androidx.compose.ui.text.style.TextAlign.End,maxLines=3,overflow=TextOverflow.Ellipsis)
    }
}
@Composable private fun Meter(label:String,value:String,tint:Color) {
    Column(horizontalAlignment=Alignment.CenterHorizontally) {
        Text(value,color=tint,style=MaterialTheme.typography.titleLarge)
        Text(label,color=Muted,style=MaterialTheme.typography.bodySmall)
    }
}
@Composable private fun Rail(level:Double,tint:Color=Ice) {
    if(!level.isFinite())return
    val progress by animateFloatAsState(level.toFloat().coerceIn(0f,1f),label="Progress")
    LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth().height(6.dp),color=tint,trackColor=Hairline)
}
@Composable private fun Poster(row:JSONObject,posters:Posters,modifier:Modifier) {
    val key=row.s("art","")
    val photo by produceState<Bitmap?>(null,key) {
        value=null
        try { value=posters.get(key) } catch(e:CancellationException){throw e} catch(_:Exception){value=null}
    }
    Box(modifier.clip(RoundedCornerShape(11.dp)).background(Brush.linearGradient(listOf(Selected,Raised))),
        contentAlignment=Alignment.Center) {
        val art=photo
        if(art!=null) Image(art.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Text(row.s("title").take(1),style=MaterialTheme.typography.headlineLarge,color=Ice)
    }
}
private fun LazyListScope.playback(data:JSONObject,posters:Posters) {
    val p=data.obj("plex")
    val streams=p.rows("streams")
    item {
        Row(Modifier.fillMaxWidth().padding(4.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(p.s("direct")+" direct    ·    "+p.s("transcodes")+" transcoding",color=Muted)
            Text((p.optDouble("kbps")/1000).fmt(" Mbps",1)+"  ·  "+
                (p.optDouble("wan_kbps")/1000).fmt(" Mbps WAN",1),color=Ice)
        }
    }
    if(streams.isEmpty()) item { Empty(if(p.optBoolean("ok"))"Nothing playing right now" else "Playback unavailable") }
    items(streams) { r ->
        Panel("") {
            Row(horizontalArrangement=Arrangement.spacedBy(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Poster(r,posters,Modifier.size(108.dp,158.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(r.s("user"),Modifier.weight(1f),color=Ice,style=MaterialTheme.typography.titleMedium)
                        Text(r.s("state").uppercase(),color=if(r.s("state")=="playing") Positive else Warning,
                            style=MaterialTheme.typography.labelMedium,letterSpacing=1.sp)
                    }
                    Text(r.s("title"),style=MaterialTheme.typography.titleLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
                    if(r.s("sub","").isNotEmpty()) Text(r.s("sub"),color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(listOf("platform","where","resolution","decision").mapNotNull { r.s(it,"").ifEmpty{null} }
                        .joinToString("  ·  ")+if(r.optBoolean("hw"))"  ·  HW" else "",color=Muted,style=MaterialTheme.typography.bodyMedium)
                    Rail(r.optDouble("progress"),Positive)
                    Line(r.duration("offset_ms",1000)+" / "+r.duration("duration_ms",1000),
                        listOf(r.s("vcodec",""),r.s("acodec",""),(r.optDouble("kbps")/1000).fmt(" Mbps",1))
                            .filter { it.isNotEmpty() }.joinToString("  ·  "))
                }
            }
        }
    }
    val libraries=data.obj("libraries")
    item {
        Panel("Libraries",libraries.s("users")+" users") {
            libraries.rows().forEach { Line(it.s("name"),it.s("count")+"  ·  "+it.s("type")) }
        }
    }
    item { Shelf("Recently added",data.obj("tautulli").rows("recently_added"),posters) }
}

@Composable private fun Gauge(title:String,value:Double,unit:String,max:Double,tint:Color) {
    val level by animateFloatAsState(if(value.isFinite()) (value/max).coerceIn(0.0,1.0).toFloat() else 0f,label=title)
    Box(Modifier.size(118.dp),contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(6.dp)) {
            val pen=Stroke(9.dp.toPx(),cap=StrokeCap.Round)
            drawArc(Hairline,135f,270f,false,style=pen)
            drawArc(if(level>.9f && unit!=" W") Warning else tint,135f,270f*level,false,style=pen)
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            Text(value.fmt(unit),style=MaterialTheme.typography.titleLarge)
            Text(title,color=Muted,style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun Plot(samples:List<Double>,color:Color,bars:Boolean=false) {
    val high=samples.filter { it.isFinite() }.maxOrNull()
    if(high==null) { Text("No samples available",color=Muted);return }
    Canvas(Modifier.fillMaxWidth().height(if(bars)100.dp else 155.dp)) {
        val w=size.width
        val h=size.height
        repeat(5) { drawLine(Hairline,Offset(0f,h*it/4),Offset(w,h*it/4),1.dp.toPx()) }
        var pen=false
        val trace=Path()
        val dx=w/(if(bars)samples.size else maxOf(1,samples.lastIndex))
        samples.forEachIndexed { i,v ->
            if(!v.isFinite()){ pen=false;return@forEachIndexed }
            val y=h*(1-(v/maxOf(high,1.0)).coerceIn(0.0,1.0)).toFloat()
            val x=dx*i
            if(bars) drawRoundRect(color,Offset(x,y),Size(dx*.76f,h-y),CornerRadius(3.dp.toPx()))
            else if(!pen){ trace.moveTo(x,y);pen=true }
            else trace.lineTo(x,y)
        }
        if(!bars)drawPath(trace,color,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
    }
}

@Composable private fun SystemPanel(data:JSONObject,history:JSONObject?) {
    val c=data.obj("cpu")
    val m=data.obj("mem")
    val host=data.obj("host")
    val net=data.obj("net")
    val server=data.obj("plex_server")
    var day by remember { mutableStateOf(false) }
    var metric by remember { mutableIntStateOf(0) }
    val names=listOf("CPU","RAM","Down","Up","Temp","Power","Streams")
    val k=listOf("cpu","mem","rx","tx","temp","watts","streams")[metric]
    val unit=listOf("%","%"," Mbps"," Mbps","°C"," W","")[metric]
    val window=remember(history,day) { history?.obj(if(day)"slow" else "fast") }
    val series=remember(window,metric){window?.samples(k).orEmpty().map { if(metric in 2..3)it*8e-6 else it }}
    val values=series.filter { it.isFinite() }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Panel("Resources",c.n("mhz"," MHz")) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                Gauge("CPU",c.optDouble("total"),"%",100.0,Ice)
                Gauge("Memory",m.optDouble("pct"),"%",100.0,violet)
                Gauge("CPU temp",c.optDouble("temp_c"),"°C",100.0,Positive)
                Gauge("Power",c.optDouble("watts")," W",250.0,Ice)
            }
            Line("Memory",m.bytes("used")+" / "+m.bytes("total"))
            Line("Load · 1 / 5 / 15 min",c.samples("load").joinToString("   /   "){it.fmt("",2)})
            Line("Traffic","↓ "+net.bytes("rx_total")+"   ↑ "+net.bytes("tx_total"))
        }
        Panel("Trends",if(window==null)"Awaiting samples" else if(day)"1 min intervals" else "2 sec intervals") {
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                names.forEachIndexed { i,name -> Choice(name,i==metric,Modifier.weight(1f)){ metric=i } }
            }
            Plot(series,Ice)
            Line("Average   "+values.average().fmt(unit,1),"Peak   "+(values.maxOrNull() ?: Double.NaN).fmt(unit,1))
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Choice("10 minutes",!day,Modifier.weight(1f)){day=false}
                Choice("24 hours",day,Modifier.weight(1f)){day=true}
            }
        }
        Panel("Processor",host.n("threads"," threads")) {
            Text(host.s("cpu_model"),color=Muted)
            val cores=c.samples("cores")
            if(cores.isNotEmpty())Plot(cores,Positive,true)
            Line("CPU / I/O / memory pressure",listOf("psi_cpu","psi_io","psi_memory").joinToString("  /  "){c.n(it,"%",1)})
        }
        Panel("Host",host.s("os")+" "+host.s("os_version")) {
            Line("Kernel",host.s("kernel"))
            Line("Booted",host.time("boot_ts"))
            Line("Plex",server.s("version"))
            Line("Remote access",server.s("remote"))
            Line("Plex sign-in",server.s("signin"))
        }
    }
}

@Composable private fun Containers(c:JSONObject) {
    var order by remember { mutableIntStateOf(0) }
    val rows=when(order) {
        1->c.rows().sortedByDescending {it.optDouble("cpu",-1.0)}
        2->c.rows().sortedByDescending {it.optDouble("mem",-1.0)}
        else->c.rows().sortedBy {it.s("name").lowercase()}
    }.sortedByDescending {it.optString("flag").lowercase() in listOf("down","sick")}
    Panel(c.s("running")+" / "+c.s("total")+" running",c.s("trouble")+" flagged") {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("Name","CPU","Memory").forEachIndexed { i,name -> Choice(name,i==order,Modifier.weight(1f)){order=i} }
        }
        rows.forEach { r ->
            val tint=when(r.optString("flag").lowercase()) {
                "sick","down"->Warning
                "starting","held"->Color(0xffffd28b)
                "ok"->Positive
                else->Muted
            }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.s("name"),style=MaterialTheme.typography.titleMedium)
                    Text(listOf(containerNote(r),r.s("health",""),r.n("restarts"," restarts")).distinctBy{it.lowercase()}.filter{it.isNotBlank()}
                        .joinToString("  ·  "),color=tint,style=MaterialTheme.typography.bodySmall)
                }
                Text(r.n("cpu","%",1),Modifier.width(90.dp),color=Ice)
                Text(r.bytes("mem"),Modifier.width(110.dp))
            }
            HorizontalDivider(color=Hairline)
        }
    }
}

private fun LazyListScope.storage(data:JSONObject) {
    val disks=data.obj("disks").rows()
    item {
        Panel("Volumes",data.obj("stream_mount").flag("up","Stream mount up","Check stream mount")) {
            disks.forEach { r ->
                val used=r.optDouble("pct")
                Line(r.s("label"),r.bytes("free")+" free   ·   "+used.fmt("%",1))
                Rail(used/100,if(used>=90)Warning else Ice)
                Line(r.flag("mounted","Mounted","Offline"),r.bytes("used")+" / "+r.bytes("total"))
                HorizontalDivider(color=Hairline)
            }
        }
    }
    items(data.obj("nvme").rows()) { r ->
        Panel("NVMe",r.n("temp_c","°C")) {
            Text(r.s("model"),style=MaterialTheme.typography.titleMedium)
            if(r.optBoolean("suspect")) Text("Check NVMe health",color=Warning)
            Line("Wear   /   Spare",r.n("wear_pct","%")+"   /   "+r.n("spare_pct","%"))
            Rail(r.optDouble("wear_pct")/100,Positive)
            Line("Media errors",r.s("media_errors")+"    ·    Δ "+r.s("media_delta"),
                if(r.optBoolean("rising") || r.optBoolean("suspect")) Warning else Frost)
            Line("Critical warnings",r.s("critical_warning"))
            Line("Power-on time",r.n("power_on_hours"," h")+"   ·   "+r.n("power_cycles"," cycles"))
            Line("Unsafe shutdowns",r.s("unsafe_shutdowns"))
            Line("Read   /   Written",r.bytes("read_bytes")+"   /   "+r.bytes("written_bytes"))
        }
    }
}

private fun LazyListScope.downloads(data:JSONObject) {
    val requests=data.obj("seerr")
    val counts=requests.obj("counts")
    item {
        Panel("Requests",requests.obj("issues").n("open"," open issues")) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                for(k in listOf("total","pending","processing","available","declined")) Meter(k.replaceFirstChar{it.uppercase()},counts.s(k),Ice)
            }
        }
    }
    items(data.obj("arrs").rows()) { r ->
        Panel(r.s("label",r.s("name")),r.flag("ok","Online","Unavailable")) {
            Line(r.n("queue"," queued")+"   ·   "+r.n("active"," active"),r.n("health_warnings"," warnings")+"  ·  "+r.n("missing"," missing"))
            r.rows("items").forEach { i ->
                Text(i.s("title"),style=MaterialTheme.typography.titleMedium)
                Rail(i.optDouble("pct")/100,if(i.optBoolean("warn"))Warning else Positive)
                Line(i.s("status")+"   ·   "+i.s("quality"),i.n("pct","%",1)+"   ·   "+i.bytes("size")+"   ·   ETA "+i.duration("eta_s"))
            }
        }
    }
    item {
        Panel("Latest requests") {
            requests.rows("recent").forEach { r ->
                Line(r.s("title")+if(r.optBoolean("is4k"))"  ·  4K" else "",r.s("media",r.s("status"))+"   ·   "+r.time())
            }
        }
    }
}

@Composable private fun Shelf(label:String,rows:List<JSONObject>,posters:Posters) {
    if(rows.isEmpty())return
    Panel(label) {
        LazyRow(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            items(rows) { r ->
                Column(Modifier.width(126.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Poster(r,posters,Modifier.size(126.dp,182.dp))
                    Text(r.s("title"),maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
                    Text(if(r.has("plays")) r.n("plays"," plays") else r.s("library"),style=MaterialTheme.typography.bodySmall,color=Muted)
                }
            }
        }
    }
}

private fun LazyListScope.historyPanels(t:JSONObject,posters:Posters) {
    val days=t.obj("by_day")
    val series=days.rows("series").map { it.samples("data").takeLast(31) }
    val totals=List(series.maxOfOrNull {it.size} ?: 0){ i->series.sumOf{it.getOrNull(i)?.takeIf(Double::isFinite) ?: 0.0} }
    val peak=t.obj("most_concurrent")
    item {
        Panel("Plays by day",t.n("plays_today"," today")) {
            Plot(totals,Ice,true)
            Line("Last "+totals.size+" days",totals.sum().fmt(" plays"))
            Text("By hour",style=MaterialTheme.typography.titleMedium)
            Plot(t.samples("by_hour"),violet,true)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                listOf("Midnight","6 am","Noon","6 pm","11 pm").forEach { Text(it,color=Muted,style=MaterialTheme.typography.bodySmall) }
            }
            Line("Peak simultaneous streams",peak.s("count")+"  ·  "+peak.time())
        }
    }
    item { Shelf("Popular movies",t.rows("popular_movies"),posters) }
    item { Shelf("Popular shows",t.rows("popular_shows"),posters) }
    item {
        Panel("Top viewers") {
            t.rows("top_users").forEach {Line(it.s("user"),it.n("plays"," plays")+"   ·   "+it.duration("seconds"))}
        }
    }
    item {
        Panel("Platforms") { t.rows("platforms").forEach {Line(it.s("name"),it.n("plays"," plays"))} }
    }
    item { Text("Recent playback",style=MaterialTheme.typography.titleLarge) }
    items(t.rows("recent")) { r ->
        Panel("") {
            Row(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Poster(r,posters,Modifier.size(64.dp,94.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Line(r.s("user"),r.time(),Ice)
                    Text(r.s("title")+"  "+r.s("sub",""),style=MaterialTheme.typography.titleMedium)
                    Line(r.s("platform"),r.s("decision")+"  ·  "+r.n("pct","%"))
                    Rail(r.optDouble("pct")/100)
                }
            }
        }
    }
    item { Shelf("Recently added",t.rows("recently_added"),posters) }
}

private fun LazyListScope.upkeep(data:JSONObject,details:List<String>) {
    val backup=data.obj("backups")
    val books=data.obj("books")
    item {
        Panel("Backups",backup.n("full_files"," files")) {
            backup.rows("runs").forEach { r ->
                Line(r.s("mode").replaceFirstChar { it.uppercase() }+if(r.optBoolean("before_rebuild"))" · previous host" else "",r.flag("ok","Passed","Failed")+"   ·   "+r.time(),
                    if(r.optBoolean("ok"))Positive else Warning)
                if(r.optInt("failures")>0)Text(r.n("failures"," failures"),color=Warning)
            }
            Line("Added in last full run",backup.bytes("full_added"))
        }
    }
    item {
        Panel("Audiobook guard",books.flag("guard_enabled","On","Off")) {
            Line("Drive",books.flag("drive_mounted","Mounted","Check mount"))
            Line("Unions",books.s("unions_mounted")+" / "+books.s("unions_total"))
            Line("Guard",books.flag("hold","Holding services","Released"))
            Line("Library",books.flag("whole","Complete","Incomplete"))
            Line("Audiobookshelf",books.s("audiobookshelf"))
            Line("Chaptarr",books.s("chaptarr"))
        }
    }
    item {
        Panel("Alerts") {
            val alerts=data.obj("alerts").rows()
            if(alerts.isEmpty())Text("No alerts reported",color=Muted)
            alerts.forEach { Line(it.s("source"),it.s("level")+"   ·   "+it.time(),if(it.s("level")=="info")Muted else Warning) }
        }
    }
    item { Panel("House View checks") { details.forEach {Text(it,color=Muted)} } }
}
