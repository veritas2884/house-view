package app.houseview.client

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import org.json.JSONObject
import java.math.BigDecimal
import kotlin.math.*

internal data class DialTarget(
    val target: BigDecimal, val min: BigDecimal, val max: BigDecimal, val step: BigDecimal
) {
    fun preview(degrees: Double): BigDecimal {
        val ticks = (degrees / 15.0).toInt()
        return (target + step * ticks.toBigDecimal()).coerceIn(min,max)
    }
}

internal fun dialTarget(action: JSONObject?): DialTarget? {
    if (action == null) return null
    return runCatching {
        fun number(key: String) = action.get(key).toString().toBigDecimal().stripTrailingZeros()
        val target=DialTarget(number("value"),number("min"),number("max"),number("step"))
        require(target.step.signum()>0 && target.target in target.min..target.max)
        target
    }.getOrNull()
}

internal fun angleChange(previous: Double, next: Double) = (next - previous + 540.0) % 360.0 - 180.0

@Composable internal fun RotaryDial(
    reading: String, activity: String, dial: DialTarget, session: QuickSession,
    modifier: Modifier, touch: () -> Unit
) {
    var preview by remember(dial) { mutableStateOf<BigDecimal?>(null) }
    val number = preview ?: session.desired
    val face = number?.let { it.stripTrailingZeros().toPlainString()+"°" } ?: reading
    ClimateDial(face, activity, modifier.pointerInput(dial,session,session.busy) {
        if (session.busy) return@pointerInput
        val center=Offset(size.width/2f,size.height/2f)
        val radius=min(center.x,center.y)
        fun angle(p: Offset) = Math.toDegrees(atan2(p.y.toDouble(),p.x.toDouble()))
        awaitEachGesture {
            val start=awaitFirstDown()
            val initial=start.position-center
            if (initial.getDistance() !in radius*.32f..radius*1.08f) return@awaitEachGesture
            var last=angle(initial)
            var total=0.0
            var rotating=false
            try {
                while(true) {
                    val change=awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id!=start.id || change.isConsumed) break
                    val p=change.position-center
                    if (p.getDistance() !in radius*.28f..radius*1.45f) break
                    if (!change.pressed) {
                        if (rotating) {
                            change.consume()
                            preview?.let { session.rotate(dial,it) }
                        }
                        break
                    }
                    val next=angle(p)
                    val delta=angleChange(last,next)
                    if(abs(delta)>90.0) break
                    total+=delta
                    last=next
                    if (!rotating && abs(total)>=15.0 &&
                        (change.position-start.position).getDistance()>=viewConfiguration.touchSlop) {
                        rotating=true
                        touch()
                    }
                    if (rotating) {
                        change.consume()
                        preview=dial.preview(total)
                    }
                }
            } finally { preview=null }
        }
    })
}
