package app.houseview.client

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.*

internal enum class Sky { Still, Clear, Cloud, Wind, Fog, Rain, Snow }
internal data class Weather(val sky:Sky, val day:Boolean, val wind:Float, val heavy:Boolean) {
    val wet get() = sky==Sky.Rain || sky==Sky.Snow
    val light get() = when {
        wet -> Color(0xFFD6E9FF)
        !day -> Color(0xFFACC9FF)
        sky==Sky.Clear -> Color(0xFFFFE2A1)
        else -> Color(0xFFDEEFFF)
    }
}

internal fun wallWeather(condition:String, day:Boolean, particles:List<Track>):Weather {
    val name=condition.lowercase().replace("-"," ")
    val sky=when(name) {
        "snowy","snowy rainy" -> Sky.Snow
        "rainy","pouring","lightning rainy" -> Sky.Rain
        "cloudy","partlycloudy","partly cloudy","lightning" -> Sky.Cloud
        "fog","foggy","mist" -> Sky.Fog
        "windy","windy variant" -> Sky.Wind
        "sunny","clear","clear night" -> Sky.Clear
        else -> Sky.Still
    }
    val track=particles.firstOrNull { it.dy>.01f && it.dy.isFinite() && it.dx.isFinite() }
    val slope=if(track==null) 0f else (track.dx/track.dy*1.777f).coerceIn(-.48f,.48f)
    return Weather(sky,day,slope,name=="pouring")
}

internal fun smooth(t:Float):Float {
    val p=t.coerceIn(0f,1f)
    return p*p*(3f-2f*p)
}

// A traveling front with a quiet interval between passes. Phase is in screen heights.
internal fun weatherFront(seconds:Float, y:Float):Float {
    val center=(seconds%54f)/14f*1.85f-.42f
    return smooth(1f-abs(center-y)/.44f)
}

// Bound Float time on a wall left open for weeks. One day is exactly 1600 passes.
internal fun wallSeconds(ms:Long):Float = (ms%86_400_000L)/1000f

@Composable internal fun weatherTime(running:Boolean,weather:Weather):State<Float> {
    val owner=LocalLifecycleOwner.current
    val elapsed=remember { mutableFloatStateOf(-1f) }
    val current by rememberUpdatedState(weather)
    val active=running && weather.sky!=Sky.Still && !LocalCoolDown.current
    LaunchedEffect(owner,active) {
        if(!active) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var start:Long?=null
            try {
                while(isActive) {
                    if(!ValueAnimator.areAnimatorsEnabled()) {
                        elapsed.floatValue=-1f
                        delay(2000)
                        continue
                    }
                    val now=withFrameMillis { it }
                    val epoch=start ?: now.also { start=it }
                    val t=wallSeconds(now-epoch)
                    elapsed.floatValue=t
                    delay(when {
                        current.wet -> 39L
                        t%54f<17f || current.sky==Sky.Wind || current.sky==Sky.Fog -> 58L
                        else -> 118L
                    })
                }
            } finally {
                elapsed.floatValue=-1f
            }
        }
    }
    return elapsed
}

private fun fract(v:Float)=v-floor(v)
private fun seed(i:Int):Float {
    val x=(i+871)*-1640531527
    val n=(x xor (x ushr 16))*-2048144789
    return ((n xor (n ushr 13)) ushr 8)/16777216f
}

