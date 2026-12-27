package app.houseview.client

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONObject
import java.math.BigDecimal

private fun JSONObject.list(key: String): List<JSONObject> {
    val data = getJSONArray(key)
    return List(data.length()) { data.getJSONObject(it) }
}

internal data class QuickChoice(val row: JSONObject, val action: JSONObject) {
    val slot = row.getString("slot")
    val operation = action.getString("quick")
    val value get() = action.optString("value").toBigDecimalOrNull()
    val temperature get() = slot == "zone" && operation in setOf("target", "heat", "cool")
    val lid get() = slot == "frunk" || slot == "trunk"

    fun step(from: BigDecimal, direction: Int): BigDecimal? {
        if (!temperature || direction !in listOf(-1, 1)) return null
        val delta = action.optString("step").toBigDecimalOrNull() ?: return null
        if (delta.signum() <= 0) return null
        val next = from + delta * direction.toBigDecimal()
        val min = action.optString("min").toBigDecimalOrNull() ?: return null
        val max = action.optString("max").toBigDecimalOrNull() ?: return null
        if (next < min || next > max) return null
        val other = row.list("actions").firstOrNull {
            it.optString("quick") == if (operation == "heat") "cool" else "heat"
        }?.optString("value")?.toBigDecimalOrNull()
        if (operation == "heat" && (other == null || next >= other)) return null
        if (operation == "cool" && (other == null || next <= other)) return null
        return next
    }

    fun request(desired: BigDecimal?) = JSONObject()
        .put("id", row.getString("id")).put("action", action.getString("id"))
        .put("value", desired?.stripTrailingZeros()?.toPlainString() ?: "")
}

// Only named hardware functions from the current gateway may appear here.
// Reject ambiguous slots, unsupported operations and offline devices.
internal fun shortcuts(records: List<JSONObject>, group: String): List<QuickChoice> {
    val slots = when (group) {
        "first", "second" -> mapOf("zone" to ("climate" to setOf("target", "heat", "cool")))
        "vehicle" -> mapOf(
            "frunk" to ("cover" to setOf("open")),
            "trunk" to ("cover" to setOf("open", "close")),
            "cabin" to ("climate" to setOf("on", "off"))
        )
        else -> return emptyList()
    }
    return slots.flatMap { (slot, spec) ->
        val row = records.singleOrNull { it.optString("group") == group && it.optString("slot") == slot }
        if (row == null || !row.optBoolean("online") || row.optString("kind") != spec.first)
            return@flatMap emptyList()
        val choices = row.list("actions").filter { it.optString("quick") in spec.second }
            .map { QuickChoice(row, it) }
        if (slot == "zone") choices.filter { it.value != null } else listOfNotNull(choices.singleOrNull())
    }
}

private fun BigDecimal.degrees() = stripTrailingZeros().toPlainString() + "°"

