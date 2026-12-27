package app.houseview.client

import android.Manifest
import androidx.lifecycle.repeatOnLifecycle
import android.content.Intent
import org.json.JSONObject
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

class MainActivity:ComponentActivity() {
    internal lateinit var display:Display
        private set
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        display=Display(applicationContext)
        display.returnTask={ moveTaskToBack(true) }
        setContent {
            HouseTheme {
                if(display.model?.wall==true) WallHealth.Monitor(window)
                CompositionLocalProvider(LocalCoolDown provides (display.model?.wall==true && WallHealth.reduced)) {
                    Surface(Modifier.fillMaxSize(),color=Ink) { Root(display) }
                }
            }
        }
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if(intent.action!=DoorReturn.ACTION) DoorReturn.clear()
    }
    override fun onUserInteraction() {
        super.onUserInteraction()
        display.lastTouch=android.os.SystemClock.elapsedRealtime()
        display.returnAfterBell=false
    }
    override fun onStart() { super.onStart(); display.foreground=true }
    override fun onResume() {
        super.onResume()
        WallReturnService.dashboardVisible(true)
        if(intent?.action!=DoorReturn.ACTION ||
            getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) DoorReturn.clear()
        display.consumeBell()
    }
    override fun onPause() {
        WallReturnService.dashboardVisible(false)
        if(display.page in listOf("family","system"))display.open("")
        super.onPause()
    }
    override fun onStop() { display.foreground=false;display.lock();super.onStop() }
    override fun onDestroy() {display.release();super.onDestroy()}
}

private fun Display.consumeBell() {
    val current=model ?: return
    if(!foreground || !DoorReturn.claim()) return
    if(current.wall && current.cameras.any { it.slot=="door" }) {
        returnAfterBell=true
        showCamera(CameraFocus("door","doorbell"))
    }
}

@Composable private fun Root(d:Display) {
    val model=d.model
    val context=LocalContext.current
    var pending by remember { mutableStateOf<Pair<Int,Boolean>?>(null) }
    val requestMic=rememberLauncherForActivityResult(RequestPermission()) { granted ->
        val ticket=pending
        pending=null
        if(ticket!=null)d.microphoneResult(ticket.first,granted,ticket.second)
    }
    val talk:(Boolean)->Unit={continuous->
        if(pending==null && d.camera==null && d.model!=null) {
            val ticket=d.requestVoice()
            if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) {
                d.microphoneResult(ticket,true,continuous)
            } else {
                pending=ticket to continuous
                runCatching { requestMic.launch(Manifest.permission.RECORD_AUDIO) }.onFailure {
                    pending=null
                    d.microphoneResult(ticket,false,continuous)
                }
            }
        }
    }
    val openVoicePanel:()->Unit={
        if(d.camera==null && d.page!="talk") {
            d.open("talk")
            talk(false)
        }
    }
    BackHandler(enabled=model!=null && (model.wall!=true || d.page.isNotEmpty())) {if(d.page.isEmpty())d.lock() else d.open("")}
    if(model==null) Gate(d)
    else {
        val canQuick = model.wall && "devices" in model.actions
        val quick = d.page.startsWith("quick/")
        if(d.page=="twin" && canQuick) HouseView(d,model,openVoicePanel)
        else if(d.page=="system" && canQuick && model.raw.optBoolean("serverBoard")) {
            if(d.camera==null) key(d.generation) { ServerBoard(d,model) }
        }
        else if(d.page.isEmpty() || quick || d.page=="music" || d.page=="talk" || d.page=="family") {
            Dashboard(d,model,d.images["exterior"],d.images["vehicle"]) { key ->
                when {
                    key=="family" -> d.board()
                    key=="voice" -> openVoicePanel()
                    canQuick && key in listOf("first","second","vehicle") -> d.open("quick/"+key)
                    else -> d.open(key)
                }
            }
            if(d.page=="talk") TalkOverlay(d,talk)
            if(d.page=="music" && canQuick) MusicCard(d,model.raw.optJSONObject("music"))
            if(d.page=="family" && canQuick) Family(d,model)
            if(quick && canQuick) QuickCard(d,model,d.page.removePrefix("quick/"))
        } else Details(d,model)
        if(d.notice.isNotEmpty()) AlertDialog(onDismissRequest={d.notice=""},title={Text("House update")},
            text={Column {
                Text(d.notice)
                if(d.opted && "ask" in model.actions)Button(onClick={
                    val question=if(d.notice=="charger") "How is charging?" else "How are my backups?"
                    d.notice=""
                    d.open("talk")
                    d.ask(typed=question,readAloud=true)
                }) {Text("Answer locally")}
            }},confirmButton={TextButton(onClick={
                if(d.notice.startsWith("Lock ")) d.board(checkDoor=true)
                else d.open(if(d.notice=="charger")"vehicle" else "system")
                d.notice=""
            }){Text("Review")}},dismissButton={TextButton(onClick={d.notice=""}){Text("Dismiss")}})
        LaunchedEffect(model) { d.consumeBell() }
        d.camera?.let { focus -> key(focus) {
            if(d.floating) MiniCamera(d,focus.slot) else CameraDialog(d,focus)
        } }
    }
}

