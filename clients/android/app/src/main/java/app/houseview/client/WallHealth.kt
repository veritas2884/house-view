package app.houseview.client

import android.app.*
import android.content.Context
import android.os.*
import android.view.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

internal val LocalCoolDown=staticCompositionLocalOf { false }
internal fun isStale(ms:Long)=ms>=45000L
internal fun cacheAge(now:Long,saved:Long):Long?=(now-saved).takeIf { saved>0 && it in 0L until 7200000L }
internal fun retryMillis(attempt:Int)=minOf(60000L,4000L shl attempt.coerceIn(0,4))
internal fun heatLimit(status:Int,slow:Boolean)=status>=2 || slow

// Record only the already-public weather fields. Never cache dashboard models,
// property names, events, camera imagery, device values, or queued operations.
internal class WeatherMemory(context:Context) {
    private val prefs=context.getSharedPreferences("wall_weather",Context.MODE_PRIVATE)
    private var lastWrite=0L
    fun clear() { prefs.edit().clear().apply();lastWrite=0 }
    fun save(data:HomeSnapshot) {
        if(!data.wall) {clear();return}
        val now=System.currentTimeMillis()
        if(data.condition.lowercase() in setOf("weather unavailable","unknown","unavailable","")) {clear();return}
        if(now-lastWrite in 0..59999L && prefs.getString("condition",null)==data.condition &&
            prefs.getString("temperature",null)==data.temperature)return
        prefs.edit().putLong("time",now).putString("condition",data.condition.take(40))
            .putString("temperature",data.temperature.take(16)).apply()
        lastWrite=now
    }
    fun read(now:Long):Triple<String,String,Long>? {
        val age=cacheAge(now,prefs.getLong("time",0)) ?: return null
        return Triple(prefs.getString("temperature","").orEmpty(),prefs.getString("condition","").orEmpty(),age)
    }
}

@Composable internal fun OfflineClock(d:Display) {
    val refresh=wallMinute()
    val current=d.weather
    val snapshot=remember(refresh,current,d.wall) {
        if(current==null && d.wall==true)d.memory.read(System.currentTimeMillis()) else null
    }
    LockedClock(current?.temperature ?: snapshot?.first,current?.condition ?: snapshot?.second)
    if(snapshot!=null)Text("Offline · weather saved "+(snapshot.third/60000)+" min ago",color=Ice)
    if(d.wall==true && current==null)Text("Reconnecting automatically. Live controls and cameras are paused.",color=Muted)
}

internal object WallHealth {
    var reduced by mutableStateOf(false)
        private set
    var frameMs by mutableIntStateOf(0)
        private set
    var thermal by mutableIntStateOf(-1)
        private set

    @Composable fun Monitor(window:Window) {
        val context=LocalContext.current
        val pm=remember(context){context.getSystemService(PowerManager::class.java)}
        DisposableEffect(window) {
            var cost=0L
            var count=0
            var last=SystemClock.elapsedRealtime()
            var slowWindows=0
            val listener=Window.OnFrameMetricsAvailableListener { _,frame,_ ->
                val duration=frame.getMetric(FrameMetrics.TOTAL_DURATION)
                if(duration>0) {cost+=duration;count++}
                val now=SystemClock.elapsedRealtime()
                if(now-last>=15000 && count>0) {
                    frameMs=(cost/count/1000000).toInt()
                    if(count>=60)slowWindows=when {
                        frameMs>=60 -> minOf(3,slowWindows+1)
                        frameMs<46 -> maxOf(0,slowWindows-1)
                        else -> slowWindows
                    }
                    reduced=heatLimit(thermal,slowWindows>=2)
                    cost=0
                    count=0
                    last=now
                }
            }
            window.addOnFrameMetricsAvailableListener(listener,Handler(Looper.getMainLooper()))
            onDispose { window.removeOnFrameMetricsAvailableListener(listener) }
        }
        LaunchedEffect(pm) {
            while(true) {
                if(Build.VERSION.SDK_INT>=29) thermal=runCatching{pm.currentThermalStatus}.getOrDefault(-1)
                if(thermal>=2) reduced=true
                delay(30000)
            }
        }
    }
}

@Composable internal fun StatusLine() {
    val mode=if(WallHealth.reduced) "Reduced motion" else "Standard motion"
    val heat=when(WallHealth.thermal) { -1->"No thermal report";0->"Normal temperature";1->"Light thermal load";else->"Cooling down" }
    val timing=WallHealth.frameMs.takeIf { it>0 }?.let { " · $it ms/frame" }.orEmpty()
    Text("House View ${BuildConfig.VERSION_NAME}  ·  $mode  ·  $heat$timing",color=Muted,style=MaterialTheme.typography.labelMedium)
}

@Composable internal fun DimClock() {
    val window=androidx.activity.compose.LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val prior=window.attributes.screenBrightness
        fun brightness(value:Float) {
            window.attributes=window.attributes.apply {screenBrightness=value}
        }
        // Never increase a low setting. No global settings or new permissions.
        val base=if(prior>=0) prior else runCatching {
            android.provider.Settings.System.getInt(window.context.contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS)/255f
        }.getOrDefault(-1f)
        if(base>.16f)brightness(.16f)
        onDispose { if(base>.16f)brightness(prior) }
    }
}

internal fun recoverableExit(now:Long,at:Long,previous:Long):Boolean =
    at>previous && now-at in 0..180000 && (previous==0L || at-previous>1800000L)

// After Android has rebound the enabled service, shorten only the first idle wait
// following a crash. No process restarts, screen wakes or crash trace access.
internal fun crashRecovery(context:Context):Boolean {
    if(Build.VERSION.SDK_INT<30)return false
    return runCatching {
        val am=context.getSystemService(ActivityManager::class.java)
        val last=am.getHistoricalProcessExitReasons(context.packageName,0,1).firstOrNull() ?: return false
        if(last.reason !in listOf(ApplicationExitInfo.REASON_CRASH,ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR))return false
        val prefs=context.getSharedPreferences("wall_return",Context.MODE_PRIVATE)
        if(!recoverableExit(System.currentTimeMillis(),last.timestamp,prefs.getLong("recovery",0)))return false
        prefs.edit().putLong("recovery",last.timestamp).apply()
        true
    }.getOrDefault(false)
}

internal fun reportWarning(seconds:Int?):String?=when {
    seconds==null -> null
    seconds<0 -> "No current report"
    seconds>=86400 -> "Last update · "+(seconds/86400)+"d ago"
    seconds>=3600 -> "Last update · "+(seconds/3600)+"h ago"
    else -> null
}
