package app.houseview.client

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal const val RETURN_DELAY = 5 * 60_000L

internal class IdleReturn(start: Long) {
    var due = start + RETURN_DELAY
        private set

    fun activity(now: Long) { due = now + RETURN_DELAY }

    fun tryReturn(now: Long, wall: Boolean, visible: Boolean, awake: Boolean,
                  locked: Boolean, call: Boolean): Boolean {
        if (now < due) return false
        // Give the user a full interval after a blocked or failed attempt.
        activity(now)
        return wall && !visible && awake && !locked && !call
    }
}

/** The user enables this on the wall tablet. Never inspect the event payload or any window. */
class WallReturnService : AccessibilityService() {
    companion object {
        private var active: WallReturnService? = null
        private var visible = false
        internal var connected by mutableStateOf(false)
            private set
        private fun profile(context: Context) =
            context.getSharedPreferences("wall_return", Context.MODE_PRIVATE)

        internal fun wallProfile(context: Context, enabled: Boolean) {
            profile(context).edit().putBoolean("wall", enabled).apply()
            active?.schedule()
        }

        internal fun dashboardVisible(value: Boolean) {
            visible = value
            active?.schedule()
        }
    }

    private val door = DoorReturn(this) {
        if(active===this && !visible && profile(this).getBoolean("wall",false) &&
            getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            getSystemService(AudioManager::class.java).mode==AudioManager.MODE_NORMAL) {
            DoorReturn.request()
            try {
                startActivity(Intent(this,MainActivity::class.java).setAction(DoorReturn.ACTION).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (_:SecurityException) { DoorReturn.clear() }
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private val timer = IdleReturn(SystemClock.uptimeMillis())
    private val checkIdle = object : Runnable {
        override fun run() {
            val wall = profile(this@WallReturnService).getBoolean("wall", false)
            if (active !== this@WallReturnService || visible || !wall) return
            val now = SystemClock.uptimeMillis()
            if (timer.tryReturn(now, wall, visible,
                    getSystemService(PowerManager::class.java).isInteractive,
                    getSystemService(KeyguardManager::class.java).isKeyguardLocked,
                    getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL)) {
                // Normal task switch. Never wake a sleeping tablet or dismiss a keyguard.
                val intent = Intent(this@WallReturnService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                              Intent.FLAG_ACTIVITY_SINGLE_TOP)
                try { startActivity(intent) } catch (_: SecurityException) { /* retry on next idle interval */ }
            }
            handler.postAtTime(this, timer.due)
        }
    }

    private fun schedule(recovery:Boolean=false) {
        handler.removeCallbacks(checkIdle)
        if (!visible && profile(this).getBoolean("wall", false)) {
            timer.activity(SystemClock.uptimeMillis() - if(recovery) RETURN_DELAY-20000 else 0L)
            handler.postAtTime(checkIdle, timer.due)
            door.start()
        } else door.stop()
    }

    override fun onServiceConnected() {
        active = this
        connected = true
        schedule(profile(this).getBoolean("wall",false) && crashRecovery(this))
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // The XML filters the signal types. No window, text, package or event data is read.
        if (!visible) timer.activity(SystemClock.uptimeMillis())
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    private fun disconnect() {
        door.stop()
        DoorReturn.clear()
        handler.removeCallbacks(checkIdle)
        if (active === this) {
            active = null
            connected = false
        }
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }
}

@Composable internal fun ReturnSettings() {
    val context = LocalContext.current
    val enabled = WallReturnService.connected
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Return to House View", style = MaterialTheme.typography.titleMedium)
            Text(if (enabled) "After 5 minutes of inactivity in another app" else "Off · Enable in Android Accessibility",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
            Text("Settings")
        }
    }
}