internal class QuickSession(
    private val group: String,
    private val scope: CoroutineScope,
    private val call: suspend (String, JSONObject?) -> JSONObject
) {
    var choices by mutableStateOf(emptyList<QuickChoice>())
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var editing by mutableStateOf<QuickChoice?>(null)
        private set
    var desired by mutableStateOf<BigDecimal?>(null)
        private set
    var sending by mutableStateOf(false)
        private set
    var armed by mutableStateOf<QuickChoice?>(null)
        private set
    private var timer: Job? = null
    private var records by mutableStateOf(emptyList<JSONObject>())

    fun state(slot: String) = records.singleOrNull {
        it.optString("group") == group && it.optString("slot") == slot && it.optBoolean("online")
    }?.optString("state")

    private suspend fun load() {
        val data = call("devices", null)
        records = data.list("devices")
        choices = shortcuts(records, group)
    }

    fun refresh() {
        if (busy || editing != null || armed != null) return
        busy = true
        status = ""
        scope.launch {
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                choices = emptyList()
                records = emptyList()
                status = "Unavailable. Tap Refresh to check again."
            } finally { busy = false }
        }
    }

    fun rotate(initial: DialTarget, next: BigDecimal) {
        if (busy || editing != null || next == initial.target) return
        busy = true
        status = "Checking…"
        scope.launch {
            try {
                load()
                val choice = choices.singleOrNull { it.operation == "target" }
                if (choice == null || dialTarget(choice.action) != initial) {
                    status = "Changed · tap dial"
                    busy = false
                    return@launch
                }
                busy = false
                editing = choice
                desired = next
                send(choice,next)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "Unavailable"
                busy = false
            }
        }
    }

    private val zone get() = records.singleOrNull {
        group in listOf("first","second") && it.optString("group")==group &&
            it.optString("slot")=="zone" && it.optBoolean("online")
    }
    private val modeAction get() = zone?.list("actions")?.singleOrNull { it.optString("label")=="Mode" }
    val currentMode get() = modeAction?.optString("value")
    val modes get() = modeAction?.optJSONArray("options")?.let { options ->
        (0 until options.length()).map { options.getString(it) }
            .filter { it in listOf("heat","cool","heat_cool","auto","off") }
    }.orEmpty()

    fun changeMode(mode: String) {
        if (busy || editing != null || mode == currentMode || mode !in modes) return
        val row=zone ?: return
        val action=modeAction ?: return
        val pick=QuickChoice(row,JSONObject(action.toString()).put("quick","mode"))
        send(pick,null,mode)
    }

    fun adjust(choice: QuickChoice, direction: Int) {
        if (busy || armed != null || choice !in choices || (editing != null && editing != choice)) return
        val next = choice.step(desired ?: choice.value ?: return, direction) ?: return
        timer?.cancel()
        if (next.compareTo(choice.value!!) == 0) {
            editing = null
            desired = null
            status = ""
            return
        }
        editing = choice
        desired = next
        status = "Setting " + next.degrees()
        timer = scope.launch {
            delay(480)
            send(choice, next)
        }
    }

    fun cancelLid() {
        if (armed != null) {
            armed = null
            timer?.cancel()
        }
    }

    fun choose(choice: QuickChoice) {
        if (busy || editing != null || armed != null || choice !in choices) return
        if (choice.slot == "cabin") send(choice, null)
    }

    fun startHold(choice: QuickChoice) {
        if (!choice.lid || busy || editing != null || armed != null || choice !in choices) return
        armed = choice
        timer = scope.launch {
            delay(1000)
            if (armed == choice && !busy && choice in choices) {
                armed = null
                send(choice, null)
            }
        }
    }

    private fun matches(choice: QuickChoice, next: BigDecimal?): Boolean {
        val now = choices.singleOrNull { it.slot == choice.slot && (!choice.temperature || it.operation == choice.operation) }
        return when {
            choice.temperature && next != null -> now?.value?.compareTo(next) == 0
            choice.slot == "cabin" -> now != null && now.operation != choice.operation
            choice.lid -> state(choice.slot) == if (choice.operation == "open") "Open" else "Closed"
            else -> false
        }
    }

    private fun send(choice: QuickChoice, next: BigDecimal?, mode: String? = null) {
        if (busy || (mode == null && choice !in choices)) return
        busy = true
        sending = true
        status = "Checking current settings…"
        scope.launch {
            var submitted = false
            try {
                val body = choice.request(next)
                if (mode != null) body.put("value",mode)
                val review = call("review", body)
                ensureActive()
                status = "Sending…"
                val ticket = JSONObject().put("review", review.getString("review"))
                submitted = true
                call("confirm", ticket)
                sending = false
                status = "Sent · waiting for a device report"
                // Only readbacks may repeat. Never retry a command, even on timeout.
                for (wait in listOf(0L, 1200L, 3000L)) {
                    delay(wait)
                    load()
                    if (if (mode != null) currentMode == mode else matches(choice, next)) {
                        status = if (next != null) "Set to " + next.degrees() else "Updated"
                        return@launch
                    }
                }
                status = "Sent · check the device before trying again."
                choices = emptyList()
                records = emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                choices = emptyList()
                records = emptyList()
                status = if (submitted) "Result uncertain. Check the device before retrying."
                         else "Settings changed or unavailable. Refresh to try again."
            } finally {
                sending = false
                desired = null
                editing = null
                busy = false
            }
        }
    }
}

@Composable internal fun QuickCard(display: Display, model: HomeSnapshot, group: String) {
    val tile = model.tiles.firstOrNull { it.id == group }
    val scope = rememberCoroutineScope()
    val session = remember(group, display.generation) {
        QuickSession(group, scope, display::control)
    }
    LaunchedEffect(session) { session.refresh() }
    LaunchedEffect(display.camera) { if(display.camera!=null) session.cancelLid() }
    LifecycleResumeEffect(session) {
        onPauseOrDispose { session.cancelLid() }
    }
    val car = group == "vehicle"
    val canLeave = !session.sending && (session.busy || session.editing == null)
    val close = {
        if (session.armed != null) session.cancelLid()
        else if (canLeave) display.open("")
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(22.dp).widthIn(max = 470.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, Hairline)
        ) {
            Column(Modifier.background(Deep)
                .verticalScroll(rememberScrollState()).padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(tile?.label.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    TextButton(onClick = close, enabled = canLeave) { Text("Done") }
                }
                if (car) {
                    val power=vehiclePower(model.raw.optJSONObject("vehiclePower"),tile?.detail)
                    VehicleArt(display.images[group], tile?.value.orEmpty(), power.charging,
                        Modifier.fillMaxWidth().height(156.dp))
                    Text(listOfNotNull(tile?.value, power.label).joinToString("  ·  "))
                    CarShortcuts(session)
                } else {
                    ClimateDial(tile?.value.orEmpty(), model.details(group).lastOrNull().orEmpty(), Modifier.size(178.dp))
                    Text("Room now  ·  " + tile?.value.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TemperatureSteps(session)
                    ModePicker(session)
                }
                if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (session.status.isNotBlank()) Text(session.status, color = MaterialTheme.colorScheme.primary)
                if (!session.busy && session.status.isEmpty() && session.choices.isEmpty() && session.modes.isEmpty())
                    Text("No quick changes available. See all controls for modes and availability.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val enabled = !session.busy && session.editing == null && session.armed == null
                    TextButton(enabled = enabled, onClick = { display.signal(); session.refresh() }) { Text("Refresh") }
                    OutlinedButton(enabled = enabled, onClick = { display.open(group) }) { Text("All controls") }
                }
            }
        }
    }
}

