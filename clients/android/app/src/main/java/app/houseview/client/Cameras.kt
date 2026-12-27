package app.houseview.client

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class CameraSlot(val slot:String,val label:String)
class CameraFocus(val slot:String,val reason:String?=null,val playback:Long?=null)
internal data class VideoEvent(val at:Long,val kind:String)
private val clock = DateTimeFormatter.ofPattern("EEE h:mm:ss a").withZone(ZoneId.systemDefault())
private fun timeLabel(at:Long) = clock.format(Instant.ofEpochSecond(at))
private val mint=Positive
private fun tint(kind:String) = when(kind){
    "doorbell" -> Color(0xFFFFB465)
    "vehicle" -> mint
    "person" -> Color(0xFFA9C7FF)
    else -> Color(0xFF8C9DB7)
}

internal fun decodeFrame(data:ByteArray,width:Int,jpeg:Boolean=true):Bitmap {
    require(width>0 && data.size in 4..9000000 && (!jpeg || data[0]==0xff.toByte() && data[1]==0xd8.toByte()))
    val opts=BitmapFactory.Options().apply {
        inJustDecodeBounds=true
        // BitmapFactory treats zero like one internally. Our sampling math needs a positive divisor.
        inSampleSize=1
    }
    BitmapFactory.decodeByteArray(data,0,data.size,opts)
    require(opts.outWidth in 1..9000 && opts.outHeight in 1..9000)
    opts.inJustDecodeBounds=false
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>width*1.4f) opts.inSampleSize*=2
    return checkNotNull(BitmapFactory.decodeByteArray(data,0,data.size,opts))
}

private suspend fun Gateway.photo(slot:String, path:String, width:Int):Bitmap {
    val bytes=data("camera/$slot/$path")
    return withContext(Dispatchers.Default){ decodeFrame(bytes,width) }
}

