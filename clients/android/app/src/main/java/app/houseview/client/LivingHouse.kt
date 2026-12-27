package app.houseview.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import java.time.*
import kotlin.math.*

internal fun greeting(hour:Int) = when(hour) {
    in 6..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    in 17..21 -> "Good evening"
    else -> "Good night"
}
internal fun nightHours(hour:Int)=hour>=22 || hour<6
internal fun festive(d:LocalDate) = when(d.monthValue) {
    12 -> 1
    1 -> if(d.dayOfMonth<=6) 1 else 0
    10 -> if(d.dayOfMonth>=20) 2 else 0
    else -> 0
}
internal fun twilight(elevation:Double?)=elevation?.takeIf { it in -90.0..90.0 }
    ?.let { (1-abs(it)/11).coerceIn(0.0,1.0).toFloat() } ?: 0f

private fun DrawScope.glow(p:Offset, r:Float, color:Color, a:Float) {
    drawCircle(Brush.radialGradient(listOf(color.copy(a),color.copy(0f)),p,r),r,p)
}

// Coordinates in the reference exterior's 1080 x 608 space. Art stays on the wall.
private val eaves=listOf(246 to 201,379 to 201,470 to 129,546 to 188)
private val rightGable=listOf(657 to 262,824 to 138,999 to 270)
private val roof=listOf(248 to 197,316 to 126,475 to 126,545 to 70,614 to 126,919 to 126,971 to 197)
private val porch=listOf(209 to 320,385 to 319,454 to 290,534 to 317)
private val panes=listOf(326 to 260,475 to 247,632 to 242,858 to 205,
    298 to 405,450 to 395,583 to 365,751 to 371,862 to 372)
private val honey=Color(0xffffbf62)

@Composable internal fun LivingHouse(model:HomeSnapshot,clock:State<Float>) {
    val date=wallMinute().toInstant().atZone(ZoneId.systemDefault()).toLocalDate()
    val sun=twilight(model.raw.optJSONObject("scene")?.optDouble("elevation"))
    val holiday=festive(date)
    val season=date.monthValue
    val dark=!model.day
    val snow=model.snow && model.condition.lowercase().startsWith("snowy")
    Canvas(Modifier.fillMaxSize().graphicsLayer { clip=true }) {
        val t=clock.value.coerceAtLeast(0f)
        scale(size.width/1080f,size.height/608f,Offset.Zero) {
            if(sun>0f) {
                drawRect(Brush.verticalGradient(listOf(Color.Transparent,honey.copy(.24f*sun),
                    Color.Transparent),0f,500f),size=Size(1080f,500f))
            }
            if(dark) {
                if(model.condition.lowercase() in listOf("clear night","clear","sunny","partlycloudy")) {
                    repeat(56) { i ->
                        val x=15f+(i*347)%1050
                        val y=34f+(i*191)%90
                        if(x !in 440f..645f) drawCircle(Frost,.7f+i%3*.33f,Offset(x,y),.57f+.29f*sin(t*.9f+i))
                    }
                    val moon=Offset(716f,83f)
                    glow(moon,68f,Frost,.23f)
                    drawCircle(Color(0xfff6f4d9),17f,moon,.88f)
                    drawCircle(Color(0xff324864),15f,moon+Offset(6f,-4f),.89f)
                }
                panes.forEachIndexed { i,p ->
                    glow(Offset(p.first.toFloat(),p.second.toFloat()),if(i<4) 50f else 64f,honey,.13f+.03f*sin(t*.27f+i))
                }
            }
            // Cloud banks drift above the roof without covering the clock.
            if(model.condition.lowercase() in listOf("cloudy","partlycloudy","rainy","pouring")) {
                repeat(6) { i ->
                    val x=(t*5f+i*287)%1610f-265f
                    withTransform({ translate(x,62f+i%3*29f); scale(1f,.26f,Offset.Zero) }) {
                        glow(Offset.Zero,213f,if(i%2==0) Frost else Ink,.19f)
                    }
                }
            }
            fun strand(points:List<Pair<Int,Int>>,bulbs:Boolean) {
                points.zipWithNext().forEach { (a,b) ->
                    val from=Offset(a.first.toFloat(),a.second.toFloat())
                    val v=Offset((b.first-a.first).toFloat(),(b.second-a.second).toFloat())
                    val count=max(1,(v.getDistance()/15f).roundToInt())
                    if(snow) drawLine(Frost,from-Offset(0f,3f),from+v-Offset(0f,3f),5f,StrokeCap.Round,alpha=.73f)
                    if(bulbs && holiday!=0) repeat(count) { j ->
                        val p=from+v*(j.toFloat()/count)+Offset(0f,3f)
                        val c=if(holiday==2) (if(j%2==0) Color(0xffff8822) else Color(0xffc39aff))
                            else if(j%4==0) Color(0xffff7560) else if(j%4==2) Color(0xff73e1c2) else honey
                        val light=if(dark) .89f else .59f
                        glow(p,if(dark) 13f else 8f,c,light*(.68f+.24f*sin(t*1.36f+p.x*.016f)))
                        drawCircle(c,2.9f,p,light)
                        drawCircle(Color.White,1.4f,p,light)
                    }
                }
            }
            strand(roof,false)
            strand(eaves,true)
            strand(rightGable,true)
            strand(porch,true)
            if(season in 3..5 || season in 9..11 || snow) repeat(115) { i ->
                val x=13f+(i*173)%1055
                val y=477f+(i*67)%54+sin(x*.02f)*5f
                val c=when { snow -> Frost; season<6 -> if(i%2==0) Color(0xffffbfd5) else Color(0xffffed97)
                    else -> if(i%2==0) honey else Color(0xffd77935) }
                val r=if(snow) 10f else 2.1f+(i%4)*.6f
                drawOval(c,Offset(x,y),Size(2*r,r),if(snow) .20f else .63f)
            }
            if(season in 6..8 && dark && !snow) repeat(14) { i ->
                val a=(.5f+.5f*sin(t*1.7f+i*2f)).pow(3)
                val p=Offset(48f+i*76+sin(t*.6f+i)*17f,466f+cos(t*.75f+i*7f)*29f)
                glow(p,12f,honey,a*.7f)
                drawCircle(Color(0xfffff6a3),1.8f,p,a)
            }
        }
    }
}

@Composable internal fun NightClock(model:HomeSnapshot,wake:()->Unit) {
    DimClock()
    val now=wallMinute()
    val time=android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(now)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Ink.copy(.35f),
        .23f to Ink.copy(.36f),.28f to Ink.copy(.96f),1f to Ink)).clickable(onClick=wake),
        contentAlignment=Alignment.Center) {
        Column(Modifier.offset(((now.time/60000%7).toInt()-3).dp,((now.time/60000%5).toInt()-2).dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text(time,fontSize=90.sp,color=Frost)
            Text(android.text.format.DateFormat.format("EEEE, MMMM d",now).toString(),color=Ice,fontSize=24.sp)
            Spacer(Modifier.height(16.dp))
            Text(model.temperature+"  ·  "+model.condition,color=Muted,fontSize=19.sp)
            Spacer(Modifier.height(60.dp))
            Text("Tap to open House View",color=Muted,fontSize=15.sp)
        }
    }
}
