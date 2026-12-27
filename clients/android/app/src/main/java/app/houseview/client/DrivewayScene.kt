package app.houseview.client

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*
import kotlin.math.*
import kotlin.random.Random

// The same 1080 x 608 exterior space as LivingHouse. The foundation ends at
// about 470. Keep the front contact patch at 506 even when the badge wraps.
internal const val TireLine = 506f
internal data class DrivewayFrame(val rise:Dp,val ground:Dp)
internal fun drivewayFrame(width:Dp, hero:Dp, full:Dp):DrivewayFrame {
    val foot=full*(TireLine/608f)
    val rise=maxOf(0.dp,foot-(hero+12.dp-width*.018f))
    return DrivewayFrame(rise,foot-rise-12.dp)
}

// The source plate has baked-in warm light from camera right. Elevation and
// weather change the strength and softness, never reverse those shadows.
internal data class ExteriorLight(val key:Float,val fill:Float,val warmth:Float)
internal fun exteriorLight(weather:Weather,elevation:Double?):ExteriorLight {
    val strength=when {
        !weather.day -> .06f
        weather.wet || weather.sky==Sky.Fog -> .12f
        weather.sky==Sky.Cloud -> .32f
        else -> .86f
    }
    return ExteriorLight(strength,if(weather.day) .60f+.22f*strength else .36f,
        max(strength*.5f,twilight(elevation)))
}

private fun DrawScope.shadow(x:Float,y:Float,rx:Float,ry:Float,opacity:Float) {
    val center=Offset(x,y)
    scale(1f,ry/rx,center) {
        drawCircle(Brush.radialGradient(0f to Color.Black.copy(opacity),
            .48f to Color.Black.copy(opacity*.77f),1f to Color.Transparent,
            center=center,radius=rx),rx,center)
    }
}

private fun asphalt():ImageBitmap {
    val random=Random(93)
    val pixels=IntArray(416*150) {
        val v=random.nextInt(42,145)
        android.graphics.Color.rgb(v,v+4,v+8)
    }
    return Bitmap.createBitmap(pixels,416,150,Bitmap.Config.ARGB_8888).asImageBitmap()
}

private fun DrawScope.road(texture:ImageBitmap,weather:Weather,light:ExteriorLight) {
    val lane=Path().apply {
        moveTo(1090f,455f)
        cubicTo(881f,481f,764f,468f,708f,500f)
        cubicTo(671f,525f,826f,556f,1090f,601f)
    }
    val far=when {
        !weather.day -> Color(0xff252c39)
        weather.sky==Sky.Snow -> Color(0xff99a5ac)
        weather.wet -> Color(0xff495460)
        else -> Color(0xff686969)
    }
    drawPath(lane,Color.Black.copy(.27f),style=Stroke(5f))
    drawPath(lane,if(weather.sky==Sky.Snow) Frost else Color(0xff665e48),style=Stroke(2f))
    clipPath(lane) {
        drawRect(Brush.verticalGradient(listOf(far,lerp(far,Ink,.50f)),468f,556f),size=Size(1080f,608f))
        drawImage(texture,Offset(680f,458f),alpha=if(weather.day).29f else .10f)
        // Dapple the drive in the same direction as the streaks on the lawn.
        val shade=Color(0xff061525).copy(.07f+light.key*.33f)
        drawRect(Brush.linearGradient(listOf(shade,Color.Transparent,shade,Color.Transparent,
            shade,shade,Color.Transparent),Offset(886f,467f),Offset(898f,546f)),size=Size(1080f,608f))
        if(weather.wet) {
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent,weather.light.copy(.22f),
                Color.Transparent),758f,1004f),size=Size(1080f,608f))
        }
    }
}

@Composable internal fun rememberExteriorLight(weather:Weather,model:HomeSnapshot):ExteriorLight {
    val target=exteriorLight(weather,model.raw.optJSONObject("scene")?.optDouble("elevation"))
    @Composable fun fade(value:Float)=animateFloatAsState(value,tween(4200),label="Exterior light").value
    return ExteriorLight(fade(target.key),fade(target.fill),fade(target.warmth))
}

