package app.houseview.client

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*
import kotlin.random.Random

// Grow the near field from overlapping, progressively larger patches of the pictured lawn.
// Match the bottom pixel row exactly at the join. Never pull house pixels into the foreground.
internal fun extendLawn(source: IntArray, w: Int, h: Int, height: Int): IntArray {
    require(w > 0 && h > 0 && source.size == w*h && height > 0)
    val result = IntArray(w*height)
    val random = Random(1827)
    val pitch = max(1, h/2)
    val patches = IntArray(height/pitch+3) { random.nextInt(w) }
    fun mirror(n:Int, span:Int):Int {
        val p = Math.floorMod(n, 2*span)
        return if (p < span) p else 2*span-1-p
    }
    // Cross-fade adjoining strips along a rippled boundary instead of mirroring a whole lawn.
    val bend = FloatArray(w) { h*(.12f*sin(it*17f/w) + .05f*sin(it*31f/w)) }
    for (y in 0 until height) {
        val depth = y.toFloat()/height
        val scale = 1f/(1f + 1.2f*depth)
        val advance = height*ln(1f+depth*1.2f)/1.2f
        val band = (advance/pitch).toInt()
        val t = advance/pitch - band
        val ripple = sin(t*PI.toFloat())/h
        val drift = sin(advance/h*1.53f)*h*.33f
        val fade = (advance/h).coerceAtMost(1f)
        for (x in 0 until w) {
            val u = ((x-w*.5f)*scale + w*.5f + drift).roundToInt()
            val dy = (bend[x]*fade).roundToInt()
            val i = mirror((advance*.84f).toInt()+dy,h)
            val j = mirror((advance*1.13f).toInt()-dy,h)
            val even = band%2==0
            val a = source[(h-1-(if(even) i else j))*w+mirror(u+patches[band],w)]
            val b = source[(h-1-(if(even) j else i))*w+mirror(u+patches[band+1],w)]
            val f = (t+bend[x]*ripple).coerceIn(0f,1f)
            val mix = (f*f*(3-2*f)*256).toInt()
            val patch = blendGrass(a,b,mix)
            result[y*w+x] = if (fade<1f) blendGrass(source[(h-i-1)*w+x],patch,(fade*256).toInt()) else patch
        }
    }
    return result
}

private fun blendGrass(a:Int,b:Int,weight:Int):Int {
    val inv = 256-weight
    val rb = ((a and 0xff00ff)*inv + (b and 0xff00ff)*weight) ushr 8
    val g = ((a and 0xff00)*inv + (b and 0xff00)*weight) ushr 8
    return (0xff000000.toInt() or (rb and 0xff00ff) or (g and 0xff00))
}

private fun lawn(photo:Bitmap, aspect:Float): Bitmap {
    val strip = max(1,photo.height*17/100)
    val w = minOf(864,photo.width)
    val h = max(1,strip*w/photo.width)
    val out = (w*aspect).roundToInt().coerceIn(1,2048)
    val sample = Bitmap.createScaledBitmap(Bitmap.createBitmap(photo,0,photo.height-strip,photo.width,strip),w,h,true)
    val src = IntArray(w*h)
    sample.getPixels(src,0,w,0,0,w,h)
    return Bitmap.createBitmap(extendLawn(src,w,h,out),w,out,Bitmap.Config.ARGB_8888)
}

internal enum class Ledge { Tile, Button, Camera, Calendar, Date }
internal data class SurfaceEdge(val rect:Rect,val kind:Ledge)
internal class WallBounds {
    var origin by mutableStateOf(Offset.Zero)
    val surfaces = mutableStateMapOf<Any,SurfaceEdge>()
}
private val LocalBounds = staticCompositionLocalOf<WallBounds?> { null }

@Composable internal fun Modifier.catchWeather(kind:Ledge):Modifier {
    val bounds = LocalBounds.current ?: return this
    val token = remember { Any() }
    DisposableEffect(bounds,token) { onDispose { bounds.surfaces.remove(token) } }
    return onGloballyPositioned {
        bounds.surfaces[token] = SurfaceEdge(it.boundsInRoot(),kind)
    }
}

