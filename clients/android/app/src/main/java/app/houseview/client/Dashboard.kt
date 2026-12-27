package app.houseview.client

import android.graphics.Bitmap
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun Dashboard(display: Display, model: HomeSnapshot, exterior: Bitmap?, vehicle: Bitmap?, open: (String) -> Unit) {
    HouseTheme {
        Surface(Modifier.fillMaxSize(), color = Ink, contentColor = Frost) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val wide = maxWidth >= 840.dp && maxWidth>maxHeight
                val pad = if (wide) 32.dp else 16.dp
                val columns = if(maxWidth < 345.dp) 1 else 2
                if (model.wall && maxWidth >= 590.dp && maxHeight >= 930.dp && maxHeight > maxWidth) {
                    val photoHeight = minOf((maxWidth-24.dp)*9/16, maxHeight*(if(model.cameras.isEmpty()) .31f else .245f))
                    val hour=wallMinute().toInstant().atZone(java.time.ZoneId.systemDefault()).hour
                    val main=display.page.isEmpty() && display.camera==null && display.notice.isEmpty()
                    var asleep by remember { mutableStateOf(false) }
                    val eligible=main && nightHours(hour) && display.foreground
                    LaunchedEffect(eligible,display.lastTouch) {
                        if(!eligible) asleep=false
                        else if(!asleep) {
                            kotlinx.coroutines.delay((180000L-android.os.SystemClock.elapsedRealtime()+display.lastTouch).coerceAtLeast(0))
                            asleep=true
                        }
                    }
                    val ambient=eligible && asleep
                    WallLandscape(model, exterior, vehicle, photoHeight, main && !ambient, display, ambient, { asleep=false;display.signal() }) { parked,ground ->
                        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
                            WallHero(display,model,exterior,parked,ground,open,Modifier.fillMaxWidth().height(photoHeight))
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                model.tiles.filterNot { it.id=="vehicle" }.forEach { t ->
                                    Tile(t,t.id in model.actions,model.details(t.id).lastOrNull().orEmpty(),vehicle,
                                        open,Modifier.weight(1f).catchWeather(Ledge.Tile),compact=true,
                                        rotary=if ("devices" in model.actions) display else null)
                                }
                            }
                            WallActions(display,model,open)
                            if (model.cameras.isNotEmpty()) CameraStrip(display,model.cameras,
                                Modifier.fillMaxWidth().height((this@BoxWithConstraints.maxHeight*.092f).coerceIn(84.dp,152.dp)))
                            WallCalendar(Modifier.weight(1f).catchWeather(Ledge.Calendar),fit=true,display=display,outlook=display.outlook,showToday=display.planner,shown={display.planner=false})
                        }
                    }
                } else if (wide) Row(Modifier.fillMaxSize().padding(pad), horizontalArrangement = Arrangement.spacedBy(pad)) {
                    Hero(model, exterior, Modifier.weight(1.2f).fillMaxHeight())
                    Panel(display, model, vehicle, columns, open, Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
                } else Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad),
                    verticalArrangement = Arrangement.spacedBy(pad),
                ) {
                    Hero(model, exterior, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    Panel(display, model, vehicle, columns, open, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable private fun WallActions(display:Display, model: HomeSnapshot, open:(String)->Unit) {
    // Equal-width targets keep the shortcuts aligned on the portrait wall.
    Row(Modifier.fillMaxWidth().background(Deep.copy(.82f), RoundedCornerShape(14.dp))
        .border(1.dp, Hairline, RoundedCornerShape(14.dp)).padding(4.dp),
        horizontalArrangement=Arrangement.spacedBy(2.dp)) {
        @Composable fun shortcut(label:String, id:String, icon:Glyph) {
            val primary = id == "voice"
            Surface(onClick={open(id)}, modifier=Modifier.weight(1f).height(54.dp).catchWeather(Ledge.Button),
                color=if(primary) Cobalt else Color.Transparent, contentColor=if(primary) Color.White else Frost,
                shape=RoundedCornerShape(10.dp)) {
                Column(verticalArrangement=Arrangement.spacedBy(2.dp,Alignment.CenterVertically),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    GlyphIcon(icon, if(primary) Color.White else Ice)
                    Text(label,style=MaterialTheme.typography.labelLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
        }
        if ("ask" in model.actions) {
            shortcut("Voice","voice",Glyph.Mic)
        }
        if ("floors" in model.actions) shortcut("Floors","floors",Glyph.Floors)
        if ("devices" in model.actions) {
            shortcut("Devices","devices",Glyph.Devices)
            if (model.raw.has("music")) shortcut("Spotify","music",Glyph.Music)
            shortcut(if(display.pins.isEmpty()) "Family" else "Family · "+display.pins.size,"family",Glyph.Family)
        }
    }
}

@Composable
private fun Hero(model: HomeSnapshot, exterior: Bitmap?, modifier: Modifier, landscape:Boolean=false) {
    val ctx = LocalContext.current
    val now = wallMinute()
    val clock = DateFormat.getTimeFormat(ctx).format(now)
    val backdrop = if(landscape && exterior!=null)
        Modifier.semantics { contentDescription="Exterior photo of ${model.title}" }
    else Modifier.clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(listOf(Selected, Deep, Ink)))
    Box(modifier.then(backdrop)) {
        if(exterior==null) Canvas(Modifier.matchParentSize()) {
            val w=size.width
            val h=size.height
            drawCircle(Frost,w*.033f,Offset(w*.76f,h*.25f))
            for(i in 1..58) drawCircle(Frost.copy(alpha=.55f),1.6f,Offset((i*37%101)*w/101,(i*71%47)*h/100))
            for(i in 0..2){
                val x=w*(.18f+i*.22f)
                val peak=h*(if(i==1).28f else .4f)
                val eave=peak+h*.18f
                drawRect(Deep,Offset(x,eave),Size(.22f*w,.86f*h-eave))
                val roof=androidx.compose.ui.graphics.Path().apply {
                    moveTo(x-.025f*w,eave);lineTo(x+w*.11f,peak);lineTo(x+.245f*w,eave);close()
                }
                drawPath(roof,Ink)
                for(j in 0..1)drawRoundRect(Frost,Offset(x+w*(.045f+.09f*j),eave+h*.043f),
                    Size(.045f*w,.079f*h),CornerRadius(3f))
            }
        }
        if (!landscape) exterior?.let { bmp ->
            val img = remember(bmp) { bmp.asImageBitmap() }
            Box(Modifier.align(Alignment.Center).aspectRatio(bmp.width.toFloat()/bmp.height)) {
                Image(img, "Exterior photo of ${model.title}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                if(model.particles.isNotEmpty())SkyLayer(model.particles,model.snow)
                else Daylight(model.condition)
            }
        }
        if(!landscape || exterior==null) Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Ink.copy(alpha = .76f), .38f to Color.Transparent, .62f to Color.Transparent, 1f to Ink.copy(alpha = .92f))))
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                if(landscape) Text(greeting(now.toInstant().atZone(java.time.ZoneId.systemDefault()).hour),
                    style=MaterialTheme.typography.labelLarge,color=Frost)
                Text(model.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment=Alignment.End) {
                Text(clock, color=Frost, style=MaterialTheme.typography.headlineLarge)
                if(model.wall) Text(DateFormat.format("EEE, MMM d", now).toString(), color=Frost,
                    style=MaterialTheme.typography.titleSmall)
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(20.dp).semantics(mergeDescendants = true) {}) {
            if (model.temperature.isNotBlank())
                Text(model.temperature, fontSize = 50.sp, lineHeight = 54.sp, letterSpacing=(-2).sp, fontWeight = FontWeight.SemiBold, color = Frost)
            if (model.condition.isNotBlank())
                Text(model.condition, style = MaterialTheme.typography.titleMedium, color = Frost)
        }
    }
}

@Composable
private fun Panel(display:Display, model: HomeSnapshot, vehicle: Bitmap?, columns: Int, open: (String) -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if ("ask" in model.actions) ActionButton("Voice", "voice", Glyph.Mic, open, Modifier.weight(1f), primary = true)
            if ("floors" in model.actions) ActionButton("Floors", "floors", Glyph.Floors, open, Modifier.weight(1f))
            if ("devices" in model.actions) ActionButton("Devices","devices",Glyph.Devices,open,Modifier.weight(1f))
            if (!model.wall) ActionButton("Lock", "lock", Glyph.Lock, open, Modifier.weight(1f))
        }
        model.tiles.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { t ->
                    Tile(t, t.id in model.actions, model.details(t.id).lastOrNull().orEmpty(),vehicle,open, Modifier.weight(1f))
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (model.wall) {
            if ("devices" in model.actions) OutlinedButton({ open("family") }) { Text("Family") }
            WallCalendar(outlook=display.outlook,showToday=display.planner,shown={display.planner=false})
        }
        val insights = model.insights.filter { it.isNotBlank() }.take(3)
        if (insights.isNotEmpty()) Surface(shape = RoundedCornerShape(20.dp), color = Deep) {
            Column(Modifier.fillMaxWidth().padding(16.dp).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                insights.forEach { line ->
                    Row {
                        Box(Modifier.padding(top = 9.dp).size(6.dp).clip(CircleShape).background(Ice))
                        Spacer(Modifier.width(10.dp))
                        Text(line, style = MaterialTheme.typography.bodyLarge, color = Frost)
                    }
                }
            }
        }
    }
}

@Composable
private fun focusRing(src: MutableInteractionSource): BorderStroke? =
    if (src.collectIsFocusedAsState().value) BorderStroke(3.dp, Frost) else null

@Composable
private fun ActionButton(label: String, id: String, glyph: Glyph, open: (String) -> Unit, modifier: Modifier, primary: Boolean = false) {
    val src = remember { MutableInteractionSource() }
    Button(onClick = { open(id) }, modifier = modifier.heightIn(min = 56.dp), shape = RoundedCornerShape(18.dp),
        colors = if (primary) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
        contentPadding=PaddingValues(6.dp), border = focusRing(src), interactionSource = src) {
        GlyphIcon(glyph, LocalContentColor.current)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun Tile(t: HouseTile, actionable: Boolean, activity:String, vehicle:Bitmap?, open: (String) -> Unit, modifier: Modifier, compact:Boolean=false, rotary:Display?=null) {
    val src = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(14.dp)
    val scope = rememberCoroutineScope()
    val dial = if (rotary != null && t.id in listOf("first","second"))
        dialTarget(rotary.model?.raw?.optJSONObject("dials")?.optJSONObject(t.id)) else null
    val turns = if (rotary != null && t.id in listOf("first","second"))
        remember(t.id,rotary.generation){ QuickSession(t.id,scope,rotary::control) } else null
    var hint by remember { mutableStateOf("") }
    LaunchedEffect(turns?.status, turns?.busy) {
        hint=turns?.status.orEmpty()
        if (turns?.busy != true) { kotlinx.coroutines.delay(3500); hint="" }
    }
    val content: @Composable () -> Unit = {
        val climate = t.id=="first" || t.id=="second"
        val artSize = if (compact) 86.dp else 118.dp
        Column(Modifier.fillMaxWidth().padding(if(compact) 8.dp else 14.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement = Arrangement.spacedBy(if(compact) 2.dp else 5.dp)) {
            Text(t.label, style=MaterialTheme.typography.titleMedium,color=Frost,maxLines=1,overflow=TextOverflow.Ellipsis)
            Box(Modifier.fillMaxWidth().height(artSize),contentAlignment=Alignment.Center) {
                when(t.id) {
                    "first","second"-> if (dial!=null && turns!=null && rotary!=null)
                        RotaryDial(t.value,activity,dial,turns,Modifier.size(artSize)) { rotary.signal() }
                        else ClimateDial(t.value,activity,Modifier.size(artSize-2.dp))
                    "vehicle"->VehicleArt(vehicle,t.value,t.detail.equals("Charging",true),Modifier.widthIn(max=232.dp).fillMaxWidth().height(artSize-4.dp))
                    "system"->HealthArt(t.value=="Online",Modifier.size(130.dp,artSize-10.dp))
                }
            }
            val mainLine = if (hint.isNotBlank()) hint else if (compact && climate) t.detail.substringBefore(" · ") else if (climate) activity else t.value
            Text(mainLine, style = if(compact)MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, color = if (actionable) Ice else Frost,
                fontWeight = FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
            val age=rotary?.model?.raw?.optJSONObject("reportAges")?.takeIf { it.has(t.id) }?.optInt(t.id)
            val note = reportWarning(age) ?: if (compact && climate) listOf(activity,t.detail.substringAfter(" · ","")).filter {it.isNotEmpty()}.joinToString(" · ") else t.detail
            if (compact || note.isNotBlank()) Text(note, style=if(compact)MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                color=Muted,maxLines=if(compact)1 else 2,overflow=TextOverflow.Ellipsis)
        }
    }
    if (actionable) Surface(onClick = { open(t.id) }, modifier = modifier, shape = shape, color = if(compact) Deep.copy(.81f) else Deep,
        border = focusRing(src) ?: BorderStroke(1.dp, Hairline), interactionSource = src, content = content)
    else Surface(modifier.semantics(mergeDescendants = true) {}, shape = shape, border = BorderStroke(1.dp, Hairline), color = if(compact) Deep.copy(.81f) else Deep, content = content)
}

private enum class Glyph { Mic, Floors, Lock, Devices, Music, Family }

@Composable
private fun GlyphIcon(g: Glyph, c: Color) = Canvas(Modifier.size(20.dp).clearAndSetSemantics {}) {
    val w = size.width; val s = Stroke(w * 0.1f)
    when (g) {
        Glyph.Music -> {
            drawLine(c,Offset(.32f*w,.79f*w),Offset(.32f*w,.25f*w),.09f*w)
            drawLine(c,Offset(.32f*w,.25f*w),Offset(.87f*w,.11f*w),.1f*w,StrokeCap.Round)
            drawLine(c,Offset(.87f*w,.11f*w),Offset(.87f*w,.64f*w),.09f*w)
            drawCircle(c,.148f*w,Offset(.22f*w,.79f*w))
            drawCircle(c,.148f*w,Offset(.77f*w,.64f*w))
        }
        Glyph.Family -> {
            drawCircle(c,.16f*w,Offset(.37f*w,.28f*w),style=s)
            drawArc(c,180f,180f,false,Offset(.07f*w,.58f*w),Size(.6f*w,.58f*w),style=s)
            drawArc(c,-75f,150f,false,Offset(.49f*w,.12f*w),Size(.3f*w,.32f*w),style=s)
            drawArc(c,-79f,79f,false,Offset(.37f*w,.58f*w),Size(.56f*w,.58f*w),style=s)
        }
        Glyph.Devices -> repeat(4) { i ->
            drawRoundRect(c, Offset(w*(.04f+.51f*(i%2)),w*(.04f+.51f*(i/2))),Size(w*.38f,w*.38f),CornerRadius(.08f*w),style=s)
        }
        Glyph.Mic -> {
            drawRoundRect(c, Offset(w * 0.35f, 0f), Size(w * 0.3f, w * 0.6f), CornerRadius(w * 0.15f))
            drawArc(c, 0f, 180f, false, Offset(w * 0.2f, w * 0.25f), Size(w * 0.6f, w * 0.5f), style = s)
            drawLine(c, Offset(w / 2, w * 0.75f), Offset(w / 2, w), w * 0.1f)
        }
        Glyph.Floors -> repeat(3) { i ->
            drawRoundRect(c, Offset(0f, w * (0.08f + i * 0.32f)), Size(w, w * 0.2f), CornerRadius(w * 0.06f))
        }
        Glyph.Lock -> {
            drawArc(c, 180f, 180f, false, Offset(w * 0.25f, w * 0.05f), Size(w * 0.5f, w * 0.6f), style = s)
            drawLine(c, Offset(w * 0.25f, w * 0.35f), Offset(w * 0.25f, w * 0.45f), w * 0.1f)
            drawLine(c, Offset(w * 0.75f, w * 0.35f), Offset(w * 0.75f, w * 0.45f), w * 0.1f)
            drawRoundRect(c, Offset(w * 0.12f, w * 0.42f), Size(w * 0.76f, w * 0.56f), CornerRadius(w * 0.1f))
        }
    }
}


// Subtle shifting light for dry weather, never simulated precipitation.
@Composable private fun Daylight(condition:String) {
    val sunny=condition.equals("Sunny",true)
    if(!sunny && !condition.contains("cloud",true))return
    val phase = remember { mutableFloatStateOf(0f) }
    if(android.animation.ValueAnimator.areAnimatorsEnabled()) LaunchedEffect(condition) {
        while(true){
            val now = android.os.SystemClock.elapsedRealtime()
            phase.floatValue=(now%34000)/34000f
            kotlinx.coroutines.delay(90)
        }
    }
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics{}) {
        val drift = kotlin.math.sin(phase.floatValue*2*kotlin.math.PI).toFloat()
        val center=Offset(size.width*(.74f+drift*.20f),.05f*size.height)
        val tint=if(sunny)Color(0xffffdda1) else Color(0xffabcceb)
        drawRect(Brush.radialGradient(listOf(tint.copy(alpha=.24f+.08f*drift),Color.Transparent),center,size.width*.52f))
        if(sunny) repeat(3){i->
            val x=center.x-i*.08f*size.width
            drawLine(Brush.linearGradient(listOf(tint.copy(alpha=.075f),Color.Transparent),
                Offset(x,0f),Offset(x-.25f*size.width,size.height*.84f)),
                Offset(x,-size.height*.16f),Offset(x-size.width*.35f,size.height),strokeWidth=size.width*(.055f+i*.011f))
        }
    }
}

@Composable internal fun WallHero(d:Display,m:HomeSnapshot,exterior:Bitmap?,parked:Boolean,ground:androidx.compose.ui.unit.Dp,open:(String)->Unit,modifier:Modifier) {
    val music=m.raw.optJSONObject("music")
    val playing=music?.optString("state")=="playing" && music.optBoolean("requests")
    var house by remember(playing){mutableStateOf(false)}
    Box(modifier) {
        val record=playing && !house && d.page.isEmpty() && d.camera==null
        if(record) {
            Box(Modifier.matchParentSize().background(Deep,RoundedCornerShape(24.dp))) {
                RecordSleeve(d,music!!.optString("title"),music.optString("artist"),true,false,{},wide=true)
                Text(music.optString("title")+"  ·  "+music.optString("artist"),
                    Modifier.align(Alignment.BottomStart).fillMaxWidth(.70f).padding(20.dp),maxLines=2,
                    style=MaterialTheme.typography.titleLarge,overflow=TextOverflow.Ellipsis)
            }
        } else {
            val interactive=m.wall && m.raw.has("scene")
            Hero(m,exterior,Modifier.matchParentSize().clickable(enabled=interactive) {d.open("twin")}, landscape=true)
        }
        m.tiles.find { it.id=="vehicle" }?.let { tile ->
            val shown=parked && !record
            if(shown) {
                // Same projection as the painted car. Battery text never moves the wheels.
                BoxWithConstraints(Modifier.matchParentSize()) {
                    val unit=(maxWidth+24.dp)/1080f
                    Box(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft)
                        .absoluteOffset(x=unit*726f-12.dp,y=ground-unit*137f)
                        .width(unit*334f).height(unit*150f)
                        .semantics { contentDescription="Vehicle artwork" }
                        .clickable(enabled=tile.id in m.actions) { open("vehicle") })
                }
            }
            val badge=when {
                record -> Modifier.align(Alignment.TopEnd).padding(end=10.dp,top=8.dp)
                shown -> Modifier.align(Alignment.BottomCenter).fillMaxWidth(.345f)
                else -> Modifier.align(Alignment.BottomEnd).padding(end=10.dp)
            }
            DrivewayCar(m,tile,shown,badge) { open("vehicle") }
        }
        if(playing) FilledTonalButton(onClick={house= !house;d.signal()},modifier=Modifier.align(if(record) Alignment.BottomEnd else Alignment.CenterStart).padding(12.dp)){
            Text(if(house)"Show music" else "Show house")
        }
    }
}
