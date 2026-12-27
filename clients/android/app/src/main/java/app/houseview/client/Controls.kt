package app.houseview.client

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.math.RoundingMode

private fun JSONObject.items(name: String): List<JSONObject> {
    val array=getJSONArray(name)
    return List(array.length()) { array.getJSONObject(it) }
}

@Composable
fun ControlPanel(display: Display, group: String) {
    val scope=rememberCoroutineScope()
    var records by remember { mutableStateOf(emptyList<JSONObject>()) }
    var busy by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<JSONObject?>(null) }
    var status by remember { mutableStateOf("") }
    var limit by remember(query,category) { mutableIntStateOf(18) }
    fun send(route: String, body: JSONObject?=null) {
        if(busy)return
        busy=true
        status=""
        scope.launch {
            try {
                val response=display.control(route,body)
                when(route) {
                    "devices" -> records=response.items("devices")
                    "review" -> review=response
                    "confirm" -> {
                        status=response.getString("message")
                        records=emptyList()
                        records=display.control("devices").items("devices")
                    }
                }
            } catch(e: CancellationException) { throw e }
            catch(_:Exception) {
                status=when(route) {
                    "review" -> "Review unavailable. Refresh to check the latest settings and limits."
                    "confirm" -> "Result uncertain. Refresh and check the device before trying again."
                    else -> "Device information unavailable. Try refreshing."
                }
            } finally { busy=false }
        }
    }
    LaunchedEffect(group){send("devices")}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(if(group.isEmpty())"Devices" else "Controls", Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium)
            TextButton(onClick={send("devices")},enabled=!busy){ Text("Refresh") }
        }
        if(group.isEmpty()) {
            OutlinedTextField(query,{query=it.take(80);display.signal()},Modifier.fillMaxWidth(),
                singleLine=true,label={Text("Search by room or device")})
            val categories=records.map {it.getString("kind")}.distinct().sorted()
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                (listOf("")+categories).forEach { kind ->
                    FilterChip(selected=category==kind,onClick={category=kind;display.signal()},
                        label={Text(kind.ifEmpty {"All"}.replace('_',' ').replaceFirstChar {it.uppercase()})})
                }
            }
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(status.isNotEmpty()) Text(status, color=MaterialTheme.colorScheme.primary)
        val visible=records.filter { row ->
            (group.isEmpty() || group==row.getString("group")) &&
            (category.isEmpty() || category==row.getString("kind")) &&
            listOf("name","area","kind").any { row.getString(it).contains(query.trim(),true) }
        }
        if(!busy && visible.isEmpty() && status.isEmpty())Text("No matching devices")
        visible.take(limit).forEach {row ->
            key(row.getString("id")) {
                ControlRow(row,group.isNotEmpty() && (group!="vehicle" || row.getString("kind")=="climate"),busy,display::signal) {action,value ->
                    send("review",JSONObject().put("id",row.getString("id")).put("action",action).put("value",value))
                }
            }
        }
        if(visible.size>limit)OutlinedButton(onClick={limit+=18;display.signal()}){ Text("Show more · "+(visible.size-limit)) }
    }
    review?.let {pending->
        LaunchedEffect(pending) {
            delay(29000)
            review=null
            status="Review expired. Nothing sent."
        }
        AlertDialog(onDismissRequest={review=null},
            title={Text("Confirm device action")},
            text={Text(pending.getString("summary")+"\n\nThis will operate the device now.")},
            confirmButton={Button(onClick={
                if(review===pending) {
                    review=null
                    send("confirm",JSONObject().put("review",pending.getString("review")))
                }
            },enabled=!busy){Text("Confirm")}},
            dismissButton={TextButton(onClick={review=null}){Text("Cancel")}})
    }
}

@Composable
internal fun ControlRow(row:JSONObject,initial:Boolean,busy:Boolean,activity:(String)->Unit,review:(String,String)->Unit) {
    var open by remember {mutableStateOf(initial)}
    val online=row.getBoolean("online")
    val actions=row.items("actions")
    Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(onClick={open=!open;activity("activity")},modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(row.getString("name"),style=MaterialTheme.typography.titleMedium)
                    Text(listOf(row.getString("area"),row.getString("kind").replace('_',' ')).filter {it.isNotBlank()}.joinToString(" · "),
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if(online)row.getString("state") else "Unavailable",Modifier.widthIn(max=160.dp))
                Text(if(open)"  −" else "  +")
            }
            if(open && online) {
                if(actions.isEmpty()) Text("Status only")
                actions.forEach { a ->
                    val options=a.getJSONArray("options")
                    val id=a.getString("id")
                    val label=a.getString("label")
                    when {
                        options.length()>0 -> {
                            Text(label,style=MaterialTheme.typography.titleSmall)
                            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                for(i in 0 until options.length()){
                                    val option=options.getString(i)
                                    FilterChip(selected=option==a.optString("value"),onClick={review(id,option)},enabled=!busy,
                                        label={Text(option.replace('_',' ').replaceFirstChar{it.uppercase()})})
                                }
                            }
                        }
                        a.has("min") -> {
                            val low=a.get("min").toString().toBigDecimal()
                            val high=a.get("max").toString().toBigDecimal()
                            val step=a.get("step").toString().toBigDecimal()
                            var value by remember(id,a.optString("value")){
                                val v=(a.optString("value").toBigDecimalOrNull()?:low).coerceIn(low,high)
                                mutableStateOf(low+(v-low).divide(step,0,RoundingMode.HALF_UP)*step)
                            }
                            Text(label+"  ·  "+value.stripTrailingZeros().toPlainString(),style=MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                FilledTonalButton(enabled=!busy && value-step>=low,onClick={value-=step;activity("activity")}){Text("−")}
                                FilledTonalButton(enabled=!busy && value+step<=high,onClick={value+=step;activity("activity")}){Text("+")}
                                Button(enabled=!busy && value in low..high,onClick={review(id,value.stripTrailingZeros().toPlainString())}){Text("Review")}
                            }
                        }
                        else -> OutlinedButton(onClick={review(id,"")},enabled=!busy){Text(label+"…")}
                    }
                }
            }
        }
    }
}
