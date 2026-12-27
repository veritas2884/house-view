package app.houseview.client

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import org.json.JSONObject

internal data class VehiclePower(val label:String,val connected:Boolean=false,val charging:Boolean=false)

internal fun vehiclePower(report:JSONObject?,legacy:String?):VehiclePower {
    val status=report?.optString("status") ?: legacy.orEmpty().lowercase()
    return when {
        status=="charging" -> VehiclePower("Charging",true,true)
        status=="disconnected" || report?.opt("cable")==false -> VehiclePower("Unplugged")
        report?.opt("cable")==true -> VehiclePower(when(status) {
            "complete" -> "Plugged in · Done"
            "no power" -> "Plugged in · No power"
            else -> "Plugged in"
        },true)
        status=="complete" -> VehiclePower("Complete")
        status=="no power" -> VehiclePower("No power")
        else -> VehiclePower("Status unknown")
    }
}

@Composable internal fun DrivewayCar(model:HomeSnapshot,tile:HouseTile,shown:Boolean,
                                    modifier:Modifier,open:()->Unit) {
    val power=vehiclePower(model.raw.optJSONObject("vehiclePower"),tile.detail)
    val accent=when {
        power.label.contains("No power") -> Warning
        power.charging -> Positive
        power.connected -> Ice
        else -> Frost
    }
    val age=model.raw.optJSONObject("reportAges")?.optInt("vehicle",-1)
    val battery=if(reportWarning(age)==null) tile.value else "Last "+tile.value
    val status=power.label+"  ·  "+battery
    Column(modifier.widthIn(max=258.dp).heightIn(min=52.dp)
        .semantics { contentDescription="Vehicle controls"; stateDescription=status }
        .clickable(enabled=tile.id in model.actions,role=Role.Button,onClick=open),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Bottom) {
        Column(Modifier.background(Ink.copy(.94f),CircleShape).border(1.dp,accent.copy(.65f),CircleShape)
            .padding(horizontal=10.dp,vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            if(!shown) Text(tile.label,color=Frost,fontWeight=FontWeight.SemiBold,maxLines=1)
            Row(verticalAlignment=Alignment.CenterVertically) {
                if(power.connected) Canvas(Modifier.size(18.dp)) {
                    scale(size.width/18f,size.height/18f,Offset.Zero) {
                        if(power.charging) drawPath(Path().apply {
                            moveTo(11f,0f);lineTo(2f,11f);lineTo(8f,11f)
                            lineTo(6f,18f);lineTo(16f,6f);lineTo(10f,6f);close()
                        },accent)
                        else {
                            for(i in listOf(5f,11f))drawLine(accent,Offset(i,1f),Offset(i,7f),2f)
                            drawRoundRect(accent,Offset(2f,6f),Size(12f,7f),CornerRadius(2f))
                            drawLine(accent,Offset(8f,13f),Offset(8f,17f),2f)
                        }
                    }
                }
                Text(status,color=accent,fontSize=13.sp,fontWeight=FontWeight.SemiBold,maxLines=2)
            }
        }
    }
}
