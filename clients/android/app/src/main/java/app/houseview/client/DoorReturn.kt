package app.houseview.client

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*

// Only a new edge while away can interrupt a task. The server also expires
// rings and rejects peers without the exact wall + camera registration.
internal fun newRing(at:Long,away:Long,last:Long,now:Long) =
    at>away && at>last && now-at in 0L..12000L

internal class DoorReturn(private val context:Context,private val launch:()->Unit) {
    private var job:Job?=null
    private var last=0L
    fun stop() { job?.cancel(); job=null }
    fun start() {
        if(job?.isActive==true) return
        val away=SystemClock.elapsedRealtime()
        job=CoroutineScope(Dispatchers.Main.immediate).launch {
            val client=withContext(Dispatchers.IO) { Vault(context).load() } ?: return@launch
            val power=context.getSystemService(android.os.PowerManager::class.java)
            val lock=context.getSystemService(android.app.KeyguardManager::class.java)
            var since=away
            while(isActive) {
                if(!power.isInteractive || lock.isKeyguardLocked) {
                    delay(2500)
                    since=SystemClock.elapsedRealtime()
                    continue
                }
                val sent=SystemClock.elapsedRealtime()
                val event=runCatching { client.json("bell") }.getOrNull()
                val at=event?.optLong("at") ?: 0L
                val now=SystemClock.elapsedRealtime()
                val age=event?.optLong("age",-1) ?: -1L
                ensureActive()
                if(at>last && age in 0L..11999L && newRing(sent-age,since,0,now)) {
                    last=at
                    launch.invoke()
                }
                delay(if(event==null) 9000 else 2300)
            }
        }
    }

    companion object {
        // Internal process hand-off. External intents cannot select or open a camera.
        const val ACTION="app.houseview.client.BELL"
        private var pending:Long?=null
        fun request() {pending=SystemClock.elapsedRealtime()}
        fun clear() {pending=null}
        fun claim():Boolean {
            val ts=pending ?: return false
            clear()
            return SystemClock.elapsedRealtime()-ts in 0..12000L
        }
    }
}