@Composable internal fun CameraStrip(d:Display, slots:List<CameraSlot>, modifier:Modifier) {
    Row(modifier,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        slots.forEachIndexed { index,cam ->
            key(cam.slot) {
                var frame by remember {mutableStateOf<Bitmap?>(null)}
                var lastGood by remember {mutableLongStateOf(0L)}
                var unavailable by remember {mutableStateOf(false)}
                val enabled = d.camera==null && d.page.isEmpty()
                LaunchedEffect(enabled,frame!=null) {
                    while(enabled && frame!=null) {
                        delay(1000)
                        if(SystemClock.elapsedRealtime()-lastGood>9000L) {frame=null;unavailable=true}
                    }
                }
                LaunchedEffect(enabled) {
                    if(!enabled) {frame=null;return@LaunchedEffect}
                    delay(index*230L)
                    while(isActive) {
                        frame=withTimeoutOrNull(12000) {
                            runCatching { d.media(cam.slot).photo(cam.slot,"preview",440) }.getOrNull()
                        }
                        unavailable=frame==null
                        if(frame!=null)lastGood=SystemClock.elapsedRealtime()
                        delay(if(unavailable) 5000L else 2000L)
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().catchWeather(Ledge.Camera).clip(RoundedCornerShape(14.dp)).border(1.dp,Hairline,RoundedCornerShape(14.dp))
                    .background(Deep).clickable { d.signal(); d.showCamera(CameraFocus(cam.slot)) }) {
                    frame?.let { Image(it.asImageBitmap(),cam.label+" preview",Modifier.matchParentSize(),contentScale=ContentScale.Crop) }
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        listOf(Color.Transparent,Color.Black.copy(alpha=.78f)),startY=0f)))
                    if(cam.slot=="door" && enabled) VisitBadge(d,Modifier.align(Alignment.TopStart))
                    Row(Modifier.align(Alignment.BottomStart).padding(12.dp,7.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        Canvas(Modifier.size(7.dp)) {drawCircle(if(frame!=null)mint else Color.Gray)}
                        Text(cam.label,style=MaterialTheme.typography.titleSmall,color=Color.White)
                        if(unavailable)Text("Offline",style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

// The recording stays in memory, with no public URI, disk cache or external player.
internal class ClipSource(private val bytes:ByteArray):MediaDataSource() {
    override fun getSize()=bytes.size.toLong()
    override fun readAt(position:Long, buffer:ByteArray, offset:Int, size:Int):Int {
        if(size==0)return 0
        if(position !in 0 until getSize())return -1
        val n=minOf(size,bytes.size-position.toInt())
        bytes.copyInto(buffer,offset,position.toInt(),position.toInt()+n)
        return n
    }
    override fun close()=Unit
}

@Composable private fun Player(bytes:ByteArray,onError:()->Unit,onFinish:()->Unit) {
    var ratio by remember {mutableFloatStateOf(16/9f)}
    var ready by remember {mutableStateOf(false)}
    val player=remember { MediaPlayer() }
    LaunchedEffect(player) {
        delay(9000)
        if(!ready) onError()
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(modifier=Modifier.aspectRatio(ratio).semantics {
        contentDescription=if(ready)"Recorded video" else "Opening recording"
    },factory={context ->
        TextureView(context).apply {
            surfaceTextureListener=object:TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st:SurfaceTexture,w:Int,h:Int) {
                    runCatching {
                        val surface=Surface(st)
                        try { player.setSurface(surface) } finally { surface.release() }
                        player.setDataSource(ClipSource(bytes))
                        player.setVolume(0f,0f)
                        player.setOnErrorListener { _,_,_-> onError();true }
                        player.setOnCompletionListener { onFinish() }
                        player.setOnPreparedListener {
                            if(it.videoWidth>0 && it.videoHeight>0) ratio=it.videoWidth.toFloat()/it.videoHeight
                            it.setVolume(0f,0f)
                            it.start()
                        }
                        player.prepareAsync()
                    }.onFailure {onError()}
                }
                override fun onSurfaceTextureSizeChanged(st:SurfaceTexture,w:Int,h:Int)=Unit
                override fun onSurfaceTextureUpdated(st:SurfaceTexture){ready=true}
                override fun onSurfaceTextureDestroyed(st:SurfaceTexture)=true
            }
        }
    })
    if(ready)VideoBadge("Recorded video")
}

@Composable private fun VideoBadge(text:String) {
    Box(Modifier.fillMaxSize().padding(12.dp),contentAlignment=Alignment.TopStart) {
        Text(text,Modifier.background(Color.Black.copy(alpha=.65f),RoundedCornerShape(10.dp)).padding(10.dp,5.dp),
            style=MaterialTheme.typography.labelMedium,color=mint)
    }
}

@Composable private fun Feed(d:Display,slot:String,at:Long?,onFinish:()->Unit) {
    var frame by remember {mutableStateOf<Bitmap?>(null)}
    var clip by remember {mutableStateOf<ByteArray?>(null)}
    var lastFrame by remember {mutableLongStateOf(0L)}
    var failed by remember {mutableStateOf(false)}
    var status by remember {mutableStateOf(if(at==null)"Connecting…" else "Loading recording…")}
    val finish by rememberUpdatedState(onFinish)
    LaunchedEffect(at) {
        while(at==null && isActive) {
            delay(2000)
            if(frame!=null && SystemClock.elapsedRealtime()-lastFrame>10000L) {
                frame=null
                status="Waiting for video…"
            }
        }
    }
    LaunchedEffect(failed) {
        if(at==null) {
            while(isActive) {
                try {
                    d.media(slot).frames(slot) { frame=it;lastFrame=SystemClock.elapsedRealtime();status="" }
                } catch (e:CancellationException) { throw e }
                  catch (_:Exception) { frame=null;status="Reconnecting…" }
                delay(if(frame==null)2200 else 150)
            }
        } else {
            if(!failed) {
                clip=runCatching { d.media(slot).data("camera/$slot/clip?at=$at") }.getOrNull()
                if(clip!=null) {status="";return@LaunchedEffect}
            }
            clip=null
            frame=runCatching { d.media(slot).photo(slot,"still?at=$at",1600) }.getOrNull()
            status=if(frame==null)"No recording available at this time" else "Recorded frame"
        }
    }
    frame?.let { Image(it.asImageBitmap(),if(at==null)"Live video" else "Recorded image",
        Modifier.fillMaxSize(),contentScale=ContentScale.Fit) }
    if(at==null && frame!=null)VideoBadge("Live video")
    clip?.let { Player(it,{failed=true},{finish()}) }
    if(status.isNotEmpty())Text(status,Modifier.background(Color.Black.copy(alpha=.72f)).padding(10.dp))
}

@Composable internal fun CameraDialog(d:Display,focus:CameraFocus) {
    val context=LocalContext.current
    val slot=focus.slot
    val name=d.model?.cameras?.firstOrNull{it.slot==slot}?.label ?: return
    var at by remember {mutableStateOf(focus.playback)}
    var drag by remember {mutableStateOf<Long?>(null)}
    var now by remember {mutableLongStateOf(System.currentTimeMillis()/1000)}
    var events by remember {mutableStateOf<List<VideoEvent>>(emptyList())}
    var history by remember {mutableStateOf("Loading events…")}
    var seconds by remember {mutableIntStateOf(if(focus.reason!=null)30 else 0)}
    val close={d.showCamera(null)}
    fun keep() { d.keepCamera();seconds=0 }
    fun seek(t:Long?) {
        keep()
        drag=null
        at=t?.takeIf{it<now-3}?.coerceAtLeast(now-86300)
    }
    LaunchedEffect(slot) {
        val start=SystemClock.elapsedRealtime()
        while(isActive) {
            delay(1000);now++
            if(seconds>0) seconds=(30-((SystemClock.elapsedRealtime()-start)/1000).toInt()).coerceAtLeast(0)
        }
    }
    LaunchedEffect(slot) {
        while(isActive) {
            runCatching {
                val data=d.media(slot).json("camera/$slot/events")
                val rows=data.getJSONArray("events")
                events=List(rows.length()) {
                    val item=rows.getJSONObject(it)
                    VideoEvent(item.getLong("at"),item.getString("kind"))
                }.sortedBy { it.at }
                history=if(events.isEmpty())"No events" else "Recent events"
            }.onFailure {history="Event history unavailable"}
            delay(60000)
        }
    }
    Dialog(onDismissRequest=close, properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        HouseTheme {
            Surface(Modifier.fillMaxSize(), color=Ink) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(vertical=12.dp),
                    verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        Text(name,Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                        if(seconds>0) {
                            Text(if(focus.reason=="doorbell")"Doorbell" else "Vehicle detected",color=mint)
                            OutlinedButton(onClick={ keep() }){Text("Keep open · "+seconds+"s")}
                        }
                        FilledTonalButton(onClick=close){Text("Close camera")}
                    }
                    Row(Modifier.padding(horizontal=18.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick={keep();d.floating=true}) {Text("Mini view")}
                        if(slot=="door") {
                            val protect=remember(context) {
                                context.packageManager.getLaunchIntentForPackage("com.ubnt.unifi.protect")
                            }
                            if(protect!=null) OutlinedButton(onClick={
                                keep()
                                runCatching { context.startActivity(protect) }.onFailure { history="Open Protect from Home" }
                            }) {Text("Open Protect")}
                            val visitors=events.filter { it.kind=="doorbell" || it.kind=="package" }
                            var filtered by remember {mutableStateOf(false)}
                            if(visitors.isNotEmpty()) {
                                OutlinedButton(onClick={keep();filtered=!filtered}) {Text("Visits · "+visitors.size)}
                                DropdownMenu(filtered,{filtered=false}) {
                                    visitors.takeLast(30).asReversed().forEach { item ->
                                        DropdownMenuItem(text={Text((if(item.kind=="doorbell") "Ring" else "Package")+" · "+timeLabel(item.at))},
                                            onClick={filtered=false;seek(item.at-3)})
                                    }
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black),contentAlignment=Alignment.Center){
                        key(at) {
                            Feed(d,slot,at) { if (drag==null && at!=null) seek(at!!+8) }
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal=18.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text((drag?:at)?.let{timeLabel(it)} ?: "Live  ·  Muted",Modifier.weight(1f),
                                color=if(at==null)mint else Color.White,style=MaterialTheme.typography.titleMedium)
                            OutlinedButton(onClick={seek((at?:now)-60)}){Text("−1 min")}
                            OutlinedButton(enabled=at!=null,onClick={seek((at?:now)+60)}){Text("+1 min")}
                            Button(onClick={seek(null)}){Text("Live")}
                        }
                        Canvas(Modifier.fillMaxWidth().padding(horizontal=10.dp).height(20.dp)) {
                            for(e in events) {
                                val x=size.width*(1f-(now-e.at)/86400f)
                                val top=if(e.kind=="doorbell" || e.kind=="vehicle") 0f else size.height*.42f
                                drawLine(tint(e.kind),Offset(x,top),Offset(x,size.height),2.dp.toPx())
                            }
                        }
                        Slider(value=(86400L- (now-(drag?:at?:now))).toFloat().coerceIn(0f,86400f),
                            onValueChange={keep();drag=now-86400+it.toLong()},valueRange=0f..86400f,
                            onValueChangeFinished={seek(drag)},modifier=Modifier.semantics{contentDescription="Last 24 hours"})
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            listOf("24h ago","18h","12h","6h","Now").forEach { Text(it,style=MaterialTheme.typography.labelMedium) }
                        }
                        Text(history,Modifier.padding(vertical=8.dp),style=MaterialTheme.typography.titleSmall)
                        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            items(events.size){index->
                                val event=events[events.lastIndex-index]
                                OutlinedButton(onClick={seek(event.at-3)}) {
                                    Text(event.kind.replaceFirstChar{it.uppercase()}+" · "+timeLabel(event.at),color=tint(event.kind))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun visitsAfter(events:List<VideoEvent>,seen:Long,now:Long)=events.filter {
    it.kind in listOf("doorbell","package") && it.at>seen && now-it.at in 0L..86399L
}.sortedByDescending { it.at }

@Composable private fun VisitBadge(d:Display,modifier:Modifier) {
    val prefs=LocalContext.current.getSharedPreferences("door_activity",0)
    var visits by remember { mutableStateOf(emptyList<VideoEvent>()) }
    LaunchedEffect(d.generation) {
        while(isActive) {
            visits=runCatching {
                val result=d.media("door").json("camera/door/events")
                val rows=result.getJSONArray("events")
                visitsAfter(List(rows.length()) {
                    val item=rows.getJSONObject(it)
                    VideoEvent(item.getLong("at"),item.getString("kind"))
                },prefs.getLong("seen",0),result.getLong("now"))
            }.getOrDefault(emptyList())
            delay(90000)
        }
    }
    val latest=visits.firstOrNull() ?: return
    var menu by remember { mutableStateOf(false) }
    Box(modifier.padding(6.dp)) {
        Surface(onClick={ menu=true },color=Ink.copy(.9f),shape=RoundedCornerShape(10.dp)) {
            Text(if(visits.any { it.kind=="package" }) "Package detected" else
                if(visits.size==1) "1 ring" else "${visits.size} rings",Modifier.padding(9.dp,6.dp),color=Frost,
                style=MaterialTheme.typography.labelMedium)
        }
        DropdownMenu(menu,{ menu=false }) {
            DropdownMenuItem(text={Text("Mark reviewed")},onClick={
                prefs.edit().putLong("seen",latest.at).apply()
                menu=false
                visits=emptyList()
            })
            visits.take(12).forEach { item ->
                DropdownMenuItem(text={Text((if(item.kind=="doorbell") "Ring" else "Package")+" · "+timeLabel(item.at))},
                    onClick={ menu=false;d.signal();d.showCamera(CameraFocus("door",playback=item.at-3)) })
            }
        }
    }
}

@Composable internal fun MiniCamera(d:Display,slot:String) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val w=minOf(maxWidth*.48f,350.dp)
        val h=w*9/16+48.dp
        val maxX=(constraints.maxWidth-with(androidx.compose.ui.platform.LocalDensity.current){w.toPx()}).coerceAtLeast(0f)
        val maxY=(constraints.maxHeight-with(androidx.compose.ui.platform.LocalDensity.current){h.toPx()}).coerceAtLeast(0f)
        var x by remember(maxX) { mutableFloatStateOf(maxX) }
        var y by remember(maxY) { mutableFloatStateOf(0f) }
        Column(Modifier.offset{IntOffset(x.roundToInt(),y.roundToInt())}.width(w).height(h)
            .clip(RoundedCornerShape(14.dp)).background(Deep).border(1.dp,Ice,RoundedCornerShape(14.dp))) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black).pointerInput(maxX,maxY) {
                detectDragGestures { change, delta ->
                    change.consume()
                    x=(x+delta.x).coerceIn(0f,maxX)
                    y=(y+delta.y).coerceIn(0f,maxY)
                }
            },contentAlignment=Alignment.Center) { Feed(d,slot,null){} }
            Row(Modifier.fillMaxWidth().height(48.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                TextButton(onClick={d.showCamera(CameraFocus(slot))}) {Text("Expand")}
                TextButton(onClick={d.showCamera(null)}) {Text("Close")}
            }
        }
    }
}