@Composable internal fun Meadow(weather:Weather,clock:State<Float>) {
    val blades=remember { Path() }
    Canvas(Modifier.fillMaxSize().graphicsLayer().clearAndSetSemantics { }) {
        val t=clock.value
        if(t<0f) return@Canvas
        val w=size.width
        val h=size.height
        val tint=weather.light
        val u=w/720f
        val travel=t%54f
        val night=!weather.day
        val haze=weather.sky==Sky.Fog
        val cloud=weather.sky==Sky.Cloud
        val breeze=weather.sky==Sky.Wind
        // Diffuse light moves slowly even between gusts.
        val sun=Offset(w*(.54f+.34f*sin(t*.088f)), h*(.05f+.04f*cos(t*.092f)))
        if(weather.wet || cloud) {
            drawRect(Brush.verticalGradient(listOf(Ink.copy(if(weather.heavy) .42f else .24f),
                Color.Transparent),endY=.37f*h),size=Size(w,.37f*h))
        }
        val radius=w*.65f
        drawCircle(Brush.radialGradient(listOf(tint.copy(if(night) .075f else .17f),Color.Transparent),
            sun,radius),radius,sun)
        if(travel < 15f || haze) {
            val progress=if(haze) t%28f/28f else travel/14f
            val mid=(progress*1.85f-.42f)*h
            val band=if(cloud) Ink else tint
            val a=when { haze->.36f; cloud->.29f; night->.105f; else->.19f }
            drawRect(Brush.linearGradient(listOf(Color.Transparent,band.copy(a),Color.Transparent),
                Offset(.5f*w,mid-h*.35f),Offset(.68f*w,mid+h*.35f)))
            // A broken shaft of light instead of a uniform tint across the facade.
            if(!haze && !weather.wet && !cloud) {
                repeat(3) { i ->
                    val x=w*(progress*1.7f-.23f-.11f*i)
                    val r=w*(.10f-.023f*i)
                    // Feather both sides of each shaft across its width.
                    val center=Offset(x,0f)
                    val normal=Offset(r,r*.38f*w/(h*.74f))
                    drawLine(Brush.linearGradient(listOf(Color.Transparent,
                        tint.copy(.085f/(1+i)),Color.Transparent),center-normal,center+normal),
                        center+Offset(.1f*w,-.195f*h), center+Offset(-.62f*w,1.21f*h),2.2f*r)
                }
            }
        }
        // Tufts change size with distance. The same wave reaches each row a little later.
        blades.reset()
        repeat(480) { i ->
            val d=seed(i*5+1)
            val x=w*seed(i*5)
            val y=h*(.29f+.73f*d)
            val len=u*(2.2f+9f*d)*(.48f+seed(i*5+2))
            val wave=weatherFront(t,y/h)
            val bend=len*((if(breeze) .43f else .07f)+.65f*wave+.26f*sin(2.2f*t-x/w*11f-y/h*7f))
            blades.moveTo(x,y)
            blades.quadraticTo(x+bend*.2f,y-len*.6f,x+bend+(seed(i*5+3)-.5f)*len,y-len)
        }
        drawPath(blades,if(night) Color(0xff96c4b6) else Color(0xffd7dc85),
            alpha=if(night) .16f else .27f,style=Stroke(width=u*.83f,cap=StrokeCap.Round))
        if(weather.wet) {
            repeat(if(weather.heavy) 112 else 68) { i ->
                val snow=weather.sky==Sky.Snow
                val y=fract(seed(i*3)+t*(if(snow) .058f else .54f)*(.78f+.42f*seed(i*3+1)))
                val x=w*fract(seed(i*3+2)+y*h/w*weather.wind)
                val alpha=.2f+.32f*weatherFront(t,y)
                if(snow) drawCircle(tint,(1.1f+seed(i)*1.3f)*u,Offset(x+sin(t+i)*6*u,h*y),alpha)
                else drawLine(tint,Offset(x-17*u*weather.wind,h*y-17*u),Offset(x,h*y),u,alpha=alpha)
            }
        }
    }
}

// Each ledge has its own short catchment. Large particles fall in front of the
// scene, fine ones behind the glass. The sway envelope reaches zero on contact.
internal fun fallX(end:Float, height:Float, wind:Float, sway:Float, p:Float):Float =
    end+(1f-p)*(sway-height*wind)

internal fun splashRise(progress:Float, height:Float):Float = 4f*height*progress*(1f-progress)

internal fun edgeLight(x:Float,y:Float,t:Float):Float =
    weatherFront(t,y+.12f*(x-.5f)+.018f*sin(x*13f+t))

