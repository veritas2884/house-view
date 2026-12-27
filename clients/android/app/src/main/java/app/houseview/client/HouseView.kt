package app.houseview.client

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal class HouseShape(val levels:List<List<Block>>, val car:List<Block>, val pins:List<Anchor>, val bearing:Float)
internal data class Anchor(val name:String, val level:Int, val x:Float, val y:Float, val z:Float)

internal fun houseShape(data:JSONObject):HouseShape {
    fun JSONArray.coord(i:Int)=getDouble(i).toFloat().also {require(it in -100f..100f)}
    fun blocks(array:JSONArray):List<Block> {
        require(array.length()<=2600)
        return List(array.length()) { index ->
            with(array.getJSONArray(index)) {
                require(length()==7)
                Block(coord(0),coord(1),coord(2),coord(3),coord(4),coord(5),getInt(6))
            }
        }
    }
    val levels=data.getJSONArray("levels")
    require(levels.length()==3)
    val pins=data.getJSONArray("anchors")
    require(pins.length()<=48)
    return HouseShape(List(3){blocks(levels.getJSONArray(it)).also { level->require(level.isNotEmpty()) }},
        blocks(data.getJSONArray("vehicle")),List(pins.length()){ i->
            with(pins.getJSONArray(i)) {
                Anchor(getString(0),getInt(1).also {require(it in 0..2)},coord(2),coord(3),coord(4))
            }
        },data.getDouble("bearing").toFloat().also {require(it in 0f..360f)})
}

internal fun solarVector(scene:JSONObject,bearing:Float):FloatArray {
    val azimuth=scene.optDouble("azimuth")
    val elevation=scene.optDouble("elevation")
    if(azimuth !in 0.0..360.0 || elevation !in -90.0..90.0) return floatArrayOf(0f,0f,0f)
    // -Y is the outward bearing. Facing the street from inside, +X lies to the left.
    val a=Math.toRadians(azimuth-bearing)
    val b=Math.toRadians(elevation)
    return floatArrayOf((-sin(a)*cos(b)).toFloat(),(-cos(a)*cos(b)).toFloat(),sin(b).toFloat())
}

private fun cameraMatrix(w:Int,h:Int,yaw:Float,pitch:Float,zoom:Float,spread:Float):FloatArray {
    val a=Math.toRadians(yaw.toDouble()).toFloat()
    val b=Math.toRadians(pitch.toDouble()).toFloat()
    val aspect=w.toFloat()/h
    val width=max(49f,(47f+spread*15f)*aspect)/zoom
    val height=width/aspect
    val projection=FloatArray(16)
    val view=FloatArray(16)
    Matrix.orthoM(projection,0,-width,width,-height,height,1f,360f)
    Matrix.setLookAtM(view,0,180*sin(a)*cos(b),-180*cos(a)*cos(b),180*sin(b),0f,0f,0f,0f,0f,1f)
    return FloatArray(16).also {Matrix.multiplyMM(it,0,projection,0,view,0)}
}

private val blueprint=Color(0xff101c2b)
private val glacier=Color(0xffafe0fa)
private val levelNames=listOf("Lower","Main","Upper")
private val brass=Color(0xffffd69e)

