package app.houseview.client

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.ZoneId
import kotlinx.coroutines.*
import org.json.JSONObject

internal enum class Routine(val title:String) {
    Morning("Good Morning"),Leave("Leaving Home"),Movie("Movie Night"),Night("Good Night"),Away("Vacation")
}
internal fun allowedTarget(dial:DialTarget,desired:BigDecimal):Boolean =
    desired in dial.min..dial.max && (desired-dial.target).remainder(dial.step).signum()==0

internal suspend fun setRoutineZone(
    zone:String,desired:BigDecimal,call:suspend (String,JSONObject?)->JSONObject
):Boolean {
    require(zone=="first" || zone=="second")
    suspend fun read():QuickChoice {
        val rows=call("devices",null).getJSONArray("devices")
        return shortcuts(List(rows.length()) { rows.getJSONObject(it) },zone).single { it.operation=="target" }
    }
    val c=read()
    val dial=checkNotNull(dialTarget(c.action))
    require(allowedTarget(dial,desired))
    if(dial.target.compareTo(desired)==0) return true
    val ticket=call("review",c.request(desired)).getString("review")
    currentCoroutineContext().ensureActive()
    call("confirm",JSONObject().put("review",ticket))
    for(wait in listOf(800L,2000L)) {
        delay(wait)
        if(read().value?.compareTo(desired)==0)return true
    }
    return false
}

@Composable internal fun Routines(d:Display,model:HomeSnapshot,navigate:(String)->Unit) {
    val prefs=LocalContext.current.getSharedPreferences("wall_routines",0)
    var selected by remember {mutableStateOf(Routine.Morning)}
    var running by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Routine.entries.forEach { r -> FilterChip(r==selected,{selected=r},{Text(r.title)},enabled=!running) }
    }
    key(selected) {
        val prefix=selected.name+"."
        val today=wallMinute().toInstant().atZone(ZoneId.systemDefault()).toLocalDate()
        val group=model.raw.optJSONObject("music")?.optString("name").orEmpty()
        val op=if(selected==Routine.Morning) "play" else "pause"
        val zones=model.tiles.filter {it.id in listOf("first","second") && it.id in model.actions}
        val targets=remember { mutableStateMapOf<String,BigDecimal>().apply {
            for(zone in zones) prefs.getString(prefix+zone.id,null)?.toBigDecimalOrNull()?.let { put(zone.id,it) }
        } }
        var audio by remember { mutableStateOf(group.isNotBlank() && prefs.getBoolean(prefix+"audio",false)) }
        var editing by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        Text(selected.title,style=MaterialTheme.typography.headlineSmall)
        if(selected==Routine.Morning) {
            Text(model.temperature+" · "+model.condition)
            d.familyPlan.items.filter { it.occurs(today) && !it.completed(today) && it.kind!="Grocery" }.forEach {
                Text(it.line(today),color=Ice)
            }
            TextButton({d.open("");d.planner=true},enabled=!running) {Text("Today’s schedule")}
        }
        if(selected==Routine.Movie) Text("Pause the stereo before your movie. Use Devices for available media controls.")
        if(selected in listOf(Routine.Leave,Routine.Night,Routine.Away)) {
            val vehicle=model.tiles.firstOrNull {it.id=="vehicle"}
            if(vehicle!=null) Text(vehicle.label+" · "+vehicle.value+" · "+vehicle.detail)
            Text("Check windows, lights and the garage in person. Locking requires a separate hold.")
            if(selected==Routine.Away) Text("Temperature changes stay in effect until changed or superseded by a thermostat schedule.")
            OutlinedButton({navigate("Leaving Check")},enabled=!running){Text("Check front door")}
        }
        val steps=zones.mapNotNull { tile-> targets[tile.id]?.let { tile.label+" → "+it.toPlainString()+"°" } }+
            listOfNotNull(if(audio) (if(op=="play") "Resume " else "Pause ")+group else null)
        val summary=steps.joinToString("\n")
        if(summary.isNotBlank())Text(summary,style=MaterialTheme.typography.titleMedium,color=Ice)
        if(editing) {
            Text("Choose the settings to save on this wall. Anyone here can run them.")
            zones.forEach { zone ->
                val dial=dialTarget(model.raw.optJSONObject("dials")?.optJSONObject(zone.id))
                val pick=targets[zone.id]
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()) {
                    Checkbox(pick!=null,{ on->
                        if(on && dial!=null) targets[zone.id]=dial.target else targets.remove(zone.id)
                    },enabled=pick!=null || dial!=null)
                    Text(zone.label,Modifier.weight(1f))
                    if(pick!=null && dial!=null) {
                        TextButton(onClick={targets[zone.id]=pick-dial.step},enabled=allowedTarget(dial,pick-dial.step)){Text("−")}
                        Text(pick.toPlainString()+"°")
                        TextButton(onClick={targets[zone.id]=pick+dial.step},enabled=allowedTarget(dial,pick+dial.step)){Text("+")}
                    } else if(dial==null) Text("No single target",color=Muted)
                }
            }
            if(group.isNotBlank()) Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(audio,{ audio=it })
                Text((if(op=="play") "Resume current queue · " else "Pause playback · ")+group)
            }
            Button(onClick={
                val save=prefs.edit().putBoolean(prefix+"audio",audio)
                for(key in listOf("first","second"))save.putString(prefix+key,targets[key]?.toPlainString())
                save.apply()
                editing=false
                status="Routine saved on this wall."
            }) {Text("Save settings")}
        } else {
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                if(steps.isNotEmpty()) Button({confirm=true},enabled=!running) {Text("Review routine")}
                OutlinedButton({editing=true;status=""},enabled=!running) {Text("Customize")}
                TextButton({d.open("devices")},enabled=!running) {Text("Devices")}
            }
        }
        if(status.isNotBlank())Text(status)
        if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Run "+selected.title+"?")},
            text={Text(summary+"\n\nSteps run in order. If one fails, earlier changes may already be in effect.")},
            dismissButton={TextButton({confirm=false}){Text("Cancel")}},
            confirmButton={Button(onClick={
                confirm=false
                if(!running) {
                    running=true
                    status="Checking devices…"
                    scope.launch {
                        val results=mutableListOf<String>()
                        val call:suspend (String,JSONObject?)->JSONObject={ path,body ->
                            ensureActive()
                            check(d.familyReady())
                            d.control(path,body)
                        }
                        try {
                            for(tile in zones) {
                                val target=targets[tile.id] ?: continue
                                check(setRoutineZone(tile.id,target,call))
                                results+=tile.label+" confirmed"
                            }
                            if(audio) {
                                val current=d.model?.raw?.optJSONObject("music")
                                check(current?.optString("name")==group)
                                val state=current?.optString("state")
                                if(state!=(if(op=="pause") "paused" else "playing")) {
                                    check(state==if(op=="play") "paused" else "playing")
                                    stereoAction(group,op,"",call)
                                    results+="Stereo request sent. Check playback."
                                } else results+="Stereo already set"
                            }
                        } catch(e:CancellationException){throw e}
                        catch(_:Exception) {results+="Stopped. Check current settings before trying again."}
                        finally {status=results.joinToString("\n");running=false}
                    }
                }
            }) {Text("Run")}})
    }
}