private fun DrawScope.catchDrop(
    edge:Rect, weather:Weather, t:Float, index:Int, u:Float, intensity:Float, alpha:Float
) {
    val snow=weather.sky==Sky.Snow
    val margin=min(16f*u,edge.width*.24f)
    val period=(if(snow) 4.7f else 1.43f)*(.74f+.55f*seed(index))
    val turns=t/period + seed(index+399)
    val cycle=turns.toInt()
    val id=cycle*947+index
    val end=edge.left+margin+(edge.width-2*margin)*seed(id+17)
    val top=edge.top
    val run=min(top,(if(snow) 83f else 112f)*u*(.68f+.56f*seed(id+31)))
    val age=fract(turns)
    val fall=if(snow) .6f else .69f
    val a=alpha*(.54f+.46f*intensity)*(.6f+.4f*seed(id+72))
    val r=(.82f+seed(id+6)*1.27f)*u
    val ice=if(snow) Color.White else Color(0xFFBBDFFF)
    if(age<fall) {
        val p=age/fall
        val sway=if(snow) 12f*u*sin(7f*p+id) else 0f
        val x=fallX(end,run,weather.wind,sway,p)
        val y=top-(1f-p)*run
        val opacity=smooth(p*3f)*a*(.35f+.65f*smooth((p-.72f)*4f))
        if(snow) drawCircle(ice,r,Offset(x,y),alpha=opacity)
        else {
            val len=min(p*run,(7f+7f*seed(id+34))*u)
            drawLine(ice,Offset(x-len*weather.wind,y-len),Offset(x,y),.8f*u,StrokeCap.Round,alpha=opacity)
        }
    } else {
        val p=(age-fall)/(1f-fall)
        val fade=1f-smooth(p)
        if(snow) {
            val settle=smooth(4*p)
            val radius=r*(1+1.7f*settle)
            val height=r*(2-.85f*settle)
            drawOval(ice,Offset(end-radius,top-height*.8f),Size(radius*2,height),alpha=a*fade)
        } else {
            val rx=(1f+9f*(2f-p)*p)*u
            drawOval(ice,Offset(end-rx,top-rx*.16f),Size(rx*2,rx*.32f),
                alpha=a*fade,style=Stroke(.85f*u))
            for(side in -1..1 step 2) {
                val x=end+side*u*p*(5f+6f*seed(id+side))
                val y=top-splashRise(p,u*(3f+4f*seed(id-side)))
                drawCircle(ice,1.07f*u*fade,Offset(x,y),a*fade)
            }
        }
    }
}

private fun DrawScope.glint(edge:Rect,progress:Float,u:Float,tint:Color,level:Float) {
    if(level<.025f) return
    val half=min(edge.width*.18f,36*u)
    val x=edge.left+half+(edge.width-2*half)*progress
    val y=edge.top
    val beam=Brush.horizontalGradient(listOf(Color.Transparent,tint,Color.Transparent),x-half,x+half)
    drawLine(beam,Offset(x-half,y),Offset(x+half,y),5f*u,alpha=level*.14f)
    drawLine(beam,Offset(x-half,y),Offset(x+half,y),1.15f*u,alpha=level*.76f)
}

private fun DrawScope.leaf(path:Path, x:Float, y:Float, angle:Float, r:Float, alpha:Float, tint:Color) {
    if(alpha<.02f) return
    withTransform({
        translate(x,y)
        rotate(angle,Offset.Zero)
        scale(r,r*(.44f+.24f*cos(angle*.06f)),Offset.Zero)
    }) {
        drawPath(path,tint,alpha=alpha)
        drawLine(Ink,Offset(-.95f,0f),Offset(.65f,0f),.09f,alpha=alpha*.67f)
    }
}

