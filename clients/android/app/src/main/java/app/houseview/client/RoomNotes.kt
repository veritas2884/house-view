package app.houseview.client

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class PinNote(val id: String, val room: String, val text: String, val type: String, val until: Long)
internal val noteRooms = listOf("Kitchen", "Entry", "Office", "Living room", "Garage", "Bedroom", "Laundry", "Lower level")

private val pinTypes = listOf("Note", "Task", "Shopping")
private const val PIN_MAX = 5
private const val PIN_CHARS = 160
private const val PIN_LIFE = 48 * 60 * 60 * 1000L
private const val PIN_DONE = "✓ " // Line prefix marking a checked-off task or shopping item.
private val pinNavy = Ink
private val pinPanel = Deep
private val pinJade = Positive
private val pinIce = Ice
private val pinBone = Frost
private val pinMuted = Muted
// A light reminder filter, not a guarantee that a note contains nothing sensitive.
private val pinSensitive = Regex("(?i)\\b(password|passcode|(pin|alarm|door|gate) code|ssn|social security|cvv)\\b|\\d(?:[ -]?\\d){10,}")

/** Exclude room_notes.xml from the app's backup and device-transfer rules to keep it on this device. */
internal class PinStore(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("room_notes", Context.MODE_PRIVATE)
    var hidden: Boolean
        get() = runCatching { prefs.getBoolean("hidden", false) }.getOrDefault(true)
        set(value) = check(prefs.edit().putBoolean("hidden", value).commit()) { "Not saved" }

    fun load(now: Long = System.currentTimeMillis()): List<PinNote> = runCatching {
        val array = JSONArray(prefs.getString("pins", "[]"))
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            PinNote(o.optString("id"), o.optString("room"), o.optString("text"), o.optString("type"),
                o.optLong("until").coerceAtMost(now + PIN_LIFE))
        }.filter { it.id.isNotBlank() && it.text.isNotBlank() && it.room in noteRooms && it.type in pinTypes && it.until > now }
            .distinctBy { it.id }.take(PIN_MAX).also {
                if (it.size != array.length()) save(it)
            }
    }.getOrDefault(emptyList())

    fun save(notes: List<PinNote>) {
        val now = System.currentTimeMillis()
        val array = JSONArray()
        notes.filter { it.until > now }.take(PIN_MAX).forEach {
            array.put(JSONObject().put("id", it.id).put("room", it.room).put("text", it.text)
                .put("type", it.type).put("until", it.until.coerceAtMost(now + PIN_LIFE)))
        }
        check(prefs.edit().putString("pins", array.toString()).commit()) { "Not saved" }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun RoomNotes(d: Display, store: PinStore, initialRoom: String, initialText: String, changed: () -> Unit) {
    val ctx = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var notes by remember(store) { mutableStateOf(store.load()) }
    var hidden by remember(store) { mutableStateOf(store.hidden) }
    var room by remember { mutableStateOf(noteRooms.first()) }
    var type by remember { mutableStateOf(pinTypes.first()) }
    var draft by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var phase by remember { mutableIntStateOf(0) } // 0 idle, 1 listening, 2 transcribing
    var turn by remember { mutableIntStateOf(0) }
    var voice by remember { mutableStateOf<Voice?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun allowed() = d.foreground && d.page == "family" && d.camera == null
    fun stop() { turn++; job?.cancel(); runCatching { voice?.end() }; voice = null; phase = 0 }
    fun listen() {
        if (phase != 0 || hidden || !allowed()) return
        val mine = ++turn
        val previous = job
        phase = 1; message = ""
        job = scope.launch {
            try {
                previous?.join()
                ensureActive()
                val v = Voice().also { voice = it }
                val pcm = v.capture()
                ensureActive()
                if (!allowed()) return@launch
                phase = 2
                val heard = if (pcm.isEmpty()) "" else d.noteText(pcm).trim()
                ensureActive()
                if (heard.isEmpty()) message = "Nothing heard. Try again or type."
                else { draft = listOf(draft.trim(), heard).filter { it.isNotEmpty() }.joinToString(" ").take(PIN_CHARS); message = "Check the draft, then tap Post." }
            } catch (e: CancellationException) {
                if (!isActive) throw e
                if (mine == turn) message = "Voice stopped. Try again or type."
            } catch (e: Exception) {
                if (mine == turn) message = "Voice is unavailable. You can type instead."
            } finally {
                if (mine == turn) { runCatching { voice?.end() }; voice = null; phase = 0 }
            }
        }
    }
    fun update(edit: (List<PinNote>) -> List<PinNote>): Boolean {
        val current = store.load()
        val next = edit(current)
        if (!allowed()) return false
        if (next != current && runCatching { store.save(next) }.isFailure) { message = "Couldn't save. Please try again."; return false }
        notes = next
        if (next != current) changed()
        return true
    }
    fun post() {
        if (phase != 0 || hidden || !allowed()) return
        val parts = if (type == "Shopping") draft.split(',', '\n') else listOf(draft.replace(Regex("\\s+"), " "))
        val text = parts.map { it.trim().trimStart('✓', ' ') }.filter { it.isNotEmpty() }.joinToString("\n")
        if (text.isEmpty()) return
        if (pinSensitive.containsMatchIn(text)) { message = "Leave out passwords, codes and account numbers."; return }
        if (store.load().size >= PIN_MAX) { message = "The board is full. Dismiss a pin first."; return }
        val pin = PinNote(UUID.randomUUID().toString(), room, text, type, System.currentTimeMillis() + PIN_LIFE)
        if (update { listOf(pin) + it }) { draft = ""; message = "Posted on this device." }
    }
    fun hide(value: Boolean) {
        if (value) stop()
        if (runCatching { store.hidden = value }.isFailure) { message = "Couldn't save. Please try again."; return }
        if (value) draft = ""
        hidden = value; message = ""; changed()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        asking = false
        message = if (ok) "Microphone ready. Tap Speak to start." else "Microphone is off. You can type instead."
    }
    fun mic() {
        if (phase == 1) { val v = voice ?: return; phase = 2; runCatching { v.finishTurn() }.onFailure { stop() }; return }
        if (phase != 0 || asking || !allowed()) return
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return listen()
        asking = true
        runCatching { permission.launch(Manifest.permission.RECORD_AUDIO) }.onFailure { asking = false; message = "Couldn't request the microphone." }
    }

    val active = allowed()
    LaunchedEffect(active) { if (!active) stop() }
    LaunchedEffect(initialRoom, initialText) {
        if (initialRoom in noteRooms) room = initialRoom
        if (!hidden && initialText.isNotBlank()) draft = initialText.trim().take(PIN_CHARS)
    }
    LaunchedEffect(store) { while (true) { delay(30_000); notes = store.load() } }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) stop() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); stop() }
    }

    Column(Modifier.fillMaxWidth().background(pinNavy, RoundedCornerShape(20.dp)).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Family notes", Modifier.weight(1f).semantics { heading() }, color = pinBone, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            TextButton({ hide(!hidden) }) { Text(if (hidden) "Show" else "Hide for guests", color = pinIce) }
        }
        if (message.isNotEmpty()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = pinIce, fontSize = 14.sp)
        if (hidden) { Text("Notes are hidden. Anyone here can show them.", color = pinMuted); return@Column }
        if (notes.isEmpty()) Text("Nothing pinned.", color = pinMuted)
        notes.filter { it.type != "Shopping" }.forEach { PinCard(it, ::update) }
        val shopping = notes.filter { it.type == "Shopping" }
        if (shopping.isNotEmpty()) Text("Shopping list", Modifier.semantics { heading() }, color = pinJade, fontWeight = FontWeight.Medium)
        shopping.forEach { PinCard(it, ::update) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pinTypes.forEach { t -> FilterChip(type == t, { type = t }, { Text(t) }, colors = FilterChipDefaults.filterChipColors(labelColor = pinMuted, selectedContainerColor = pinJade, selectedLabelColor = pinNavy)) }
        }
        Box {
            OutlinedButton({ menu = true }) { Text("Room · $room", color = pinBone) }
            DropdownMenu(menu, { menu = false }, containerColor = pinPanel) {
                noteRooms.forEach { r -> DropdownMenuItem({ Text(r, color = pinBone) }, { room = r; menu = false }) }
            }
        }
        OutlinedTextField(draft, { draft = it.take(PIN_CHARS) }, Modifier.fillMaxWidth(),
            label = { Text(if (type == "Shopping") "Items, separated by commas" else "Draft") },
            supportingText = { Text("${draft.length}/$PIN_CHARS · No passwords, codes or private details") },
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = pinBone, unfocusedTextColor = pinBone, cursorColor = pinJade,
                focusedBorderColor = pinJade, unfocusedBorderColor = pinMuted, focusedLabelColor = pinJade, unfocusedLabelColor = pinMuted,
                focusedSupportingTextColor = pinMuted, unfocusedSupportingTextColor = pinMuted))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(::mic, enabled = active && phase != 2 && !asking) { Text(listOf("Speak", "Done", "Working…")[phase], color = pinIce) }
            if (phase != 0) TextButton({ stop(); message = "Voice cancelled." }) { Text("Cancel", color = pinBone) }
            Button(::post, enabled = phase == 0 && draft.isNotBlank() && notes.size < PIN_MAX,
                colors = ButtonDefaults.buttonColors(containerColor = pinJade, contentColor = pinNavy)) { Text("Post") }
        }
        Text("${notes.size} of $PIN_MAX pins · Removed after 48 hours", color = pinMuted, fontSize = 12.sp)
    }
}