@Composable internal fun TemperatureSteps(session: QuickSession) {
    session.choices.filter { it.temperature }.forEach { choice ->
        val amount = (if (session.editing == choice) session.desired else choice.value) ?: return@forEach
        val label = when (choice.operation) { "heat" -> "Heat to"; "cool" -> "Cool to"; else -> "Set to" }
        val ready = !session.busy && (session.editing == null || session.editing == choice)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            StepButton("−", ready && choice.step(amount, -1) != null) { session.adjust(choice, -1) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(amount.degrees(), fontSize = 38.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold)
            }
            StepButton("+", ready && choice.step(amount, 1) != null) { session.adjust(choice, 1) }
        }
    }
}

@Composable private fun StepButton(label: String, enabled: Boolean, tap: () -> Unit) {
    FilledTonalButton(onClick = tap, enabled = enabled, modifier = Modifier.size(74.dp),
        contentPadding = PaddingValues(0.dp), shape = CircleShape) {
        Text(label, fontSize = 36.sp, lineHeight = 40.sp)
    }
}

@Composable internal fun CarShortcuts(session: QuickSession) {
    for ((slot, title) in listOf("frunk" to "Frunk", "trunk" to "Trunk", "cabin" to "Climate")) {
        val choice = session.choices.singleOrNull { it.slot == slot }
        val state = session.state(slot)
        val label = when (choice?.operation) {
            "open" -> "Open " + title.lowercase()
            "close" -> "Close trunk"
            "on" -> "Climate on"
            "off" -> "Climate off"
            else -> if (slot == "frunk" && state == "Open") "Close manually" else "Unavailable"
        }
        Surface(color = Raised, shape = RoundedCornerShape(18.dp)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    val subtitle = when {
                        choice != null && choice == session.armed -> "Release to cancel"
                        slot == "cabin" && state != null && choice == null -> "Check mode in All controls"
                        else -> state ?: "No report"
                    }
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (choice != null && choice.lid) {
                    HoldLid(session,choice,label)
                } else {
                    FilledTonalButton(enabled = choice != null && !session.busy && session.armed == null,
                        modifier = Modifier.heightIn(min = 54.dp),
                        onClick = { if (choice != null) session.choose(choice) }) { Text(label) }
                }
            }
        }
    }
}

// An uninterrupted single contact is the confirmation. A tap, leaving
// the bounds, an extra finger or removing the dialog cancels the timer.
@Composable private fun HoldLid(session: QuickSession, choice: QuickChoice, label: String) {
    val holding = session.armed == choice
    val enabled = !session.busy && (session.armed == null || holding)
    var progress by remember(choice) { mutableFloatStateOf(0f) }
    LaunchedEffect(holding) {
        progress = 0f
        if (holding) {
            val start = SystemClock.uptimeMillis()
            while (progress < 1f) {
                withFrameNanos { progress = ((SystemClock.uptimeMillis()-start)/1000f).coerceIn(0f,1f) }
            }
        }
    }
    Surface(shape = RoundedCornerShape(24.dp), color = if (enabled) Selected else Raised,
        modifier = Modifier.width(176.dp).height(64.dp)
            .semantics {
                contentDescription = label + ". Hold for one second"
                if (!enabled) disabled()
            }
            .pointerInput(choice,enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    session.startHold(choice)
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            val p = change.position
                            if (change.id != down.id || change.isConsumed || !change.pressed ||
                                p.x < 0 || p.x >= size.width || p.y < 0 || p.y >= size.height) break
                            change.consume()
                        }
                    } finally {
                        if (session.armed == choice) session.cancelLid()
                    }
                }
            }) {
        Box(contentAlignment = Alignment.Center) {
            if (holding) Box(Modifier.align(Alignment.CenterStart).fillMaxHeight()
                .fillMaxWidth(progress).background(Color(0xff8b5b2e)))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label,fontWeight = FontWeight.SemiBold)
                Text(if (holding) "Holding…" else "Hold 1 sec",style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable internal fun ModePicker(session: QuickSession) {
    val modes = session.modes
    if (modes.isEmpty()) return
    var off by remember { mutableStateOf(false) }
    val enabled = !session.busy && session.editing == null
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        for (mode in modes) {
            val label = if (mode == "heat_cool") "Auto" else mode.replaceFirstChar { it.uppercase() }
            FilterChip(selected=session.currentMode==mode, enabled=enabled, onClick={
                off = mode=="off" && session.currentMode!="off"
                if (!off) session.changeMode(mode)
            }, label={ Text(label) })
        }
    }
    if (off && enabled) Row(verticalAlignment=Alignment.CenterVertically) {
        Text("Turn system off?")
        TextButton(onClick={off=false}){Text("Cancel")}
        Button(onClick={off=false;session.changeMode("off")}){Text("Turn off")}
    }
}
