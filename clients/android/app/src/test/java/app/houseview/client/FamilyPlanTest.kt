package app.houseview.client

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test

class FamilyPlanTest {
    val day=LocalDate.of(2026,12,31)
    @Test fun recurringChoresReturnOnTheirDate() {
        val weekly=PlanItem("a","Chore","Test",day,7,day)
        check(weekly.occurs(day) && weekly.completed(day))
        check(!weekly.occurs(day.minusDays(7)) && !weekly.occurs(day.plusDays(1)))
        check(weekly.occurs(day.plusDays(7)) && !weekly.completed(day.plusDays(7)))
        check(weekly.copy(repeat=1).occurs(day.plusDays(1)))
        check(!weekly.copy(repeat=0).occurs(day.plusDays(7)))
    }
    @Test fun groceriesPersistAndCountdownIsCalendarBased() {
        val grocery=PlanItem("a","Grocery","Sample",day)
        check(grocery.occurs(day.plusYears(1)))
        check(!grocery.copy(done=day).occurs(day.plusDays(1)))
        check(grocery.copy(kind="Countdown").line(day.minusDays(5))=="5 days to Sample")
    }
    @Test fun presetCannotTargetDoorsOrSendTwice()=runBlocking {
        var calls=0
        val zone=JSONObject("""{"devices":[{"group":"first","slot":"zone","kind":"climate","online":true,
            "id":"a","actions":[{"id":"b","quick":"target","value":"65","min":"60","max":"70","step":"1"}]}]}""")
        val call:suspend (String,JSONObject?)->JSONObject={ path,_ ->
            when(path) {
                "devices" -> zone
                "review" -> JSONObject().put("review","fictional")
                "confirm" -> {calls++;error("timeout")}
                else -> error("unexpected")
            }
        }
        check(setRoutineZone("first",65.toBigDecimal(),call))
        for((key,value) in listOf("door" to "66","first" to "66.5","first" to "99","second" to "67")) {
            check(runCatching {setRoutineZone(key,value.toBigDecimal(),call)}.isFailure)
        }
        check(calls==0)
        check(runCatching {setRoutineZone("first",66.toBigDecimal(),call)}.isFailure)
        check(calls==1)
    }
}