@Composable internal fun HouseView(d:Display,model:HomeSnapshot, openVoicePanel:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var failure by remember {mutableStateOf(false)}
    var ready by remember {mutableStateOf(false)}
    var shape by remember {mutableStateOf<HouseShape?>(null)}
    var level by remember {mutableIntStateOf(-1)}
    var layer by remember {mutableStateOf("Devices")}
    var yaw by remember {mutableFloatStateOf(26f)}
    var pitch by remember {mutableFloatStateOf(0f)}
    var zoom by remember {mutableFloatStateOf(1f)}
    var open by remember {mutableStateOf(false)}
    val spread by animateFloatAsState(if(open && level<0)1f else 0f, tween(540),label="Separation")
    val scene=model.raw.optJSONObject("scene")?:JSONObject()
    LaunchedEffect(model.raw.has("scene")) { if (!model.raw.has("scene"))d.open("") }
    var reports by remember { mutableStateOf<JSONObject?>(null) }
    val car=reports?.optString("car","unknown")?:"unknown"
    LaunchedEffect(ready, failure) {
        if(!ready || failure)return@LaunchedEffect
        while(isActive) {
            reports=runCatching {d.recentReports()}.getOrNull()
            delay(30000L)
        }
    }
    val signals=scene.optJSONArray("activity")
    val activity=List(signals?.length()?:0){signals!!.getString(it)}
    fun reset() {yaw=26f;pitch=0f;zoom=1f;d.signal()}
    fun select(i:Int) {level=i;reset()}
    fun exit()=d.open("")
    LaunchedEffect(Unit) {
        val manager=context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if(manager.isLowRamDevice || manager.deviceConfigurationInfo.reqGlEsVersion < 0x20000) {
            failure=true
            return@LaunchedEffect
        }
        try {shape=withTimeout(12000){d.shape()}}
        catch(e:Exception){ensureActive();failure=true}
    }
    LaunchedEffect(shape) { if(shape!=null) {delay(8000);if(!ready)failure=true} }
    Column(Modifier.fillMaxSize().background(blueprint).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=10.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(if(failure)"3D unavailable" else if(ready)"Live 3D" else "Building view…",
                    style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Medium)
                Text(model.condition+"  ·  "+model.temperature,color=glacier)
            }
            TextButton({d.open("floors")}){Text("Floor plans")}
            FilledTonalButton(::exit){Text("Done")}
        }
        if(failure) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Text("Use the illustrated plans on this screen.")
                LaunchedEffect(Unit) {model.floors.indices.forEach {d.picture("floor"+it)}}
                model.floors.indices.reversed().forEach { i->
                    Card({d.open("floor"+i)},Modifier.fillMaxWidth()) {
                        Text(model.floors[i],Modifier.padding(12.dp))
                        d.images["floor"+i]?.let {androidx.compose.foundation.Image(it.asImageBitmap(),
                            model.floors[i],Modifier.fillMaxWidth().heightIn(max=250.dp))}
                    }
                }
            }
            return@Column
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),Arrangement.spacedBy(10.dp)) {
            (listOf("All levels")+levelNames).forEachIndexed { n,name->
                FilterChip(level==n-1,{select(n-1)},{Text(name)})
            }
            TextButton(::reset) {Text("Reset view")}
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds(),contentAlignment=Alignment.Center) {
            val data=shape
            val w=constraints.maxWidth
            val h=constraints.maxHeight
            if(data==null || w<1 || h<1) {CircularProgressIndicator();return@BoxWithConstraints}
            val renderer=remember(data) {HouseRenderer(data.levels,data.car,
                {scope.launch {ready=true;open=true}}, {scope.launch {failure=true}})}
            val angle=(52f-30f*spread+pitch).coerceIn(14f,83f)
            val matrix=cameraMatrix(w,h,yaw,angle,zoom,spread)
            val offsets=FloatArray(3){i->when {
                level>=0 && i!=level -> Float.NaN
                level>=0 -> 0f
                else -> (i-1)*(8f+32f*spread)
            }}
            val heat=reports?.optJSONObject("heat")
            val frame=SceneFrame(matrix,offsets,floatArrayOf(0f,heat?.optDouble("first",0.0)?.toFloat()?:0f,
                heat?.optDouble("second",0.0)?.toFloat()?:0f),solarVector(scene,data.bearing),car=="home")
            AndroidView(factory={ctx->
                GLSurfaceView(ctx).apply {
                    setSecure(true)
                    setEGLContextClientVersion(2)
                    setEGLConfigChooser(8,8,8,8,16,0)
                    renderer.frame=frame
                    setRenderer(renderer)
                    renderMode=GLSurfaceView.RENDERMODE_WHEN_DIRTY
                }
            },modifier=Modifier.fillMaxSize(),onRelease={view->
                view.queueEvent { renderer.release() }
                view.onPause()
            },
                update={view-> renderer.frame=frame;view.requestRender() })
            Box(Modifier.matchParentSize().pointerInput(level,w,h) {
                detectTransformGestures { _,pan,scale,turn->
                    yaw=(yaw+pan.x*160f/w+turn)%360f
                    pitch=(pitch-pan.y*100f/h).coerceIn(if(level<0)-8f else -38f,if(level<0)15f else 31f)
                    zoom=(zoom*scale).coerceIn(.8f,2.75f)
                    d.signal()
                }
            })
            val points=if(level<0) List(3){Anchor(levelNames[it],it,0f,0f,2f)}
            else data.pins.filter {it.level==level && when(layer) {
                "Rooms"->it.name in noteRooms
                "Cameras"->model.cameras.any {cam->cam.slot==it.name}
                else ->when(it.name) {
                    "music"->model.raw.has("music")
                    "first","second"->it.name in model.actions
                    "vehicle"->car=="home" && "vehicle" in model.actions
                    else -> false
                }
            }}
            if(ready && (level>=0 || spread>.8f)) points.forEach {pin->
                val projected=FloatArray(4)
                Matrix.multiplyMV(projected,0,matrix,0,floatArrayOf(pin.x,pin.y,pin.z+offsets[pin.level],1f),0)
                val cx=projected[0]*w/2
                val cy=-projected[1]*h/2
                if(abs(cx)>w*.48f || abs(cy)>h*.48f)return@forEach
                val id=pin.name
                val tick=model.tiles.firstOrNull {it.id==id}
                val count=d.pins.count { p->if(level>=0) p.room==id else data.pins.any {it.level==pin.level && it.name==p.room} }
                val slot=model.cameras.firstOrNull {it.slot==id}
                val label=when {
                    level<0->id+if(count>0)"  ·  "+count+" pinned" else ""
                    slot!=null -> slot.label+if(id in activity)"  ·  Recent" else ""
                    id in noteRooms -> id+if(count>0)"  ·  "+count else "  +"
                    id=="music"->"Spotify"
                    else->(if(id=="vehicle")"EV  " else "Nest  ")+(tick?.value?:"—")
                }
                val tint=if(count>0 || id in activity) brass else glacier
                Surface(onClick={
                    when {
                        level<0->select(pin.level)
                        slot!=null->{d.open("");d.showCamera(CameraFocus(id))}
                        id=="music"->d.open("music")
                        id in noteRooms->d.board(room=id)
                        tick!=null->d.open("quick/"+id)
                    }
                }, modifier=Modifier.offset { IntOffset(cx.roundToInt(),cy.roundToInt()) }.heightIn(min=48.dp),
                    shape=RoundedCornerShape(17.dp),color=blueprint.copy(alpha=.94f),contentColor=tint,
                    border=BorderStroke(1.dp,tint.copy(alpha=.75f))) {
                    Box(Modifier.padding(horizontal=14.dp,vertical=8.dp),contentAlignment=Alignment.Center) {
                        Text(label,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Medium,maxLines=1)
                    }
                }
            }
            if(!ready)CircularProgressIndicator()
        }
        Column(Modifier.padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(if(level<0)"Tap a floor to explore  ·  Drag to orbit  ·  Pinch to zoom"
                else when(layer) {
                    "Rooms" -> "Tap a room to pin a note"
                    "Cameras" -> if(level==1) "Recent activity covers the last 90 seconds" else "Camera views are on Main"
                    else -> if(level==0)"Choose Rooms to pin a note" else "Blue is below target  ·  Amber is above target"
                },color=glacier,style=MaterialTheme.typography.bodyLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()),Arrangement.spacedBy(10.dp),Alignment.CenterVertically) {
                listOf("Devices","Rooms","Cameras").forEach { mode ->
                    FilterChip(level>=0 && layer==mode,{
                        layer=mode
                        if(level<0 || mode=="Cameras")select(1)
                        d.signal()
                    },{Text(mode)})
                }
                Text("EV · "+car,color=brass)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),Arrangement.spacedBy(10.dp)) {
                FilledTonalButton({d.board(checkDoor=true)}){Text("Leaving Check")}
                OutlinedButton({d.planner=true;exit()}){Text("Today")}
                OutlinedButton({d.board()}){Text("Notes")}
                if(model.raw.has("music"))OutlinedButton({d.open("music")}){Text("Spotify")}
                if("ask" in model.actions)OutlinedButton(openVoicePanel){Text("Voice")}
            }
        }
    }
}
