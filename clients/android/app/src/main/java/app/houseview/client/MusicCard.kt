package app.houseview.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.roundToInt

private val leaf=Positive

// Reacquire opaque action IDs on each tap. Never target a name match or retry playback.
internal suspend fun stereoAction(
    name:String, operation:String, value:String, call:suspend (String,JSONObject?)->JSONObject
) {
    val rows=call("devices",null).getJSONArray("devices")
    val row=(0 until rows.length()).map{rows.getJSONObject(it)}.single {
        it.optString("slot")=="stereo" && it.optString("kind")=="media_player" && it.optBoolean("online")
    }
    check(row.getString("name")==name)
    val actions=row.getJSONArray("actions")
    val action=(0 until actions.length()).map {actions.getJSONObject(it)}.single {it.optString("quick")==operation}
    if (operation=="pause") check(row.getString("state")=="Playing")
    if (operation=="play") check(row.getString("state")!="Playing")
    val request=JSONObject().put("id",row.getString("id")).put("action",action.getString("id")).put("value",value)
    val reviewed=call("review",request)
    currentCoroutineContext().ensureActive()
    call("confirm",JSONObject().put("review",reviewed.getString("review")))
}

@Composable internal fun MusicCard(d:Display, music:JSONObject?) {
    val scope=rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(if(d.musicSeed.isBlank())0 else 1) }
    val finding=tab!=0
    var seed by remember { mutableStateOf(d.musicSeed) }
    val canSearch=music?.optBoolean("requests")==true
    var busy by remember {mutableStateOf(false)}
    var status by remember {mutableStateOf("")}
    val name=music?.optString("name").orEmpty()
    val state=music?.optString("state").orEmpty()
    val playing=state=="playing"
    val available=state in setOf("playing","paused","idle","off","stopped","buffering","on")
    val ready=available && !busy && d.camera==null && !finding
    val volume=music?.optDouble("volume")?.takeIf {it in 0.0..1.0}?.let { (it*100).roundToInt() }
    val title=music?.optString("title").orEmpty()
    val artist=music?.optString("artist").orEmpty()
    val shuffle=music?.optBoolean("shuffle")==true
    val repeatMode=music?.optString("repeat").orEmpty()
    fun send(op:String,value:String="") {
        if(!ready || busy)return
        busy=true
        status=""
        scope.launch {
            try {
                stereoAction(name,op,value) { route,body ->
                    check(d.camera==null && d.page=="music")
                    d.control(route,body)
                }
                status="Request sent"
            } catch(e:CancellationException) {throw e}
              catch(_:Exception) {status="Check the group before trying again."}
            finally {busy=false}
        }
    }
    LaunchedEffect(status) {
        if(status.isNotEmpty()){delay(4000);status=""}
    }
    val close={if(!busy)d.open("")}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        HouseTheme {
            Surface(Modifier.imePadding().padding(20.dp).widthIn(max=552.dp).fillMaxWidth(),shape=RoundedCornerShape(32.dp)) {
                Column(Modifier.background(Brush.verticalGradient(listOf(Deep, Ink)))
                    .verticalScroll(rememberScrollState()).padding(26.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Spotify",Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,color=leaf)
                        TextButton(enabled=!busy,onClick=close){Text("Done")}
                    }
                    Text(name.ifBlank{"Stereo group unavailable"},style=MaterialTheme.typography.titleLarge)
                    if(canSearch) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            MusicTab("Now playing",!finding,!busy,Modifier.weight(1f)) {
                                d.signal()
                                tab=0;seed=""
                            }
                            MusicTab("Find music",finding,!busy,Modifier.weight(1f)) {
                                d.signal()
                                tab=1;seed=""
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            if(music?.optBoolean("queue")==true) MusicTab("Up next",tab==2,!busy,Modifier.weight(1f)){d.signal();tab=2}
                            MusicTab("Library",tab==3,!busy,Modifier.weight(1f)){d.signal();tab=3}
                        }
                    }
                    if(tab==2 && canSearch) QueueTab(d)
                    else if(tab==3 && canSearch) CollectionTab {seed=it;tab=1;d.signal()}
                    else if(tab==1 && canSearch) {
                        MusicSearch(available, d::musicReady, d::musicCall,seed) { d.signal() }
                    } else {
                        if(canSearch) RecordSleeve(d,title,artist,playing,ready,{send(it)})
                        if(title.isNotBlank() && canSearch) SavePick(Pick(title,"track",artist))
                        Transport(ready, playing, title, artist, available, state, volume, shuffle,
                            repeatMode, busy, status, ::send)
                    }
                }
            }
        }
    }
}

