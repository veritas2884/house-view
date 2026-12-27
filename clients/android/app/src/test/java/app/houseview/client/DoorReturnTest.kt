package app.houseview.client

import org.junit.Test

class DoorReturnTest {
    @Test fun onlyAFreshUnseenRingCanInterrupt() {
        check(newRing(11000,10000,0,11900))
        check(!newRing(11000,11000,0,11900))
        check(!newRing(11000,10000,11000,11900))
        check(!newRing(11000,10000,0,23001))
        check(!newRing(11000,10000,0,10999))
    }
    @Test fun visitListExcludesOldReviewedAndUnrelatedEvents() {
        val events=listOf(VideoEvent(1,"doorbell"),VideoEvent(99000,"vehicle"),
            VideoEvent(98000,"package"),VideoEvent(99002,"doorbell"),VideoEvent(101000,"package"))
        check(visitsAfter(events,0,100000).map{it.at}==listOf(99002L,98000L))
        check(visitsAfter(events,98000,100000).single().kind=="doorbell")
    }
}
