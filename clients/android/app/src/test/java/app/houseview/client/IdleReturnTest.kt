package app.houseview.client

import org.junit.Test
import org.junit.Assert.*

class IdleReturnTest {
    private val timer = IdleReturn(0)
    private fun attempt(now: Long, wall:Boolean=true, visible:Boolean=false, awake:Boolean=true,
                        locked:Boolean=false, call:Boolean=false) =
        timer.tryReturn(now,wall,visible,awake,locked,call)

    @Test fun freshIdleIntervalAfterEachInteraction() {
        assertEquals(300000L, RETURN_DELAY)
        assertFalse(attempt(299999L))
        timer.activity(299999L)
        assertFalse(attempt(300000L))
        assertFalse(attempt(599998L))
        assertTrue(attempt(599999L))
        assertFalse(attempt(600000L))
        assertTrue(attempt(899999L))
    }

    @Test fun neverInterruptLockSleepCallOrForeground() {
        assertFalse(attempt(timer.due,wall=false))
        assertFalse(attempt(timer.due,visible=true))
        assertFalse(attempt(timer.due,awake=false))
        assertFalse(attempt(timer.due,locked=true))
        assertFalse(attempt(timer.due,call=true))
        assertFalse(attempt(timer.due-1))
        assertTrue(attempt(timer.due))
    }
}