@Composable internal fun WeatherEdges(weather:Weather, clock:State<Float>, bounds:WallBounds) {
    val bank=remember { Path() }
    val leafShape=remember {
        Path().apply {
            moveTo(-1f,0f)
            cubicTo(-.38f,-1.1f,.25f,-.87f,1f,0f)
            cubicTo(.35f,.85f,-.36f,1.03f,-1f,0f)
            close()
        }
    }
    val ledges by remember(bounds) { derivedStateOf {
        bounds.surfaces.values.map { SurfaceEdge(it.rect.translate(-bounds.origin),it.kind) }
            .filter { !it.rect.isEmpty }.sortedWith(compareBy({ it.rect.top }, { it.rect.left }))
    } }
    Canvas(Modifier.fillMaxSize().graphicsLayer().clearAndSetSemantics { }) {
        val t=clock.value
        if(t<0f || size.minDimension<=0f) return@Canvas
        val w=size.width
        val h=size.height
        val u=w/720f
        val pass=t%54f
        val gust=(t/54f).toInt()*53
        val windy=weather.sky==Sky.Wind
        val fog=weather.sky==Sky.Fog
        val snow=weather.sky==Sky.Snow
        val tint=weather.light
        // Grazing light follows the same front over glass, including the bottom calendar row.
        if(pass<15f || fog) {
            val y=(if(fog) t%28f/28f else pass/14f)*1.85f-.42f
            val color=if(weather.sky==Sky.Cloud) Ink else tint
            val alpha=if(fog) .108f else if(weather.day) .061f else .046f
            drawRect(Brush.linearGradient(listOf(Color.Transparent,color.copy(alpha),Color.Transparent),
                Offset(.52f*w,h*(y-.17f)),Offset(.63f*w,h*(y+.17f))))
        }
        ledges.forEachIndexed { i, item ->
            val edge=item.rect
            val wave=edgeLight(edge.center.x/w,edge.top/h,t)
            val date=item.kind==Ledge.Date
            val small=date || item.kind==Ledge.Button
            val strength=if(date) .54f else 1f
            val slide=.5f+.5f*sin(t*1.25f-edge.top/h*9f+seed(i)*5f)
            glint(edge,slide,u,tint,wave*strength)
            if(weather.wet) {
                val count=if(date) 1 else if(small) 2 else (edge.width/(48f*u)).toInt().coerceIn(3,12)
                repeat(count*(if(weather.heavy)2 else 1)) { j ->
                    catchDrop(edge,weather,t,19+i*41+j*2,u,wave,strength)
                }
                if(snow) {
                    // One soft, wind-sculpted drift. Taper it before each rounded corner.
                    val left=edge.left+min(12*u,edge.width*.19f)
                    val width=2*(edge.center.x-left)
                    val n=(width/(11*u)).toInt().coerceIn(5,64)
                    val foot=edge.top+u*.72f
                    bank.reset()
                    bank.moveTo(left,foot)
                    var last=Offset(left,foot)
                    for(j in 1..n) {
                        val f=j.toFloat()/n
                        val p=seed(i*99+j)
                        val depth=.65f+.35f*sin(.28f*t+f*8f+i)
                        val y=foot-u*(1.8f+5.3f*p)*strength*depth*min(1f,6f*min(f,1-f))
                        val next=Offset(left+width*f,y)
                        val mid=(last+next)*.5f
                        bank.quadraticTo(last.x,last.y,mid.x,mid.y)
                        last=next
                    }
                    bank.lineTo(left+width,foot)
                    bank.close()
                    drawPath(bank,tint,alpha=.73f*strength)
                }
                if(!small && !snow) {
                    val p=fract(t*.37f+seed(i))
                    val x=if(seed(i+5)>.5f) edge.right else edge.left
                    val y=edge.top+edge.height*(.2f+.6f*p)
                    drawLine(tint,Offset(x,y-11*u),Offset(x,y),1.4f*u,alpha=.42f*sin(p*PI.toFloat()))
                    drawCircle(tint,1.7f*u,Offset(x,y),alpha=.55f*sin(p*PI.toFloat()))
                }
            } else if(!fog && !date && wave>.01f) {
                // Wind carries a curled leaf to the rim, briefly holds it, then rolls it away.
                val p=(pass - edge.top/h*7.57f - .75f - seed(i+gust)*1.35f)/4.3f
                if(p in 0f..1f && (i+gust)%2==0) {
                    val hit=edge.left+edge.width*(.25f+.45f*seed(132+i+gust))
                    val fall=smooth(p/.5f)
                    val leave=smooth((p-.67f)/.33f)
                    val x=hit+(fall-1)*56*u+leave*51*u+sin(p*10f)*5*u
                    val y=edge.top-2*u-(1-fall)*76*u-10*u*sin(leave*PI.toFloat())+leave*22*u
                    leaf(leafShape,x,y,135f*(fall-1)+leave*157f,6.7f*u,
                        .88f*wave*smooth(7*p)*(1-leave),if(weather.day) Color(0xFFE0BA74) else tint)
                }
            }
        }
        if(!weather.wet) {
            // Dust in daylight, cool points in the evening, carried on an occasional long gust.
            repeat(if(windy) 36 else 22) { i ->
                val p=fract(t*(.022f+.02f*seed(i))+seed(71+i))
                val y=(p*1.1f-.05f)*h
                val wave=weatherFront(t,p)
                val x=fract(seed(38+i)+p*(if(windy) .98f else .37f)+.042f*sin(8*p+i))*w
                val r=(.6f+seed(i*7)*1.14f)*u
                val a=(.48f+.46f*cos(t*1.73f+i*5f))*(.29f+.55f*wave)
                drawCircle(tint,r*3.1f,Offset(x,y),a*.12f)
                drawCircle(tint,r,Offset(x,y),a)
            }
            if(!fog && (pass < 17f || windy)) repeat(if(windy) 9 else 5) { i ->
                val p=if(windy) fract(t*.079f+seed(i)) else (pass-seed(i+gust)*3.4f)/13f
                if(p in 0f..1f) {
                    val x=w*(seed(i+42+if(windy) 0 else gust)*.89f+.41f*p-.18f+.067f*sin(p*17f+i))
                    val y=h*p + u*21f*sin(p*14f+i)
                    leaf(leafShape,x,y,p*625f+i*87f,(4+seed(i)*4)*u,
                        .62f*sin(p*PI.toFloat()),if(weather.day) Color(0xFFE9C583) else tint)
                }
            }
        }
    }
}