@Composable private fun MusicTab(label:String, selected:Boolean, enabled:Boolean, modifier:Modifier, open:()->Unit) {
    FilledTonalButton(onClick=open,enabled=enabled,modifier=modifier.heightIn(min=50.dp),
        colors=ButtonDefaults.filledTonalButtonColors(
            containerColor=if(selected)leaf else Color.White.copy(alpha=.08f),
            contentColor=if(selected)Color(0xFF092E23) else Color.White)
    ) { Text(label) }
}

@Composable private fun ColumnScope.Transport(
    ready:Boolean, playing:Boolean, title:String, artist:String, available:Boolean, state:String,
    volume:Int?, shuffle:Boolean, repeatMode:String, busy:Boolean, status:String,
    action:(String,String)->Unit
) {
    var drag by remember {mutableStateOf<Float?>(null)}
    fun send(key:String,value:String="") = action(key,value)
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(20.dp)) {
        Canvas(Modifier.size(102.dp)) {
            drawCircle(Brush.radialGradient(listOf(Color(0xFF327559),Color(0xFF0C241D))))
            val levels=listOf(.2f,.49f,.32f,.66f,.37f,.22f)
            levels.forEachIndexed { i,h ->
                val x=size.width*(.25f+i*.1f)
                val y=size.height*(if(playing)h else h*.55f)/2
                drawLine(leaf,Offset(x,center.y-y),Offset(x,center.y+y),size.width*.045f,StrokeCap.Round)
            }
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(title.ifBlank{if(available)"No track reported" else "Unavailable"},
                style=MaterialTheme.typography.headlineSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(artist.isNotBlank())Text(artist,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(state.replaceFirstChar{it.uppercase()},color=leaf)
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        OutlinedButton(onClick={send("previous")},enabled=ready,modifier=Modifier.weight(1f),
            contentPadding=PaddingValues(8.dp)){Text("Previous")}
        Button(onClick={send(if(playing)"pause" else "play")}, enabled=ready,
            colors=ButtonDefaults.buttonColors(containerColor=leaf),modifier=Modifier.weight(1f).height(60.dp)){
            Text(if(playing)"Pause" else "Play")
        }
        OutlinedButton(onClick={send("next")},enabled=ready,modifier=Modifier.weight(1f)){Text("Next")}
    }
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Volume "+(drag?.roundToInt()?:volume)?.let{"$it%"}.orEmpty(),Modifier.weight(1f))
        TextButton(onClick={send("mute")},enabled=ready){Text("Mute")}
        TextButton(onClick={send("unmute")},enabled=ready){Text("Unmute")}
    }
    if(volume!=null) Slider(value=drag?:volume.toFloat(),onValueChange={drag=it},enabled=ready,
        valueRange=0f..100f,onValueChangeFinished={
            val next=drag?.roundToInt()
            drag=null
            if(next!=null && next!=volume)send("volume",next.toString())
        },colors=SliderDefaults.colors(thumbColor=leaf,activeTrackColor=leaf))
    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        FilterChip(selected=shuffle,enabled=ready,onClick={send(if(shuffle)"ordered" else "shuffle")},
            label={Text("Shuffle")})
        FilterChip(selected=repeatMode in listOf("all","one"),enabled=ready,
            onClick={send("repeat",when(repeatMode){"all"->"one";"one"->"off";else->"all"})},
            label={Text("Repeat "+repeatMode.ifBlank{"off"})})
    }
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(status.ifBlank{"Controls the Music Assistant queue on this group."},
        style=MaterialTheme.typography.bodyMedium)
}
