package app.houseview.client

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

private val Mint=Color(0xff8be8c1)
internal data class Pick(val title:String,val kind:String,val artist:String="") {
    val terms get()=if(kind=="playlist") "playlist $title" else title+if(artist.isBlank())"" else " by $artist"
}
internal class Shelf(ctx:Context){
    private val prefs=ctx.getSharedPreferences("wall_music",Context.MODE_PRIVATE)
    fun list(key:String):List<Pick> = runCatching {
        val a=JSONArray(prefs.getString(key,"[]"))
        List(min(16,a.length())){i->val o=a.getJSONObject(i);Pick(o.getString("t"),o.getString("k"),o.optString("a"))}
    }.getOrDefault(emptyList())
    fun save(key:String,pick:Pick,remove:Boolean=false) {
        val rows=list(key).filterNot { it==pick }
        val data=JSONArray()
        (if(remove)rows else listOf(pick)+rows).take(16).forEach {
            data.put(JSONObject().put("t",it.title).put("k",it.kind).put("a",it.artist))
        }
        prefs.edit().putString(key,data.toString()).apply()
    }
}
@Composable internal fun SavePick(pick:Pick) {
    val ctx=LocalContext.current
    val shelf=remember { Shelf(ctx) }
    var saved by remember(pick){mutableStateOf(pick in shelf.list("saved"))}
    TextButton(onClick={shelf.save("saved",pick,saved);saved= !saved},contentPadding=PaddingValues(3.dp)){
        Text(if(saved)"★ Saved" else "☆ Save",color=Mint)
    }
}
@Composable internal fun CollectionTab(choose:(String)->Unit) {
    val ctx=LocalContext.current
    val shelf=remember{ Shelf(ctx) }
    var revision by remember {mutableIntStateOf(0)}
    for ((key,caption) in listOf("saved" to "Favorites","recent" to "Recently played")) {
        val rows=remember(revision,key){shelf.list(key)}
        Text(caption,style=MaterialTheme.typography.titleLarge,color=Mint)
        if(rows.isEmpty()) Text(if(key=="saved")"Save a song or playlist from Find music." else "Listening history will appear here.")
        rows.forEach {pick->
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={choose(pick.terms.take(160))},modifier=Modifier.weight(1f)) {
                    Column(Modifier.fillMaxWidth()){
                        Text(pick.title,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(pick.artist.ifBlank { pick.kind },style=MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick={shelf.save(key,pick,true);revision++}){Text("Remove")}
            }
        }
    }
}

@Composable internal fun RecordSleeve(d:Display,title:String,artist:String,playing:Boolean,ready:Boolean,
                                     transport:(String)->Unit,wide:Boolean=false) {
    var art by remember(title,artist){mutableStateOf<Bitmap?>(null)}
    var tint by remember(title,artist){mutableStateOf(Color(0xff184c42))}
    val ctx=LocalContext.current
    LaunchedEffect(title,artist,playing) {
        if(title.isEmpty())return@LaunchedEffect
        if(playing)Shelf(ctx).save("recent",Pick(title,"track",artist))
        if(art==null){
            delay(480)
            val cover=runCatching {d.cover()}.getOrNull()?:return@LaunchedEffect
            ensureActive()
            art=cover
            if(cover.config!=Bitmap.Config.HARDWARE)tint=lerp(Color(0xff0c1b2c),Color(cover.getPixel(cover.width/3,cover.height/3)),.39f)
        }
    }
    val time=remember{mutableFloatStateOf(0f)}
    LaunchedEffect(playing) {
        if(playing && android.animation.ValueAnimator.areAnimatorsEnabled())while(isActive){
            time.floatValue=(android.os.SystemClock.uptimeMillis()%60000L)/1000f
            delay(66)
        }
    }
    val dispatch by rememberUpdatedState(transport)
    val touch=if(!ready) Modifier else Modifier.pointerInput(title,artist) {
        var traveled=0f
        detectHorizontalDragGestures(onDragStart={traveled=0f},onDragEnd={
            if(abs(traveled)>90.dp.toPx())dispatch(if(traveled<0)"next" else "previous")
        }){change,amount->change.consume();traveled+=amount}
    }
    Box((if(wide)Modifier.fillMaxWidth().fillMaxHeight(.76f) else Modifier.fillMaxWidth().height(192.dp)).clip(RoundedCornerShape(24.dp))
        .background(Brush.linearGradient(listOf(tint,Color(0xff0b1422)))).then(touch)) {
        Canvas(Modifier.matchParentSize()){
            val t=time.floatValue
            val r=size.height*.42f
            val center=Offset(size.width*.36f,r+size.height*.08f)
            drawCircle(Color(0xff070d15),r,center)
            repeat(13){drawCircle(Color.White.copy(.10f),r*(.37f+it*.05f),center,style=androidx.compose.ui.graphics.drawscope.Stroke(1.2f))}
            drawCircle(Mint,r*.23f,center)
            drawCircle(Color.Black,r*.043f,center)
            val w=size.width*.34f/25
            repeat(25){i->
                val half=size.height*(if(playing).025f+.16f*abs(sin(t*3+i*.44f)*cos(t*2+i*.19f)) else .022f)
                val x=size.width*.60f+w*i
                drawLine(Mint.copy(alpha=.45f+.5f*i/25),Offset(x,size.height*.56f-half),Offset(x,size.height*.56f+half),w*.42f,StrokeCap.Round)
            }
        }
        art?.let{ cover->
            Image(cover.asImageBitmap(),"Album cover",Modifier.padding(14.dp).fillMaxHeight().aspectRatio(1f)
                .graphicsLayer{rotationZ=sin(time.floatValue*1.4f)*1.7f}.clip(RoundedCornerShape(14.dp)))
        }
        Text(if(playing)"ON AIR" else "STEREO",Modifier.align(Alignment.TopEnd).padding(20.dp),color=Mint,style=MaterialTheme.typography.labelMedium)

    }
}
internal fun canMove(rows:JSONArray,from:Int,to:Int):Boolean =
    from!=to && min(from,to)>=0 && max(from,to)<rows.length() &&
        (min(from,to)..max(from,to)).all{rows.optJSONObject(it)?.optBoolean("movable")==true}

@Composable internal fun QueueTab(d:Display) {
    var start by remember {mutableIntStateOf(-1)}
    var tick by remember {mutableIntStateOf(0)}
    var page by remember {mutableStateOf<JSONObject?>(null)}
    var status by remember {mutableStateOf("")}
    var sending by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    var held by remember { mutableStateOf<Int?>(null) }
    var target by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(start,tick,sending) {
        if(sending)return@LaunchedEffect
        while(isActive) {
            if(held==null) {
                val data=runCatching {d.musicCall("music/queue",JSONObject().put("start",start),null)}.getOrNull()
                ensureActive()
                if(held==null) {
                    page=data
                    if(data==null)status="Queue unavailable. Try refreshing."
                    else if(status.startsWith("Queue unavailable"))status=""
                }
            }
            delay(18000)
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(page?.let{it.optInt("total").toString()+" in queue"}?:"Up next",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        TextButton(enabled=!sending,onClick={start=-1;tick++;page=null;status=""}){Text("Refresh")}
    }
    if(status.isNotEmpty())Text(status,color=Mint)
    if(sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    val q=page?:return
    val rows=q.optJSONArray("rows")?:return
    val base=q.optInt("start",-1)
    val revision=q.optString("revision")
    if(base<0 || rows.length()>24 || revision.isEmpty() || (0 until rows.length()).any{rows.optJSONObject(it)==null})return
    fun move(i:Int,j:Int) {
        if(sending || page?.optString("revision")!=revision || !canMove(rows,i,j))return
        sending=true
        status="Verifying the order…"
        scope.launch {
            val body=JSONObject().put("from",base+i).put("to",base+j).put("revision",revision)
            val moved=runCatching{d.musicCall("music/move",body,null).optBoolean("moved")}.getOrDefault(false)
            ensureActive()
            status=if(moved)"Order updated" else "Move unconfirmed. Check the refreshed order and quiet hours."
            page=null
            sending=false
            tick++
        }
    }
    if(rows.length()==0) Text("Choose a song or playlist in Find music.")
    else Text("Drag the handle to move requests. Current, buffered and Autoplay items stay in place.", style=MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
        OutlinedButton(enabled=base>0&&!sending,onClick={page=null;start=max(0,base-24)}){Text("Earlier")}
        OutlinedButton(enabled=base+rows.length()<q.getInt("total")&&!sending,onClick={page=null;start=base+rows.length()}){Text("Later")}
    }
    for(i in 0 until rows.length()) key(revision,i) {
        val item=rows.getJSONObject(i)
        val automatic=item.optBoolean("auto")
        val movable=item.optBoolean("movable")
        val caption=when {
            item.optBoolean("current")->"Current"
            automatic->"Autoplay"
            !movable->"Buffered or past"
            else->"Request"
        }
        Row(Modifier.fillMaxWidth().height(84.dp)
            .background(if(target==i)Color(0xff226455) else Color.White.copy(.045f),RoundedCornerShape(16.dp)).padding(horizontal=12.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text((base+i+1).toString(),Modifier.widthIn(min=40.dp),color=Mint)
            Column(Modifier.weight(1f)) {
                Text(item.optString("title"),maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(listOf(caption,item.optString("artist")).filter{it.isNotEmpty()}.joinToString(" · "),
                    style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis,color=if(automatic)Color(0xffb1badd) else Mint)
            }
            if(movable && !sending){
                val up=canMove(rows,i,i-1)
                val down=canMove(rows,i,i+1)
                Text("≡",Modifier.size(56.dp).semantics {
                    contentDescription="Move request "+(base+i+1)
                    customActions=buildList {
                        if(up)add(CustomAccessibilityAction("Move up"){move(i,i-1);true})
                        if(down)add(CustomAccessibilityAction("Move down"){move(i,i+1);true})
                    }
                }.pointerInput(revision,i){
                    var dy=0f
                    detectVerticalDragGestures(onDragStart={dy=0f;held=i;target=i},
                        onDragCancel={held=null;target=null},
                        onDragEnd={val to=target;held=null;target=null;if(to!=null)move(i,to)}) { change,amount->
                        change.consume()
                        dy+=amount
                        val j=i+(dy/100.dp.toPx()).roundToInt()
                        target=if(canMove(rows,i,j))j else i
                    }
                }.padding(12.dp),color=Mint)
            }
        }
    }
}
