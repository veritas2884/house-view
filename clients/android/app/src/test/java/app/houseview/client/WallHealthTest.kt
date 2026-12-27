package app.houseview.client

import org.junit.Test

class WallHealthTest {
    @Test fun reportExpiryAndRetryBounds() {
        check(!isStale(44999) && isStale(45000))
        check(retryMillis(0)==4000L && retryMillis(1)==8000L && retryMillis(20)==60000L)
        check(cacheAge(7201000,1000)==null && cacheAge(1000,1001)==null)
        check(cacheAge(2000,1000)==1000L)
        check(reportWarning(null)==null && reportWarning(3599)==null)
        check(reportWarning(3600)!!.contains("1h") && reportWarning(-1)!!.contains("No current"))
    }

    @Test fun hotOrSlowReducesMotion() {
        check(!heatLimit(0,false) && heatLimit(2,false) && heatLimit(0,true))
    }

    @Test fun recoveryNeverLoopsOnTheSameExit() {
        check(recoverableExit(5000000,4990000,0))
        check(!recoverableExit(5000000,4990000,4990000))
        check(!recoverableExit(5000000,4990000,4900000))
        check(!recoverableExit(5000000,4000000,0))
        check(!recoverableExit(5000000,5000010,0))
    }
}