@Composable internal fun DrivewayScene(vehicle:Bitmap?,model:HomeSnapshot,weather:Weather,
                                      light:ExteriorLight,clock:State<Float>) {
    val pavement=remember { asphalt() }
    val art=remember(vehicle) { vehicle?.let { it.asImageBitmap() to contentBounds(it) } }
    val power=vehiclePower(model.raw.optJSONObject("vehiclePower"),model.tiles.find { it.id=="vehicle" }?.detail)
    // Reduce the white studio reflections and retain blue sky fill in the blacks.
    val finish=remember(light) {
        val f=light.fill
        ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            f,0f,0f,0f,6f,
            0f,f,0f,0f,10f,
            0f,0f,f+.04f,0f,15f,
            0f,0f,0f,1f,0f
        )))
    }
    val plug=remember(art) {
        art?.second?.let { src ->
            val w=min(266f,128f*src.width/src.height).roundToInt().coerceAtLeast(1)
            val h=(w.toFloat()*src.height/src.width).roundToInt().coerceIn(1,128)
            val cable=Path().apply {
                moveTo(1033f,448f)
                cubicTo(1032f,499f,1018f,483f,878-w/2+w*.98f,TireLine-h*.675f)
            }
            IntSize(w,h) to cable
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        scale(size.width/1080f,size.height/608f,Offset.Zero) {
            road(pavement,weather,light)
            if(art!=null && plug!=null) {
                val (image,src)=art
                val (dimensions,cable)=plug
                val (w,h)=dimensions
                val x=878-w/2
                // Long cast away from the key, diffuse body occlusion, then
                // three narrow contacts at the visible tires of the alpha plate.
                shadow(852f-57*light.key,498f+8*light.key,184f,24f,.26f+light.key*.43f)
                rotate(-2.2f,Offset(867f,497f)) { shadow(867f,497f,w*.61f,18f,.79f+.16f*light.key) }
                shadow(x+w*.118f,TireLine-.052f*h,w*.10f,4.5f,.94f)
                shadow(x+w*.46f,TireLine-.013f*h,w*.11f,5f,.99f)
                shadow(x+w*.916f,TireLine-.113f*h,w*.08f,4f,.97f)
                // Restrict the warm window bounce and low side light to the car silhouette.
                val paint=drawContext.canvas
                val y=TireLine-h
                val shell=Rect(x.toFloat(),y,(x+w).toFloat(),TireLine)
                paint.saveLayer(shell,Paint())
                drawImage(image,src.topLeft,src.size,IntOffset(x,y.toInt()),IntSize(w,h),
                    colorFilter=finish,filterQuality=FilterQuality.High)
                val gleam=if(weather.day) Color(0xffffce92).copy(.035f+.18f*light.key)
                    else Color(0xffffad56).copy(.15f)
                drawRect(Brush.linearGradient(listOf(Color.Transparent,gleam,Color.Transparent),
                    Offset(x+w*.59f,y),Offset(x+w*.97f,TireLine)),shell.topLeft,shell.size,
                    blendMode=BlendMode.SrcAtop)
                paint.restore()
                if(power.connected) {
                    shadow(1031f,491f,23f,4f,.85f)
                    drawRoundRect(Brush.horizontalGradient(listOf(Color(0xff18212a),Color(0xff4c5358),
                        Color(0xff99958c)),1028f,1043f),Offset(1028f,428f),Size(15f,64f),CornerRadius(3f))
                    drawPath(cable,Color(0xff101720),style=Stroke(3.4f,cap=StrokeCap.Round))
                    drawPath(cable,Color.White.copy(.29f),style=Stroke(.9f))
                    drawRoundRect(if(power.charging) Positive else Ice,Offset(1031f,433f),
                        Size(9f,2.5f),CornerRadius(1f))
                }
            }
        }
    }
    // Keep the animation invalidation separate from the car and road.
    if(plug!=null && power.connected && power.charging) {
        val trace=remember(plug) { PathMeasure().apply { setPath(plug.second,false) } }
        Canvas(Modifier.fillMaxSize()) {
            val t=clock.value
            if(t>=0f) scale(size.width/1080f,size.height/608f,Offset.Zero) {
                drawCircle(Positive,2f,trace.getPosition(trace.length*(t*.67f%1f)))
            }
        }
    }
}