@Composable private fun Gate(d:Display) {
    val context=LocalContext.current
    // onStop can lock while the setup screen is still composed.
    var secret by remember(d.paired, d.generation) { mutableStateOf("") }
    var forget by remember(d.generation) {mutableStateOf(false)}
    val choose=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)runCatching {
            val ticket=context.contentResolver.openInputStream(uri)!!.bufferedReader().use {
                val buffer=CharArray(512)
                val count=it.read(buffer)
                require(count in 1..511)
                String(buffer,0,count)
            }
            d.pair(ticket)
        }.onFailure { d.status="Choose a House View invitation." }
    }
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(d.paired,lifecycle) {
        if(d.paired) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            var failures=0
            while(true) {
                d.refresh()
                val wait=when {
                    d.busy -> 4000L
                    d.weather==null -> retryMillis(failures++)
                    d.wall==true -> 8000L
                    else -> 120000L
                }
                delay(wait)
            }
        }
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),contentAlignment=Alignment.Center) {
        Column(Modifier.widthIn(max=550.dp).verticalScroll(rememberScrollState()).padding(30.dp),
            verticalArrangement=Arrangement.spacedBy(20.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            if (d.paired) {
                OfflineClock(d)
            } else {
                Text("House View",style=MaterialTheme.typography.displayMedium)
                Text("Pair this screen with your home computer using a one-use invitation.")
                OutlinedButton(onClick={
                    secret=""
                    val data=context.assets.open("Birch.json").bufferedReader().use {it.readText()}
                    d.model=HomeSnapshot(JSONObject(data))
                },enabled=!d.busy){Text("Explore a sample home")}
                Button(onClick={choose.launch(arrayOf("*/*"))},enabled=!d.busy){Text("Choose invitation file")}
            }
            if(!d.paired || d.wall==false) {
            OutlinedTextField(secret,{secret=if(d.paired) it.filter(Char::isDigit).take(12) else it.take(512)},
                Modifier.fillMaxWidth(),singleLine=true,visualTransformation=PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=if(d.paired)KeyboardType.NumberPassword else KeyboardType.Password),
                label={Text(if(d.paired)"Screen PIN" else "Paste private invitation")})
            Button(onClick={if(d.paired)d.unlock(secret) else d.pair(secret);secret=""},enabled=!d.busy && secret.length>=6) {
                Text(if(d.paired)"Unlock" else "Pair screen")
            }
            if(d.paired)TextButton(onClick={forget=true}){Text("Forget this display")}
            }
            if(d.busy || (d.paired && d.wall==null))CircularProgressIndicator()
            if(d.status.isNotEmpty())Text(d.status)
        }
    }
    if(forget) AlertDialog(onDismissRequest={forget=false},title={Text("Forget this screen?")},
        text={Text("A new invitation will be required. Revoke lost displays on the gateway.")},
        confirmButton={Button(onClick={forget=false;d.forget()}){Text("Forget")}},
        dismissButton={TextButton(onClick={forget=false}){Text("Cancel")}})
}

