package app.houseview.client

import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w720dp-h1280dp-port-hdpi")
class PortraitWallTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun fiveShortcutsFitWithCamerasAndRainAtWallDensity() {
        val display = ui.activity.display
        val home = JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use { it.readText() })
        home.put("wall",true).put("music",JSONObject()).put("scene",JSONObject())
        home.put("art",true).put("condition","Rainy")
        home.put("particles",JSONArray("""[{"x":0.2,"y":0.1,"dx":0.02,"dy":0.34,"period":1.1,"phase":0.5,"size":1}]"""))
        home.getJSONArray("actions").put("ask").put("devices").put("floors")
        home.put("cameras",JSONArray("""[{"slot":"door","label":"Front door"},
            {"slot":"garage","label":"Garage"},{"slot":"driveway","label":"Driveway"}]"""))
        ui.runOnIdle {
            display.paired=true
            display.wall=true
            display.images["exterior"]=android.graphics.Bitmap.createBitmap(320,180,android.graphics.Bitmap.Config.ARGB_8888)
            display.model=HomeSnapshot(home)
        }
        val keys=listOf("Voice","Floors","Devices","Spotify","Family")
        ui.onNodeWithText("Talk").assertDoesNotExist()
        ui.onNodeWithText("Ask").assertDoesNotExist()
        val bounds=keys.map { ui.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        check(bounds.zipWithNext().all { (a,b) -> a.right<=b.left && a.top==b.top })
        listOf("Front door","Garage","Driveway","Four weeks").forEach { ui.onNodeWithText(it).assertIsDisplayed() }
        ui.onNodeWithText("3D house").assertDoesNotExist()
        ui.onNodeWithContentDescription("Exterior photo of "+home.getString("title")).assertHasClickAction()
        ui.onNodeWithText("Devices").performTouchInput { click() }
        ui.onNodeWithText("Return to House View").assertIsDisplayed()
    }

    private fun voiceWall():Display {
        val d=ui.activity.display
        val home=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use { it.readText() })
        home.put("wall",true).put("world",true)
        home.getJSONArray("actions").put("ask")
        ui.runOnIdle { d.paired=true;d.wall=true;d.model=HomeSnapshot(home) }
        return d
    }

    @Test fun voiceOpensOverlayAndSwitchesWithoutLeavingTheWall() {
        val d=voiceWall()
        org.robolectric.Shadows.shadowOf(ui.activity.application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        ui.onNodeWithText("Voice").performClick()
        ui.runOnIdle {
            check(d.page=="talk" && !d.typing)
            // The offline fixture has no microphone or gateway. Simulate its active turn.
            d.phase="Listening"
        }
        ui.onNodeWithText("Stop and send").assertIsDisplayed()
        ui.onNodeWithText("Type").performClick()
        ui.onNodeWithText("Stop and send").assertDoesNotExist()
        ui.onNodeWithText("Send").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).assertIsFocused().performTextInput("How are the backups?")
        ui.onNodeWithText("Send").assertIsEnabled().performClick()
        // No gateway in this fixture. A rejected send must keep the draft.
        ui.onNodeWithText("How are the backups?").assertExists()
        ui.runOnIdle {
            check(d.phase.isEmpty() && d.typing && d.page=="talk")
            d.answer="A complete reply."
        }
        ui.mainClock.advanceTimeBy(13000)
        ui.onNodeWithText("A complete reply.").assertIsDisplayed()
        ui.onNodeWithText("Talk").performClick()
        ui.runOnIdle { check(!d.typing && d.page=="talk") }
        ui.onNodeWithText("Type").performClick()
        ui.onNodeWithText("How are the backups?").assertExists()
        ui.onNodeWithText("Done").performClick()
        ui.runOnIdle { check(d.page.isEmpty() && !d.typing && d.answer.isEmpty()) }
        ui.onNodeWithText("Voice").assertIsDisplayed()
    }

    @Test fun denialFallsBackAndStaleCallbacksCannotRestartTheMic() {
        val d=voiceWall()
        ui.runOnIdle {
            d.open("talk")
            val ticket=d.requestVoice()
            d.microphoneResult(ticket,false,false)
            check(d.typing && d.answer.contains("Microphone is off"))
            d.microphoneResult(ticket,true,false)
            check(d.typing && d.phase.isEmpty())
        }
        ui.onNodeWithText("Send").assertIsNotEnabled()
        ui.runOnIdle {
            d.requestVoice()
        }
        ui.mainClock.advanceTimeBy(13000)
        ui.runOnIdle {
            check(d.page=="talk" && d.phase.isNotEmpty())
            val ticket=d.requestVoice()
            d.open("")
            d.microphoneResult(ticket,false,false)
            check(d.answer.isEmpty() && !d.typing && d.page.isEmpty())
        }
    }

    @Test fun tiresStayBelowTheFoundationAndAboveTheControls() {
        for((w,h) in listOf(590 to 930,720 to 1280,800 to 1280,1000 to 1600,720 to 1560)) {
            for(height in listOf(.245f,.31f)) {
                val hero=minOf((w-24)*9f/16f,h*height).dp
                val full=(w*608f/1080f).dp
                val frame=drivewayFrame(w.dp,hero,full)
                val lawn=full*(470f/608f)-frame.rise-12.dp
                check(frame.ground-16.dp>lawn)
                check(frame.ground+10.dp<hero)
            }
        }
        fun light(s:Sky,day:Boolean=true)=exteriorLight(Weather(s,day,0f,false),25.0)
        check(light(Sky.Clear).key>light(Sky.Cloud).key)
        check(light(Sky.Cloud).key>light(Sky.Rain).key)
        check(light(Sky.Clear,false).fill<light(Sky.Snow).fill)
    }

    @Test fun drivewayOwnsTapAndShowsConnectionIndependently() {
        val d=ui.activity.display
        val home=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use { it.readText() })
        val power=JSONObject().put("cable",true).put("status","stopped")
        home.put("wall",true).put("scene",JSONObject().put("car","home")).put("vehiclePower",power)
        home.getJSONArray("actions").put("devices")
        ui.runOnIdle {
            d.paired=true
            d.wall=true
            d.images["exterior"]=android.graphics.Bitmap.createBitmap(320,180,android.graphics.Bitmap.Config.ARGB_8888)
            d.images["vehicle"]=android.graphics.Bitmap.createBitmap(150,80,android.graphics.Bitmap.Config.ARGB_8888)
            d.model=HomeSnapshot(home)
        }
        ui.onNodeWithText("Plugged in",substring=true).assertIsDisplayed()
        ui.onNodeWithText("Electric car").assertDoesNotExist()
        val car=ui.onNodeWithContentDescription("Vehicle artwork",useUnmergedTree=true)
        val position=car.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val chip=ui.onNodeWithText("Plugged in",substring=true).fetchSemanticsNode().boundsInRoot
        check(chip.right<position.left)
        ui.runOnIdle {
            power.put("status","disconnected").put("cable",false)
            d.model=HomeSnapshot(home)
        }
        ui.onNodeWithText("Unplugged",substring=true).assertIsDisplayed()
        check(car.fetchSemanticsNode().boundsInRoot==position)
        ui.runOnIdle {
            power.put("status","charging").put("cable",true)
            d.model=HomeSnapshot(home)
        }
        ui.onNodeWithText("Charging",substring=true).assertIsDisplayed()
        check(car.fetchSemanticsNode().boundsInRoot==position)
        car.performTouchInput { click() }
        ui.runOnIdle { check(d.page=="quick/vehicle") }
        ui.onNodeWithText("Frunk").assertIsDisplayed()
        ui.onNodeWithText("Done").performClick()
        ui.runOnIdle {
            home.getJSONObject("scene").put("car","away")
            power.put("cable",false).put("status","disconnected")
            d.model=HomeSnapshot(home)
        }
        ui.onNodeWithText("Unplugged",substring=true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Vehicle artwork",useUnmergedTree=true).assertDoesNotExist()
        ui.onNodeWithText("Electric car").performClick()
        ui.onNodeWithText("Trunk").assertIsDisplayed()
        check(!vehiclePower(JSONObject(),"Charging").connected)
        check(!vehiclePower(null,"Last report · Charging").charging)
    }

    @Test fun plannerPersistsAndRoutinesStartUnconfigured() {
        val d=ui.activity.display
        val home=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use { it.readText() })
        home.put("wall",true)
        home.getJSONArray("actions").put("devices")
        ui.runOnIdle {
            d.paired=true
            d.wall=true
            d.model=HomeSnapshot(home)
        }
        ui.onNodeWithText("Family").performClick()
        ui.onNodeWithText("Planner").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Oats")
        ui.onNodeWithText("Add").performClick()
        ui.onNodeWithText("Oats").assertIsDisplayed()
        ui.runOnIdle {
            val restored=FamilyPlan(ui.activity)
            restored.load()
            check(restored.items.single().title=="Oats")
        }
        ui.onNodeWithText("Routines").performClick()
        ui.onNodeWithText("Customize").assertIsDisplayed()
        ui.onNodeWithText("Review routine").assertDoesNotExist()
    }
}
