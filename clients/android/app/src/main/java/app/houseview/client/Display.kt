package app.houseview.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.json.JSONObject

class Display(context:Context) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate+SupervisorJob())
    private val vault = Vault(context)
    internal val memory=WeatherMemory(context)
    private var lastData=0L
    private val wallProfile = context.applicationContext
    private var gateway = vault.load()
    var paired by mutableStateOf(gateway != null)
    var weather by mutableStateOf<HomeSnapshot?>(null)
    var model by mutableStateOf<HomeSnapshot?>(null)
    var camera by mutableStateOf<CameraFocus?>(null)
    internal var floating by mutableStateOf(false)
    internal var returnAfterBell=false
    internal var returnTask:(()->Unit)?=null
    private var dismissCamera: Job? = null

    fun showCamera(focus: CameraFocus?) {
        dismissCamera?.cancel()
        floating=false
        camera=focus
        if(focus==null && returnAfterBell) {
            returnAfterBell=false
            if(foreground) returnTask?.invoke()
        }
        if(focus?.reason!=null) {
            if(page in listOf("talk","music","family","twin"))open("")
            dismissCamera=scope.launch {
                delay(30_000)
                if (camera===focus) showCamera(null)
            }
        }
    }

    fun keepCamera() { dismissCamera?.cancel();returnAfterBell=false }
    fun media(slot:String):Gateway {
        check(model?.cameras?.any{it.slot==slot}==true)
        return checkNotNull(gateway)
    }

    internal var planner by mutableStateOf(false)

    internal suspend fun parked():Boolean {
        val stamp=generation
        if(!foreground || model?.wall!=true || page.isNotEmpty() || gateway==null) return false
        val report=checkNotNull(gateway).json("family/readings")
        return stamp==generation && foreground && page.isEmpty() && report.optString("car")=="home"
    }

    internal suspend fun serverData(path:String):ByteArray {
        val stamp=generation
        fun ready() = stamp==generation && foreground && page=="system" && camera==null &&
            model?.wall==true && model?.raw?.optBoolean("serverBoard")==true
        check(ready() && (path=="board" || path=="board/history" || Regex("board/art/[0-9a-f]{16}\\.jpg").matches(path)))
        val bytes=checkNotNull(gateway).data(path)
        check(ready())
        return bytes
    }

    internal suspend fun recentReports():JSONObject {
        val stamp=generation
        check(foreground && model?.wall==true && page=="twin")
        val data=checkNotNull(gateway).json("family/readings")
        check(stamp==generation && foreground && page=="twin")
        return data
    }

    internal suspend fun shape():HouseShape {
        val stamp=generation
        check(foreground && model?.wall==true && page=="twin" && camera==null)
        val g=checkNotNull(gateway)
        val shape=withContext(Dispatchers.Default) { houseShape(g.json("family/model")) }
        check(foreground && stamp==generation && page=="twin" && camera==null)
        return shape
    }

    internal val familyPlan=FamilyPlan(context)
    internal var planDate:java.time.LocalDate?=null
    internal val store=PinStore(context)
    internal var pins by mutableStateOf(emptyList<PinNote>())
    internal var boardRoom=""
    internal var boardText=""
    internal var leaving=false
    internal var locking by mutableStateOf(false)
        private set
    internal var lockResult by mutableStateOf("")
        private set

    internal fun requestLock(ticket:String) {
        if(!familyReady() || locking) return
        locking=true
        lockResult=""
        val stamp=generation
        scope.launch {
            try {
                val response=checkNotNull(gateway).json("family/lock",JSONObject().put("ticket",ticket))
                if(stamp==generation && response.optBoolean("verified")) lockResult="Lock confirmed."
            } catch (_:Exception) {
                // Never re-issue a command after uncertain delivery.
            } finally {
                if(lockResult.isBlank()) lockResult="Lock unverified. Check the door before leaving."
                locking=false
                if(stamp==generation && page!="family") notice=lockResult
            }
        }
    }

    internal fun clearResult() { if(!locking)lockResult="" }

    internal var outlook by mutableStateOf<JSONObject?>(null)

    internal fun refreshNotes() {
        pins=if(model?.wall==true) store.load().takeUnless { store.hidden }.orEmpty() else emptyList()
    }

    internal fun board(room:String="", draft:String="", checkDoor:Boolean=false) {
        if(model?.wall!=true || camera!=null || !foreground || page=="family")return
        planDate=null
        boardRoom=room
        boardText=if(store.hidden) "" else draft
        leaving=checkDoor
        open("family")
    }

    internal fun familyReady()=foreground && model?.wall==true && page=="family" && camera==null

    internal suspend fun noteText(pcm:ByteArray):String {
        check(familyReady())
        val stamp=generation
        val result=checkNotNull(gateway).json("transcribe",pcm=pcm)
        check(stamp==generation && familyReady())
        return result.getString("text")
    }

    internal suspend fun family(path:String, body:JSONObject?=null):JSONObject {
        val stamp=generation
        check(foreground && model?.wall==true)
        when(path) {
            "forecast" -> require(body==null)
            "departure" -> require(familyReady() && body==null)
            "prepare","lock" -> require(familyReady() && body!=null)
            else -> error("Unknown family request")
        }
        val result=checkNotNull(gateway).json("family/"+path,body)
        check(stamp==generation && foreground && (path=="forecast" || familyReady()))
        return result
    }

    var page by mutableStateOf("")
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var phase by mutableStateOf("")
    var typing by mutableStateOf(false)
        private set
    private val captureLock=Mutex()
    private var micEpoch=0
    private var ending:Job?=null
    var question by mutableStateOf("")
    var answer by mutableStateOf("")
    var panel by mutableStateOf<JSONObject?>(null)
    var musicSeed by mutableStateOf("")
    fun findMusic(seed:String) {open("music");musicSeed=seed}
    suspend fun cover():Bitmap {
        check(artReady())
        val data=checkNotNull(gateway).data("music/art")
        check(artReady())
        return withContext(Dispatchers.Default){decodeFrame(data,540,false)}
    }
    var source by mutableStateOf("")
    var opted by mutableStateOf(false)
    var notice by mutableStateOf("")
    val images = mutableStateMapOf<String,Bitmap>()
    private var stream: WebSocket? = null
    private var speech: Job? = null
    private var voice: Voice? = null
    private var timeout: Job? = null
    var generation by mutableIntStateOf(0)
        private set
    internal var lastTouch by mutableLongStateOf(SystemClock.elapsedRealtime())
    private var last = 0L
    private var closing: Job? = null
    var foreground = false
    var wall by mutableStateOf<Boolean?>(if(paired && context.getSharedPreferences("wall_return",0).getBoolean("wall",false)) true else null)
    fun artReady() = foreground && page in listOf("music","") && camera==null && model?.raw?.optJSONObject("music")?.optBoolean("requests")==true
    fun musicReady() = foreground && page=="music" && camera==null &&
        model?.raw?.optJSONObject("music")?.optBoolean("requests")==true

    suspend fun musicCall(route:String, data:JSONObject?, pcm:ByteArray?):JSONObject {
        check(musicReady())
        when (route) {
            "music/search", "music/select", "music/queue", "music/move" -> require(data!=null && pcm==null)
            "transcribe" -> require(data==null && pcm!=null)
            else -> error("Unsupported music request")
        }
        val stamp=generation
        signal()
        val result=checkNotNull(gateway).json(route,data,pcm)
        check(musicReady() && stamp==generation)
        return result
    }

    suspend fun control(path:String, data:JSONObject?=null):JSONObject {
        check(path in listOf("devices","review","confirm") && model?.actions?.contains("devices")==true)
        val stamp=generation
        val source=page
        signal()
        val result=checkNotNull(gateway).json(path,data)
        check(stamp==generation && page==source)
        return result
    }


    suspend fun refresh() {
        val g=gateway ?: return
        if(model!=null || busy || !foreground)return
        val stamp=generation
        val data=runCatching {HomeSnapshot(g.json("weather"))}.getOrNull()
        if(gateway!==g || stamp!=generation || !foreground || model!=null)return
        weather=data
        if(data!=null) {
            wall=data.wall
            if(!data.wall)memory.clear()
            if (!data.wall) WallReturnService.wallProfile(wallProfile, false)
            if(data.wall)unlock(null)
        } else status="Connecting to your home…"
    }

    fun pair(ticket:String) {
        if(busy)return
        busy=true
        scope.launch {
            try {
                val encoded = Gateway(ticket).pair()
                val g = Gateway(encoded)
                vault.save(encoded)
                gateway = g
                paired=true
                status=""
            } catch (_:Exception) {status="Check the invitation and local connection."}
            finally {busy=false}
        }
    }

    fun unlock(pin:String?) {
        val g = gateway ?: return
        if(busy)return
        val stamp = generation
        busy=true
        scope.launch {
            try {
                closing?.join()
                if(stamp!=generation || !foreground) return@launch
                val body=if(pin==null) JSONObject().put("wall",true) else JSONObject().put("pin",pin)
                val view = HomeSnapshot(g.json("unlock",body))
                if(stamp!=generation) {
                    runCatching {g.json("lock",JSONObject())}
                    return@launch
                }
                status=""
                accept(view)
                last=SystemClock.elapsedRealtime()
                lastTouch=last
                stream=g.stream(object:WebSocketListener() {
                    fun drop() {scope.launch {if(stamp==generation) { lock();status=if(view.wall) "Reconnecting to your home…" else "Connection closed. Unlock to resume." }}}
                    override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) = drop()
                    override fun onClosing(webSocket:WebSocket,code:Int,reason:String) = drop()
                    override fun onMessage(webSocket:WebSocket,text:String) {
                        val next = runCatching {HomeSnapshot(JSONObject(text))}.getOrNull() ?: return drop()
                        scope.launch {if(stamp==generation)accept(next)}
                    }
                })
                if(view.wall) scope.launch {
                    while(stamp==generation && isActive) {
                        refreshNotes()
                        val value=runCatching {family("forecast")}.getOrNull()
                        if(stamp!=generation)break
                        outlook=value
                        repeat(10) {
                            delay(30_000)
                            if(stamp!=generation)return@launch
                            refreshNotes()
                        }
                    }
                }
                timeout=scope.launch {
                    var ticks=0
                    while(isActive && stamp==generation) {
                        delay(1000)
                        if(view.wall && foreground) {
                            if(isStale(SystemClock.elapsedRealtime()-lastData)) {
                                lock()
                                status="Live connection interrupted."
                                break
                            }
                            val touched=if(page=="system")maxOf(last,lastTouch) else last
                            if(SystemClock.elapsedRealtime()-touched>=180000 && phase.isEmpty() && page.isNotEmpty())open("")
                            if(++ticks%45==0)signal("wall")
                        } else if(SystemClock.elapsedRealtime()-last>=180000) lock()
                    }
                }
            } catch (_:Exception) {if(stamp==generation)status=if(pin==null)"Reconnecting to your home…" else "Unable to unlock. Check PIN and connection."}
            finally {if(stamp==generation)busy=false}
        }
    }

    private fun accept(next:HomeSnapshot) {
        lastData=SystemClock.elapsedRealtime()
        if(next.wall)memory.save(next)
        if(model==null && next.wall) familyPlan.load()
        if(!next.wall)familyPlan.clearMemory()
        if (model?.wall != next.wall) WallReturnService.wallProfile(wallProfile, next.wall)
        if(next.art && (model==null || model?.day!=next.day || "exterior" !in images)) picture("exterior",true)
        if("vehicle" in next.actions && "vehicle" !in images) picture("vehicle")
        wall=next.wall
        model=next
        if(camera!=null && next.cameras.none { it.slot==camera?.slot }) showCamera(null)
        next.raw.optJSONObject("cameraFocus")?.let { hit ->
            val slot=hit.optString("slot")
            val kind=hit.optString("kind")
            if (foreground && next.cameras.any { it.slot==slot } && kind in listOf("vehicle","doorbell"))
                showCamera(CameraFocus(slot,kind))
        }
        if(opted && next.incoming.isNotEmpty()) notice=next.incoming.first().replace('_',' ')
    }

    fun signal(value:String="activity") {
        if(value=="activity") {last=SystemClock.elapsedRealtime(); lastTouch=last}
        stream?.send(value)
    }

    fun picture(key:String,replace:Boolean=false) {
        val g=gateway ?: return
        if(!replace && key in images)return
        val stamp=generation
        scope.launch {
            val img = runCatching {
                val bytes = g.data("media/"+key)
                withContext(Dispatchers.Default) {BitmapFactory.decodeByteArray(bytes,0,bytes.size)}
            }.getOrNull()
            if(img!=null && generation==stamp)images[key]=img
        }
    }

    fun open(key:String) {
        if(key=="lock")return lock()
        signal()
        if(page=="talk")stop()
        if(page=="family" && key!="family") clearResult()
        if(key!="family") { boardRoom="";boardText="";leaving=false }
        if(key!="music")musicSeed=""
        page=key
        when {
            key=="floors" -> model?.floors?.indices?.forEach {picture("floor"+it)}
            key=="vehicle" || key.startsWith("floor") -> picture(key)
        }
    }

    fun lock() {
        generation++
        if(wall==true) weather=null
        returnAfterBell=false
        val g=gateway
        if(g!=null && (model!=null || busy)) closing=scope.launch {runCatching {g.json("lock",JSONObject())}}
        stream?.cancel()
        stream=null
        timeout?.cancel()
        stop()
        showCamera(null)
        musicSeed=""
        clearResult()
        boardText=""
        boardRoom=""
        leaving=false
        planDate=null
        familyPlan.clearMemory()
        planner=false
        pins=emptyList()
        outlook=null
        model=null
        images.clear()
        page=""
        busy=false
        status=""
        notice=""
        opted=false
    }
    fun forget() {
        memory.clear()
        WallReturnService.wallProfile(wallProfile, false)
        lock()
        vault.forget()
        paired=false
        gateway=null
        weather=null
        wall=null
    }
    fun release() {lock();scope.cancel()}

    fun finishTurn() {voice?.finishTurn()}
    private fun cancelTurn() {
        micEpoch++
        speech?.cancel()
        voice?.end()
        voice=null
        phase=""
    }

    fun typeInstead() {
        if(page!="talk" || camera!=null || model==null)return
        signal()
        // Discard a recording. Never finish/send it or clear the last completed answer.
        cancelTurn()
        typing=true
    }

    fun requestVoice():Int {
        cancelTurn()
        typing=false
        phase="Microphone permission"
        return micEpoch
    }

    fun microphoneResult(ticket:Int,granted:Boolean,continuous:Boolean) {
        if(ticket!=micEpoch || page!="talk" || typing || camera!=null || model==null || !foreground)return
        micEpoch++
        phase=""
        if(granted)ask(call=continuous) else {
            typeInstead()
            if(answer.isEmpty())answer="Microphone is off. Type your question below."
        }
    }

    fun stop() {
        cancelTurn()
        typing=false
        panel=null
        question=""
        answer=""
        source=""
        val g=gateway
        if(g!=null && page=="talk") {
            val previous=ending
            ending=scope.launch {
                previous?.join()
                withTimeoutOrNull(3500) { runCatching {g.json("end",JSONObject())} }
            }
        }
    }

    fun ask(typed:String?=null,call:Boolean=false,readAloud:Boolean=false):Boolean {
        val g=gateway ?: return false
        if(camera!=null || page!="talk" || phase.isNotEmpty() || model==null || typed?.isBlank()==true)return false
        signal()
        val start=SystemClock.elapsedRealtime()
        val v=Voice()
        voice=v
        val priorEnd=ending
        answer=""
        question=""
        source=""
        speech=scope.launch {
            try {
                repeat(if(call)8 else 1) {
                    if(SystemClock.elapsedRealtime()-start>=120000)return@launch
                    panel=null
                    question=""
                    answer=""
                    source=""
                    val words=typed ?: run {
                        phase="Listening"
                        val bytes=captureLock.withLock { v.capture() }
                        phase="Transcribing"
                        g.json("transcribe",pcm=bytes).getString("text").trim().also { check(it.isNotEmpty()) }
                    }
                    ensureActive()
                    if(model?.wall==true) noteDraft(words)?.let { board(draft=it);return@launch }
                    question=words
                    if(call && words.trimEnd('.','!','?').lowercase() in listOf("bye","goodbye","stop","hang up","end call")) {
                        open("")
                        return@launch
                    }
                    phase="Thinking"
                    priorEnd?.join()
                    ensureActive()
                    val reply=g.json("ask",JSONObject().put("text",words))
                    ensureActive()
                    panel=if(model?.wall==true)reply.optJSONObject("panel") else null
                    answer=reply.getString("answer")
                    source=reply.optString("source")
                    if(typed==null || readAloud){
                        phase="Speaking"
                        v.play(g.data("speak",JSONObject()))
                    }
                }
            } catch (_:Exception) {
                if(isActive && voice===v && answer.isEmpty()) {
                    if(typed==null && phase in listOf("Listening","Transcribing"))typing=true
                    answer=if(typing && typed==null)"I didn't catch that. Type below or try the mic again."
                        else "No reply. Please try again."
                }
            } finally {
                if(voice===v){v.end();voice=null;phase=""}
            }
        }
        return true
    }
}