@Composable
private fun PinCard(note: PinNote, update: ((List<PinNote>) -> List<PinNote>) -> Boolean) {
    Column(Modifier.fillMaxWidth().background(pinPanel, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val hours = ((note.until - System.currentTimeMillis()) / 3_600_000L).coerceAtLeast(0)
            Text("${note.room} · ${if (hours == 0L) "under 1h" else "${hours}h"} left", Modifier.weight(1f), color = pinMuted, fontSize = 13.sp)
            TextButton({ update { all -> all.filterNot { it.id == note.id } } }) { Text(if (note.type == "Note") "Got it" else "Dismiss", color = pinIce) }
        }
        if (note.type == "Note") Text(note.text, Modifier.padding(bottom = 6.dp), color = pinBone, fontSize = 17.sp)
        else note.text.lines().forEachIndexed { index, line ->
            val done = line.startsWith(PIN_DONE)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(done, role = Role.Checkbox) { on ->
                update { all -> all.map { p -> if (p.id != note.id) p else p.copy(text = p.text.lines().mapIndexed { i, l ->
                    if (i != index) l else (if (on) PIN_DONE else "") + l.removePrefix(PIN_DONE) }.joinToString("\n")) } }
            }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Checkbox(done, null, colors = CheckboxDefaults.colors(checkedColor = pinJade, uncheckedColor = pinMuted, checkmarkColor = pinNavy))
                Text(line.removePrefix(PIN_DONE), color = if (done) pinMuted else pinBone, fontSize = 17.sp, textDecoration = if (done) TextDecoration.LineThrough else null)
            }
        }
    }
}
