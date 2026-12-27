package app.houseview.client

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class SongMatch(val choice:String, val title:String, val detail:String)
internal typealias MusicCall = suspend (String, JSONObject?, ByteArray?) -> JSONObject

// Transcription and text both end at search(). Only the two result buttons call select().
internal class MusicRequests(
    private val scope:CoroutineScope, private val active:()->Boolean, private val call:MusicCall
) {
    var query by mutableStateOf("")
        private set
    var kind by mutableStateOf("track")
        private set
    var hits by mutableStateOf(emptyList<SongMatch>())
        private set
    var phase by mutableStateOf("")
        private set
    var note by mutableStateOf("")
    var quiet by mutableStateOf(false)
        private set
    val used=mutableStateMapOf<String,String>()
    private var mic:Voice?=null
    private var pending:Job?=null
    private var expiry:Job?=null
    val busy get()=phase.isNotEmpty()

    fun edit(value:String, category:String=kind) {
        if(busy)return
        expiry?.cancel()
        note=""
        hits=emptyList()
        used.clear()
        quiet=false
        query=value.take(160)
        kind=category
    }

    fun cancel() {
        pending?.cancel()
        pending=null
        mic?.end()
        mic=null
        phase=""
        edit(query)
    }

    fun finish() {mic?.finishTurn()}

    fun search(spoken:Boolean=false) {
        if (busy || !active() || (!spoken && query.isBlank())) return
        edit(if(spoken) "" else query)
        phase=if(spoken)"Listening" else "Searching"
        pending=scope.launch {
            val voice=if(spoken)Voice() else null
            try {
                if(voice!=null) {
                    mic=voice
                    val audio=voice.capture()
                    ensureActive()
                    phase="Transcribing"
                    val words=call("transcribe",null,audio).getString("text").trim()
                    require(words.length in 1..160)
                    query=words
                }
                ensureActive()
                if(!active())return@launch
                phase="Searching"
                val data=call("music/search",JSONObject().put("query",query.trim()).put("kind",kind),null)
                ensureActive()
                if(!active())return@launch
                kind=data.getString("kind")
                val matches=data.getJSONArray("results")
                hits=List(matches.length().coerceAtMost(6)) {
                    val item=matches.getJSONObject(it)
                    SongMatch(item.getString("choice"),item.getString("title"),item.getString("detail"))
                }
                quiet=data.optBoolean("quiet")
                if(hits.isEmpty()) note="No matches. Try a different title or category."
                else {
                    expiry=scope.launch {
                        delay(data.optInt("seconds",120).coerceIn(1,120)*1000L)
                        hits=emptyList()
                        note="Results expired. Search again to refresh."
                    }
                }
            } catch(e:CancellationException) {throw e}
              catch(_:Exception) {
                note=if(phase=="Searching") "Search unavailable. Check the title or try again."
                    else "Couldn’t hear that. Try again or type a title."
            } finally {
                voice?.end()
                if(isActive) { mic=null; phase="" }
            }
        }
    }

    fun select(hit:SongMatch, action:String) {
        if(!active() || busy || quiet || hit !in hits || hit.choice in used || action !in setOf("now","queue"))return
        used[hit.choice]="Sending…"
        phase="Sending"
        note=""
        pending=scope.launch {
            try {
                val body=JSONObject().put("choice",hit.choice).put("action",action)
                val status=call("music/select",body,null).getString("status")
                ensureActive()
                when(status) {
                    "accepted" -> used[hit.choice]=if(action=="queue") "Added to queue" else "Play requested"
                    "quiet" -> { quiet=true; used.remove(hit.choice) }
                    else -> used[hit.choice]="Check the queue before trying again."
                }
            } catch(e:CancellationException) {throw e}
              catch(_:Exception) { used[hit.choice]="Check the queue before trying again." }
            finally {if(isActive)phase=""}
        }
    }
}

