package app.houseview.client

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QuickControlsTest {
    private fun action(name: String, value: String = "") = JSONObject()
        .put("id", name).put("quick", name).put("value", value)
        .put("min", 50).put("max", 90).put("step", 1)

    private fun device(slot: String, state: String, vararg ops: JSONObject) = JSONObject()
        .put("id", slot).put("state", state).put("slot", slot).put("online", true)
        .put("group", if (slot == "zone") "first" else "vehicle")
        .put("kind", if (slot in setOf("zone", "cabin")) "climate" else "cover")
        .put("actions", JSONArray(ops.toList()))

    private fun zone(v: String) = device("zone", "Heat", action("target", v))
    private fun data(vararg rows: JSONObject) = JSONObject().put("devices", JSONArray(rows.toList()))
    private suspend fun settle(s: QuickSession) = withTimeout(4000) {
        while (s.busy || s.editing != null) delay(5)
    }

    @Test fun matchingRejectsStaleAmbiguousAndUnsupportedChoices() {
        val f = device("frunk","Closed",action("open"))
        assertTrue(shortcuts(listOf(f,f),"vehicle").isEmpty())
        assertTrue(shortcuts(listOf(f),"first").isEmpty())
        assertTrue(shortcuts(listOf(f.put("online",false)),"vehicle").isEmpty())
        assertTrue(shortcuts(listOf(device("frunk","Open",action("close"))),"vehicle").isEmpty())
        assertTrue(shortcuts(listOf(device("windows","Closed",action("open"))),"vehicle").isEmpty())
        assertTrue(shortcuts(listOf(zone("70")),"second").isEmpty())
        val band = device("zone","Auto",action("heat","70"),action("cool","71"))
        val steps = shortcuts(listOf(band),"first")
        assertNull(steps.first().step(70.toBigDecimal(),1))
        assertNull(steps.last().step(71.toBigDecimal(),-1))
        assertNull(steps.first().step(50.toBigDecimal(),-1))
        assertNull(steps.last().step(90.toBigDecimal(),1))
    }

    @Test fun fiveFastTapsSendOneFinalTargetAndWaitForReadback() = runBlocking {
        val routes = mutableListOf<String>()
        var reads = 0
        val session = QuickSession("first",this) { route, body ->
            routes.add(route)
            when(route) {
                "devices" -> data(zone(if (++reads < 3) "68" else "73"))
                "review" -> {
                    assertEquals("73",body!!.getString("value"))
                    JSONObject().put("review","one")
                }
                else -> {
                    assertEquals("one",body!!.getString("review"))
                    JSONObject()
                }
            }
        }
        session.refresh()
        settle(session)
        val pick = session.choices.single()
        repeat(5) { session.adjust(pick,1) }
        assertEquals("73",session.desired.toString())
        assertEquals(listOf("devices"),routes)
        settle(session)
        assertEquals(listOf("devices","review","confirm","devices","devices"),routes)
        assertEquals("Set to 73°",session.status)
        session.adjust(pick,1)
        assertNull(session.editing)
    }

    @Test fun returningToInitialTemperatureSendsNothing() = runBlocking {
        val s = QuickSession("first", this) { route,_ ->
            assertEquals("devices",route)
            data(zone("69"))
        }
        s.refresh()
        settle(s)
        val pick = s.choices.single()
        s.adjust(pick,1)
        s.adjust(pick,-1)
        assertNull(s.editing)
        assertNull(s.desired)
    }

    @Test fun climateUsesOneTapAndNoRetryOnUncertainResult() = runBlocking {
        val calls = mutableListOf<String>()
        val s = QuickSession("vehicle",this) { route,_ ->
            calls.add(route)
            when(route) {
                "devices" -> data(device("cabin","Off",action("on")))
                "review" -> JSONObject().put("review","two")
                else -> error("uncertain")
            }
        }
        s.refresh()
        settle(s)
        val pick = s.choices.single()
        s.choose(pick)
        s.choose(pick)
        settle(s)
        assertEquals(listOf("devices","review","confirm"),calls)
        assertTrue(s.status.contains("uncertain"))
        assertTrue(s.choices.isEmpty())
    }

    @Test fun lidsRequireConfirmationAndAStaleReviewCannotMoveThem() = runBlocking {
        for ((slot,op) in listOf("frunk" to "open", "trunk" to "open", "trunk" to "close")) {
            val calls = mutableListOf<String>()
            val s = QuickSession("vehicle",this) { route,_ ->
                calls.add(route)
                if (route == "devices") data(device(slot,if(op == "open") "Closed" else "Open",action(op)))
                else error("stale listing")
            }
            s.refresh()
            settle(s)
            val pick = s.choices.single()
            s.choose(pick)
            s.startHold(pick)
            delay(60)
            s.cancelLid()
            assertEquals(listOf("devices"),calls)
            s.startHold(pick)
            delay(800)
            assertEquals(listOf("devices"),calls)
            delay(300)
            settle(s)
            assertEquals(listOf("devices","review"),calls)
            assertTrue(s.choices.isEmpty())
        }
    }

    @Test fun confirmedLidReadsBackOnceAndRejectsRepeatTap() = runBlocking {
        val routes = mutableListOf<String>()
        val s = QuickSession("vehicle",this) { route,body ->
            routes.add(route)
            when(route) {
                "devices" -> data(if(routes.size == 1) device("frunk","Closed",action("open"))
                                  else device("frunk","Open"))
                "review" -> {
                    assertEquals("frunk", body!!.getString("id"))
                    assertEquals("open",body.getString("action"))
                    JSONObject().put("review","approved")
                }
                else -> {
                    assertEquals("approved",body!!.getString("review"))
                    JSONObject()
                }
            }
        }
        s.refresh()
        settle(s)
        val pick = s.choices.single()
        s.startHold(pick)
        assertEquals(pick, s.armed)
        assertEquals(listOf("devices"), routes)
        s.startHold(pick)
        delay(1100)
        s.startHold(pick)
        settle(s)
        assertEquals(listOf("devices","review","confirm","devices"),routes)
        assertEquals("Updated",s.status)
        assertTrue(s.choices.isEmpty())
    }
}
