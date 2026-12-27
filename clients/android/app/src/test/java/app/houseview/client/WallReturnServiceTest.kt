package app.houseview.client

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.os.Looper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WallReturnServiceTest {
    @Test fun pairedWallOnlyAndSignalsDelayReturn() {
        val controller = Robolectric.buildService(WallReturnService::class.java).create()
        val service = controller.get()
        val app = RuntimeEnvironment.getApplication() as Application
        val queue = shadowOf(app)
        val main = shadowOf(Looper.getMainLooper())
        fun advance(t: Long) = main.idleFor(t, TimeUnit.MILLISECONDS)
        val keyguard = shadowOf(service.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(false)
        WallReturnService.dashboardVisible(false)
        WallReturnService.wallProfile(service,false)
        try {
            WallReturnService::class.java.getDeclaredMethod("onServiceConnected").apply {
                isAccessible = true
                invoke(service)
            }
            check(WallReturnService.connected)
            advance(RETURN_DELAY)
            check(queue.nextStartedActivity == null)
            WallReturnService.wallProfile(service,true)
            advance(RETURN_DELAY-1)
            service.onAccessibilityEvent(null)
            advance(RETURN_DELAY-1)
            check(queue.nextStartedActivity == null)
            service.onInterrupt()
            advance(1)
            val intent=checkNotNull(queue.nextStartedActivity)
            check(intent.component?.className==MainActivity::class.java.name)
            check(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            WallReturnService.dashboardVisible(true)
            advance(RETURN_DELAY)
            check(queue.nextStartedActivity == null)
            WallReturnService.dashboardVisible(false)
            keyguard.setKeyguardLocked(true)
            advance(RETURN_DELAY)
            check(queue.nextStartedActivity == null)
            keyguard.setKeyguardLocked(false)
            service.onUnbind(Intent())
            check(!WallReturnService.connected)
            advance(RETURN_DELAY)
            check(queue.nextStartedActivity == null)
        } finally {
            controller.destroy()
        }
    }
}