@Composable internal fun MusicSearch(
    available:Boolean, active:()->Boolean, call:MusicCall, seed:String="", touch:()->Unit
) {
    val ctx=LocalContext.current
    val focus=LocalFocusManager.current
    val scope=rememberCoroutineScope()
    val s=remember {MusicRequests(scope,active,call)}
    LaunchedEffect(seed) {
        if(seed.isNotBlank() && available && active()){s.edit(seed.take(160));s.search()}
    }
    val permission=rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if(granted && active())s.search(true) else s.note="Microphone is off. Type a title to search."
    }
    LifecycleResumeEffect(s) {
        onPauseOrDispose {s.cancel()}
    }
    fun submit() { focus.clearFocus();s.search() }
    fun listen() {
        focus.clearFocus()
        touch()
        if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
            s.search(true)
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        for ((kind,label) in listOf("track" to "Songs","playlist" to "Playlists")) {
            FilterChip(selected=s.kind==kind,enabled=!s.busy,onClick={touch();s.edit(s.query,kind)},
                label={Text(label)},modifier=Modifier.heightIn(min=48.dp))
        }
    }
    OutlinedTextField(value=s.query,onValueChange={touch();s.edit(it)},enabled=!s.busy,
        label={Text(if(s.kind=="track") "Song or artist" else "Playlist name")},
        singleLine=true,modifier=Modifier.fillMaxWidth(),
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
        keyboardActions=KeyboardActions(onSearch={submit()}),
        trailingIcon={if(s.query.isNotBlank() && !s.busy)TextButton(onClick={s.edit("")}) {Text("Clear")}})
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        if(s.phase=="Listening") {
            Button(onClick=s::finish,modifier=Modifier.weight(1f).heightIn(min=54.dp)){Text("Stop and search")}
            OutlinedButton(onClick=s::cancel,modifier=Modifier.heightIn(min=54.dp)){Text("Cancel")}
        } else {
            FilledTonalButton(enabled=available && !s.busy,onClick=::listen,
                modifier=Modifier.weight(1f).heightIn(min=54.dp)){Text("Speak request")}
            Button(enabled=available && !s.busy && s.query.isNotBlank(),onClick=::submit,
                modifier=Modifier.weight(1f).heightIn(min=54.dp),
                colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF86EFAC),contentColor=Color(0xFF092E23))){
                Text("Search")
            }
        }
    }
    if(s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val hint=when {
        !available -> "The stereo group is offline."
        s.phase=="Listening" -> "Listening… Pause to search."
        s.busy -> s.phase+"…"
        s.note.isNotEmpty() -> s.note
        s.quiet -> "Quiet hours. Search again when playback is available."
        s.hits.isEmpty() -> "Try “Play Here Comes the Sun by The Beatles” or “Play my jazz playlist.”"
        else -> "Choose what to play on this group."
    }
    Text(hint,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
    for(hit in s.hits) key(hit.choice) {
        Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=Color.White.copy(alpha=.065f)) {
            Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(hit.title,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    SavePick(Pick(hit.title,s.kind,if(s.kind=="track")hit.detail.substringBefore(" · ","") else ""))
                }
                Text(hit.detail,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                val result=s.used[hit.choice]
                if(result!=null) {
                    Box(Modifier.heightIn(min=56.dp),contentAlignment=Alignment.CenterStart) {
                        Text(result,color=Color(0xFF86EFAC))
                    }
                } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                    val ready=available && !s.quiet && !s.busy
                    Button(enabled=ready,onClick={s.select(hit,"now")},modifier=Modifier.weight(1f).heightIn(min=56.dp),
                        contentPadding=PaddingValues(8.dp)){Text("Play now")}
                    OutlinedButton(enabled=ready,onClick={s.select(hit,"queue")},modifier=Modifier.weight(1f).heightIn(min=56.dp),
                        contentPadding=PaddingValues(8.dp)){Text("Add to queue")}
                }
            }
        }
    }
}