@Composable private fun Details(d:Display,m:HomeSnapshot) {
    val context=LocalContext.current
    val key=d.page
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Button(onClick={d.open("")}) {Text("Home")}
            if(!m.wall) Button(onClick={d.lock()}) {Text("Lock")}
            else if(key!="devices" && "devices" in m.actions) Button(onClick={d.open("devices")}) {Text("Devices")}
        }
        when {
            key=="devices" && "devices" in m.actions -> {
                if (m.wall) { ReturnSettings();StatusLine() }
                ControlPanel(d,"")
            }
            key=="floors" -> {
                Text("Floors",style=MaterialTheme.typography.headlineLarge)
                m.floors.indices.reversed().forEach { i ->
                    Card(onClick={d.open("floor"+i)},modifier=Modifier.fillMaxWidth()) {
                        Text(m.floors[i],Modifier.padding(16.dp),style=MaterialTheme.typography.titleLarge)
                        d.images["floor"+i]?.let {Image(it.asImageBitmap(),m.floors[i],Modifier.fillMaxWidth().heightIn(max=230.dp))}
                    }
                }
            }
            key.startsWith("floor") -> {
                val i=key.removePrefix("floor").toInt()
                TextButton(onClick={d.open("floors")}) {Text("All floors")}
                Text(m.floors[i],style=MaterialTheme.typography.headlineLarge)
                d.images[key]?.let {img->
                    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(img.width.toFloat()/img.height)) {
                        Image(img.asImageBitmap(),m.floors[i],Modifier.fillMaxSize())
                        val marker=m.pins.getOrNull(i)
                        val tile=m.tiles.firstOrNull {it.id==marker?.zone}
                        if(marker!=null && tile!=null) {
                            val w=constraints.maxWidth
                            val h=constraints.maxHeight
                            Button(onClick={d.open(tile.id)},modifier=Modifier.offset {
                                IntOffset((w*marker.x/100).toInt()-46.dp.roundToPx(),(h*marker.y/100).toInt()-24.dp.roundToPx())
                            }.width(92.dp),contentPadding=PaddingValues(4.dp)){Text(tile.value)}
                        }
                    }
                }
            }
            else -> {
                Text(m.tiles.firstOrNull {it.id==key}?.label.orEmpty(),style=MaterialTheme.typography.headlineLarge)
                val selected=m.tiles.firstOrNull {it.id==key}
                if(selected!=null && key in listOf("first","second")) ClimateDial(selected.value,m.details(key).lastOrNull().orEmpty(),Modifier.size(160.dp).align(Alignment.CenterHorizontally))
                if(selected!=null && key=="vehicle") VehicleArt(d.images["vehicle"],selected.value,selected.detail.equals("Charging",true),Modifier.fillMaxWidth().height(190.dp))
                m.details(key).forEach {Text(it,style=MaterialTheme.typography.titleLarge)}
                if(key=="system" && m.canReceive) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Local updates while unlocked",Modifier.weight(1f))
                        Switch(d.opted,{d.opted=it;d.signal(if(it)"allow-local-calls" else "mute")})
                    }
                }
                val uri=Uri.parse(m.controlURL)
                if("devices" in m.actions && key!="system") {
                    key(key) {ControlPanel(d,key)}
                } else if(key!="system" && uri.scheme in listOf("http","https")) Button(onClick={
                    runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,uri))}
                        .onFailure {d.notice="Open your signed-in Home Assistant dashboard on another screen."}
                }){Text("Controls in Home Assistant")}
            }
        }
    }
}

@Composable internal fun TalkOverlay(d:Display,talk:(Boolean)->Unit) {
    val listening=d.phase=="Listening"
    val idle=d.phase.isEmpty()
    val typing=d.typing
    val focus=remember { FocusRequester() }
    val keyboard=LocalFocusManager.current
    var draft by remember { mutableStateOf("") }
    fun send() {
        if(!d.typing || d.phase.isNotEmpty() || draft.isBlank())return
        if(d.ask(typed=draft.trim())) {
            keyboard.clearFocus()
            draft=""
        }
    }
    LaunchedEffect(d.phase,d.answer,typing) {
        if(!typing && idle && d.answer.isNotEmpty()) {
            delay(if(d.panel!=null)45000 else 12000)
            if(d.page=="talk" && d.phase.isEmpty() && !d.typing)d.open("")
        }
    }
    AlertDialog(onDismissRequest={d.open("")},
        title={
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)){
                if(!idle) CircularProgressIndicator(modifier=Modifier.size(23.dp),strokeWidth=3.dp)
                Text(if(idle)"Voice" else d.phase,Modifier.weight(1f))
                FilledTonalButton(onClick={
                    if(typing){ keyboard.clearFocus();talk(false) } else d.typeInstead()
                }) { Text(if(typing)"Talk" else "Type") }
            }
        },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(listening) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Pause to send, or tap Stop and send.")
                }
                if(d.question.isNotEmpty())Text(d.question,color=MaterialTheme.colorScheme.onSurfaceVariant)
                d.model?.let { VisualAnswer(d,it) }
                if(d.answer.isNotEmpty())Text(d.answer,style=MaterialTheme.typography.titleMedium)
                if(d.source.isNotEmpty())Text(d.source,color=MaterialTheme.colorScheme.primary)
                if(typing) {
                    OutlinedTextField(
                        value=draft,onValueChange={draft=it.take(800);d.signal()},
                        modifier=Modifier.fillMaxWidth().focusRequester(focus),
                        label={Text("Ask a question")},maxLines=4,
                        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                        keyboardActions=KeyboardActions(onSend={send()})
                    )
                    LaunchedEffect(Unit) { focus.requestFocus() }
                }
                if(d.model?.raw?.optBoolean("world")==true)Text("Public questions can use web search.",style=MaterialTheme.typography.labelMedium)
            }
        },
        confirmButton={
            if(typing)Button(onClick=::send,enabled=idle && draft.isNotBlank()){Text("Send")}
            else if(listening)Button(onClick=d::finishTurn){Text("Stop and send")}
            else if(idle)Button(onClick={talk(false)}){Text("Ask again")}
        },
        dismissButton={
            Row(verticalAlignment=Alignment.CenterVertically) {
                if(idle && !typing)TextButton(onClick={talk(true)}){Text("Start conversation")}
                TextButton(onClick={d.open("")}){Text(if(idle)"Done" else if(d.phase=="Speaking")"Stop" else "Cancel")}
            }
        })
}
