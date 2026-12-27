package app.houseview.client

import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun noteDraft(words:String):String? {
    val trigger=Regex("""(?i)^\s*(?:please\s+)?(?:(?:leave|make|add|post|write|take|pin|create|save|record) (?:a |an |the |family |room )*note|remind (?:everyone|me|us)|shopping list|family board)\b[.,:!\s-]*(?:that\s+)?""")
    return trigger.find(words)?.let { words.drop(it.value.length).trim().take(160) }
}

@Composable
internal fun Family(d:Display, model:HomeSnapshot) {
    var section by remember { mutableStateOf(if (d.leaving || d.locking || d.lockResult.isNotBlank()) "Leaving Check" else if(d.planDate!=null) "Planner" else "Room notes") }
    val sections=listOf("Room notes","Planner","Routines","Leaving Check","Highlights")
    Dialog(onDismissRequest={d.open("")}, properties=DialogProperties(usePlatformDefaultWidth=false)) {
        HouseTheme {
            Surface(Modifier.widthIn(max=680.dp).fillMaxWidth(.95f).heightIn(max=900.dp)
                .imePadding(), shape=RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Family",Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium)
                        TextButton({d.open("")}) { Text("Done") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()),Arrangement.spacedBy(8.dp)) {
                        sections.forEach { label ->
                            FilterChip(section==label, { section=label }, { Text(label) },enabled=!d.locking)
                        }
                    }
                    key(section) {
                        Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),
                            verticalArrangement=Arrangement.spacedBy(14.dp)) {
                            when(section) {
                                "Room notes" -> {
                                    val initial=remember { d.boardText.also { d.boardText="" } }
                                    RoomNotes(d,d.store,d.boardRoom,initial,d::refreshNotes)
                                }
                                "Planner" -> FamilyPlanner(d)
                                "Routines" -> Routines(d,model) { section=it }
                                "Highlights" -> Text(model.insights.joinToString("\n\n").ifBlank { "No recent highlights." })
                                else -> Departure(d,model)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Departure(d:Display, model:HomeSnapshot) {
    var door by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var progress by remember { mutableFloatStateOf(0f) }
    val writing=d.locking
    var refresh by remember { mutableIntStateOf(0) }
    var elapsed by remember { mutableLongStateOf(0) }
    val scope=rememberCoroutineScope()
    LaunchedEffect(refresh, writing) {
        if (writing) {door=null;return@LaunchedEffect}
        while (isActive) {
            val start=SystemClock.elapsedRealtime()
            val result=runCatching { d.family("departure") }.getOrNull()
            ensureActive()
            door=result
            do {
                elapsed=(SystemClock.elapsedRealtime()-start)/1000
                delay(1000)
            } while (elapsed<29)
        }
    }
    val seconds=door?.optInt("seconds",-1)?:-1
    val fresh=door?.optBoolean("fresh")==true && seconds>=0 && seconds+elapsed<300
    val state=door?.optString("state")?.replaceFirstChar { it.uppercase() }?:"Unknown"
    val age=when {
        seconds<0 -> "No recent report"
        seconds+elapsed<60 -> "Reported less than a minute ago"
        else -> "Reported "+((seconds+elapsed)/60)+" min ago"
    }
    Text("Front door lock",style=MaterialTheme.typography.headlineSmall)
    Text(if (fresh) state else "Unknown  ·  Last reading "+state.lowercase(),
        color=if(fresh && state=="Locked") Positive else Color(0xffffcc91),
        style=MaterialTheme.typography.titleLarge)
    Text(age+"  ·  Reports expire after five minutes.")
    if(fresh && state=="Unlocked" && !writing) {
        Surface(shape=RoundedCornerShape(24.dp),color=Selected,
            modifier=Modifier.fillMaxWidth().height(72.dp).semantics {
                contentDescription="Hold to lock the front door. Keep holding for one second after verification."
            }.pointerInput(d,d.generation) {
                awaitEachGesture {
                    val down=awaitFirstDown()
                    down.consume()
                    val hold=scope.launch {
                        try {
                            d.clearResult()
                            message="Checking the door…"
                            val ticket=d.family("prepare",JSONObject()).getString("ticket")
                            message="Keep holding to lock"
                            for (step in 1..20) { delay(53); progress=step/20f }
                            ensureActive()
                            if(!d.familyReady() || writing) return@launch
                            message=""
                            d.requestLock(ticket)
                        } catch (e:CancellationException) {
                            if(!writing) message="Cancelled."
                            throw e
                        } catch (_:Exception) {
                            message="Door status changed or unavailable. Check again."
                            door=null
                            refresh++
                        } finally { progress=0f }
                    }
                    try {
                        while(true) {
                            val c=awaitPointerEvent().changes.singleOrNull()?:break
                            val p=c.position
                            if(c.id!=down.id || !c.pressed || c.isConsumed || p.x<0 || p.y<0 ||
                                p.x>=size.width || p.y>=size.height) break
                            c.consume()
                        }
                    } finally { hold.cancel() }
                }
            }) {
            Box(contentAlignment=Alignment.Center) {
                Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(progress).background(Color(0xff926331)))
                Text("Hold to lock  ·  1 second after check")
            }
        }
    }
    val info=if(writing) "Checking the result…" else d.lockResult.ifBlank { message }
    if (info.isNotBlank()) Text(info,Modifier.semantics { liveRegion=LiveRegionMode.Polite })
    OutlinedButton({door=null;message="";d.clearResult();refresh++}, enabled=!writing) {Text("Check again")}
    HorizontalDivider()
    Text("Last reported",style=MaterialTheme.typography.titleLarge)
    model.tiles.filter { it.id in listOf("first","second","vehicle") }.forEach { tile ->
        FilledTonalButton({d.open("quick/"+tile.id)},Modifier.fillMaxWidth(),enabled=!writing && tile.id in model.actions) {
            Text(tile.label+"  ·  "+tile.value+"  ·  "+tile.detail)
        }
    }
    Text(model.condition+"  ·  "+model.temperature)
    Text("Garage door, lights and windows are unverified. Check them before leaving.")
}