@Composable internal fun WallLandscape(
    model:HomeSnapshot, photo:Bitmap?, vehicle:Bitmap?, heroHeight:Dp, running:Boolean, display:Display, ambient:Boolean, wake:()->Unit, content:@Composable (Boolean,Dp)->Unit
) {
    val projected=model.raw.optJSONObject("scene")?.optString("car")
    val parked by produceState(false,display.generation,projected,running,ambient) {
        if(projected!="unknown") value=projected=="home"
        if(projected=="unknown" && running && !ambient) {
            while(true) {
                value=try { display.parked() } catch(e:CancellationException) { throw e } catch(_:Exception) { false }
                kotlinx.coroutines.delay(120000)
            }
        }
    }
    val bounds = remember { WallBounds() }
    val weather = remember(model.condition,model.day,model.particles) {
        wallWeather(model.condition,model.day,model.particles)
    }
    val clock = weatherTime(running,weather)
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().onGloballyPositioned {
        bounds.origin = it.boundsInRoot().topLeft
    }) {
        val scene=model.raw.has("scene") && model.tiles.any { it.id=="vehicle" }
        val full = maxWidth*(photo?.let { it.height.toFloat()/it.width } ?: (608f/1080f))
        val frame=drivewayFrame(maxWidth,heroHeight,full)
        val shown=scene && parked && vehicle!=null && photo!=null
        if (photo!=null) {
            val offset = if(scene) frame.rise else minOf(full*.055f, maxOf(full-maxHeight*.30f, 0.dp))
            val horizon = full - offset
            val light=rememberExteriorLight(weather,model)
            val depth = maxHeight-horizon
            if (depth.value>0f) {
                val aspect = depth/maxWidth
                key(photo,aspect) {
                    val field by produceState<Bitmap?>(null) {
                        value = withContext(Dispatchers.Default) { lawn(photo,aspect) }
                    }
                    field?.let {
                        Image(it.asImageBitmap(),null,Modifier.offset(y=horizon).fillMaxWidth().height(depth),
                            contentScale=ContentScale.FillBounds)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(full).offset(y=-offset)) {
                androidx.compose.animation.Crossfade(photo,
                    animationSpec=androidx.compose.animation.core.tween(4200),label="Daylight") { exterior ->
                    Image(exterior.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
                }
                if(model.raw.has("scene")) LivingHouse(model,clock)
                if(scene) DrivewayScene(if(shown) vehicle else null,model,weather,light,clock)
                if (weather.wet && model.particles.isNotEmpty() && running) MappedSky(model.particles,model.snow,clock)
            }
            Canvas(Modifier.fillMaxSize()) {
                // Carry the same light down onto the extended lawn.
                if(scene) drawRect(Brush.linearGradient(listOf(Color(0xff233755).copy(.16f),Color.Transparent,
                    Color(0xffffc37c).copy(light.warmth*.16f)),Offset(0f,full.toPx()*.85f-offset.toPx()),
                    Offset(size.width,full.toPx()*.54f-offset.toPx())))
                val join = (horizon.toPx()/size.height).coerceIn(.1f,.86f)
                drawRect(Brush.verticalGradient(
                    0f to Ink.copy(.64f), join*.39f to Color.Transparent,
                    join*.79f to Color.Transparent, join to Ink.copy(.13f), 1f to Ink.copy(.20f)))
                val hero = heroHeight.toPx()
                drawRect(Brush.radialGradient(listOf(Ink.copy(.84f), Color.Transparent),
                    center=Offset(size.width*.057f,hero*.93f),radius=hero*.58f))
                drawRect(Brush.radialGradient(listOf(Ink.copy(.46f), Color.Transparent),
                    center=Offset(size.width*.91f,hero*.17f),radius=hero*.46f))
            }
        }
        Meadow(weather,clock)
        if(ambient) NightClock(model,wake)
        else CompositionLocalProvider(LocalBounds provides bounds) { content(shown,frame.ground) }
        if (running && !ambient) WeatherEdges(weather,clock,bounds)
    }
}
