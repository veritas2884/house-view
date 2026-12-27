package app.houseview.client
import androidx.compose.ui.graphics.Color
import java.time.*
import org.json.JSONObject
import org.junit.Test

class BriefingTest {
    val day=LocalDate.of(2026,12,31)
    val zone=ZoneId.of("America/New_York")
    fun at(h:Int,m:Int=0)=day.atTime(h,m).atZone(zone)
    private fun event(t:ZonedDateTime,all:Boolean=false):WallEvent {
        val start=t.toInstant().toEpochMilli()
        return WallEvent("Busy","",start,Color.White,start+3600000L,all)
    }
    @Test fun skipsAllDayPastAndOvernightAndUsesMaskedText() {
        val next=event(at(14))
        val a=agenda(at(10),mapOf(day to listOf(event(at(9)),event(at(12),true),next,event(at(14,30)))),0,0)
        check(a.event==next && a.event.title=="Busy" && a.overlap && a.leave==null)
    }
    @Test fun eveningAndBufferCrossYearBoundary() {
        val first=event(at(0,10).plusDays(1))
        val days=mapOf(day.plusDays(1) to listOf(first))
        check(agenda(at(16,59),days,0,0).event==null)
        check(agenda(at(17),days,0,0).event==first)
        check(agenda(at(23,35),days,first.start,30).leave==at(23,40).toInstant().toEpochMilli())
        check(agenda(at(23,35),emptyMap(),first.start,30).leave==null)
    }
    @Test fun concurrentAppointmentsDoNotShareReminders() {
        val a=event(at(11)).copy(eventId=1)
        val b=a.copy(eventId=2)
        val days=mapOf(day to listOf(a,b))
        check(agenda(at(10,45),days,b.start,15,2).event==b)
        check(agenda(at(10,45),days,b.start,15,3).leave==null)
        check(agenda(at(10,45),days,b.start,1441,2).leave==null)
    }
    @Test fun unknownWeatherIsSilent() {
        check(forecastLine(JSONObject().put("condition","unavailable"))==null)
        check("umbrella" in forecastLine(JSONObject().put("condition","Rainy"))!!)
    }
}
