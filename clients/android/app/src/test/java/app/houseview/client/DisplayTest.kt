package app.houseview.client

import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import org.json.JSONObject
import java.util.Date
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h1280dp-port")
class DisplayTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun planningAndPins() {
        fun event(start:Long,end:Long)=WallEvent("Busy","",start,androidx.compose.ui.graphics.Color.White,end)
        val all=event(0,999).copy(allDay=true)
        check(collisionIndices(listOf(event(8,10),all,event(2,8),event(4,7),event(7,8),event(6,6)))==setOf(2,3,4))
        check(leaveTime(all,20)==null && leaveTime(event(1,2),30)==-1799999L)
        check(noteDraft("Leave a note that get milk")=="get milk")
        check(noteDraft("News headlines")==null)
        val store=PinStore(ui.activity)
        val now=System.currentTimeMillis()
        val pin=PinNote("1","Entry","Test","Task",now+60_000)
        store.save(listOf(pin))
        check(store.load(now)==listOf(pin))
        check(store.load(now+60_000).isEmpty())
        check(store.load(now).isEmpty())
        store.save(List(7) { pin.copy(id=it.toString(), until=now+999999999L) })
        check(store.load(now).size==5 && store.load(now).all { it.until<=now+172800000L })
        val flags=ui.activity.applicationInfo.flags
        check(flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP == 0)
        store.hidden=true
        check(PinStore(ui.activity).hidden)
        store.save(emptyList())
        store.hidden=false
    }

    @Test fun modelGeometryAndSunAreBounded() {
        val scene=JSONObject().put("azimuth",180).put("elevation",0)
        val direct=solarVector(scene,180f)
        check(direct[1]==-1f && direct[0]==0f)
        check(solarVector(scene.put("azimuth",90),180f)[0]==1f)
        check(solarVector(scene.put("azimuth",270),180f)[0]==-1f)
        check(solarVector(scene.put("elevation",-30),180f)[2]<0f)
        check(solarVector(JSONObject(),180f).all {it==0f})
        val single="[[0,0,0,1,1,1,255]]"
        val obj=JSONObject().put("bearing",90).put("vehicle",org.json.JSONArray())
            .put("anchors",org.json.JSONArray()).put("levels",org.json.JSONArray("[$single,$single,$single]"))
        check(houseShape(obj).levels.size==3)
        obj.getJSONArray("levels").getJSONArray(0).getJSONArray(0).put(1,101)
        check(runCatching {houseShape(obj)}.isFailure)
    }

    @Test fun unavailableSceneFallsBackAndCameraInterrupts() {
        val display=ui.activity.display
        val sample=ui.activity.assets.open("Birch.json").bufferedReader().use {it.readText()}
        val wall=JSONObject(sample).apply {
            put("wall",true)
            put("scene",JSONObject())
            getJSONArray("actions").put("devices")
        }
        ui.runOnIdle {
            display.paired=true
            display.wall=true
            display.model=HomeSnapshot(wall)
        }
        ui.runOnIdle { display.images["exterior"]=android.graphics.Bitmap.createBitmap(320,180,android.graphics.Bitmap.Config.ARGB_8888) }
        ui.onNodeWithText("3D house").assertDoesNotExist()
        ui.onNodeWithContentDescription("Exterior photo of "+wall.getString("title")).performClick()
        ui.onNodeWithText("3D unavailable").assertExists()
        ui.onNodeWithText("Floor plans").performClick()
        ui.onNodeWithText("3D house").assertDoesNotExist()
        ui.runOnIdle {
            display.open("twin")
            display.showCamera(CameraFocus("door","doorbell"))
            check(display.page.isEmpty())
            display.showCamera(null)
            display.board(draft="Sample")
            check(display.page=="family")
            display.showCamera(CameraFocus("driveway","vehicle"))
            check(display.boardText.isEmpty() && display.page.isEmpty())
            display.showCamera(null)
        }
    }

    private fun backgroundAndResume() {
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitForIdle()
    }

    @Test fun pairedClockKeepsOnlyPublicReadingsOnResume() {
        val display = ui.activity.display
        val sample = ui.activity.assets.open("Birch.json").bufferedReader().use { it.readText() }
        ui.runOnIdle {
            display.paired = true
            display.wall = false
            // Even if a richer snapshot is supplied, the gate can only use its weather.
            display.weather = HomeSnapshot(JSONObject(sample))
        }
        fun time() = DateFormat.getTimeFormat(ui.activity).format(Date())
        ui.onNodeWithText(time(), useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("41°F  ·  Clear night", useUnmergedTree = true).assertIsDisplayed()
        for (privateText in listOf("Birch Cottage", "Electric car", "Media server", "Main floor")) {
            ui.onNodeWithText(privateText, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        ui.onNodeWithText("Explore a sample home").assertDoesNotExist()
        ui.runOnIdle { display.weather = null }
        backgroundAndResume()
        ui.onNodeWithText(time(), useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("Weather unavailable", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("41°F", substring = true, useUnmergedTree = true).assertDoesNotExist()
        ui.onNodeWithText("Unlock").assertIsNotEnabled()
    }

    @Test fun wallDashboardHasArtworkAndNoPinOrExternalControl() {
        val display=ui.activity.display
        val sample=ui.activity.assets.open("Birch.json").bufferedReader().use {it.readText()}
        val wall=JSONObject(sample).apply {
            put("wall",true)
            getJSONArray("actions").put("devices")
        }
        ui.runOnIdle {
            display.paired=true
            display.wall=true
            display.model=HomeSnapshot(wall)
            display.images["exterior"]=android.graphics.Bitmap.createBitmap(320,180,android.graphics.Bitmap.Config.ARGB_8888)
            display.images["vehicle"]=android.graphics.Bitmap.createBitmap(150,80,android.graphics.Bitmap.Config.ARGB_8888)
        }
        ui.onNodeWithContentDescription("Exterior photo of "+wall.getString("title")).assertExists()
        for (sampleAction in listOf("Try rain","Try snow","Back to live"))
            ui.onNodeWithText(sampleAction).assertDoesNotExist()
        ui.onAllNodesWithContentDescription("Thermostat dial",useUnmergedTree=true).assertCountEquals(2)
        ui.onNodeWithContentDescription("Vehicle artwork",useUnmergedTree=true).assertDoesNotExist()
        ui.onNodeWithText("Devices").assertIsDisplayed()
        ui.onNodeWithText("Connect Google Calendar").assertExists()
        ui.onNodeWithText("Lock").assertDoesNotExist()
        ui.onNodeWithText("Main floor").assertIsDisplayed().performClick()
        ui.onNodeWithText("All controls").assertIsDisplayed()
        ui.onNodeWithText("Done").performClick()
        ui.onNodeWithText("Electric car").performClick()
        ui.onNodeWithText("Frunk").assertIsDisplayed()
        ui.onNodeWithText("Trunk").assertIsDisplayed()
        ui.onNodeWithText("Climate").assertIsDisplayed()
        ui.onNodeWithText("All controls").performClick()
        ui.onNodeWithText("Controls").assertExists()
        ui.onNodeWithText("Controls in Home Assistant").assertDoesNotExist()
        backgroundAndResume()
        ui.onNodeWithText("Screen PIN").assertDoesNotExist()
        ui.onNodeWithText("Main floor").assertDoesNotExist()
    }

    @Test fun calendarHidesPrivateAndUncertainTitles() {
        for(level in listOf(null,1,2,999)) {
            org.junit.Assert.assertEquals("Busy",sharedTitle(level,true){error("Private title read")})
        }
        org.junit.Assert.assertEquals("Busy",sharedTitle(3,false){error("Busy-only title read")})
        org.junit.Assert.assertEquals("Busy",sharedTitle(0,true){null})
        for(level in listOf(0,3)) org.junit.Assert.assertEquals("Sample",sharedTitle(level,true){"Sample"})
    }

    @Test fun calendarFourWeeksAndExclusiveEnd() {
        val first=java.time.LocalDate.of(2026,3,1)
        val zone=java.time.ZoneId.of("America/New_York")
        fun start(day:Long)=first.plusDays(day).atStartOfDay(zone).toInstant().toEpochMilli()
        fun utc(day:Long)=first.plusDays(day).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        org.junit.Assert.assertEquals(listOf(first),coveredDays(utc(0),utc(1),true,zone,first))
        org.junit.Assert.assertEquals(listOf(first.plusDays(7)),coveredDays(start(7),start(8),false,zone,first))
        org.junit.Assert.assertEquals(2,coveredDays(start(8)-5000,start(8)+5000,false,zone,first).size)
        org.junit.Assert.assertEquals(28,coveredDays(start(-1),start(35),false,zone,first).size)
        org.junit.Assert.assertTrue(coveredDays(start(28),start(29),false,zone,first).isEmpty())
    }

    @Test fun fourWeekGridAndClimateReview() {
        val first=java.time.LocalDate.of(2026,3,1)
        val sample=listOf(WallEvent("Busy","All day",0L,androidx.compose.ui.graphics.Color.White))
        val action=JSONObject("""{"id":"a","label":"Heat to","value":"64","min":50,"max":90,"step":1,"options":[]}""")
        val row=JSONObject("""{"name":"Sample device","kind":"climate","online":true,"area":"Hall","state":"Heat"}""")
            .put("actions",org.json.JSONArray().put(action))
        var picked:java.time.LocalDate?=null
        var choice:String?=null
        ui.runOnUiThread {
            ui.activity.setContent {
                androidx.compose.foundation.layout.Column {
                    CalendarGrid(first,first,mapOf(first to sample),Modifier.height(520.dp)){picked=it}
                    ControlRow(row,true,false,{}, {_,value->choice=value})
                }
            }
        }
        ui.onNodeWithText("Busy",useUnmergedTree=true).assertExists()
        ui.onNodeWithText("28").performClick()
        org.junit.Assert.assertEquals(first.plusDays(27),picked)
        ui.onNodeWithText("+").performClick()
        org.junit.Assert.assertNull(choice)
        ui.onNodeWithText("Review").performClick()
        org.junit.Assert.assertEquals("65",choice)
    }

    @Test fun packedCalendarKeepsAllFourRowsAtLargerFontSize() {
        val start=java.time.LocalDate.of(2026,12,26)
        val events=(0L..27L).associate { n ->
            start.plusDays(n) to List(if(n==1L) 0 else if(n==2L) 1 else 6) {
                WallEvent("A very long appointment title","10:15 AM – 12:45 PM",0L,androidx.compose.ui.graphics.Color.White)
            }
        }
        var picked:java.time.LocalDate?=null
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,1.3f)){
                    Column(Modifier.size(690.dp,445.dp)){
                        CalendarGrid(start,start,events,Modifier.weight(1f)){picked=it}
                    }
                }
            }
        }
        for(day in 0L..27L) {
            val date=start.plusDays(day)
            val text=if(date.dayOfMonth==1)"Jan 1" else date.dayOfMonth.toString()
            ui.onNodeWithText(text,useUnmergedTree=true).assertIsDisplayed()
        }
        ui.onAllNodesWithText("+",substring=true,useUnmergedTree=true).assertCountEquals(26)
        ui.onNodeWithText("22").performClick()
        org.junit.Assert.assertEquals(start.plusDays(27),picked)
    }

    @Test fun vehicleLidNeedsOneContinuousContact() {
        val calls = mutableListOf<String>()
        val action = JSONObject("""{"id":"a","quick":"open","value":""}""")
        val row = JSONObject("""{"id":"demo","slot":"frunk","kind":"cover","state":"Closed","group":"vehicle","online":true}""")
            .put("actions",org.json.JSONArray().put(action))
        lateinit var controller: QuickSession
        ui.runOnUiThread {
            ui.activity.setContent {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                controller = androidx.compose.runtime.remember {
                    QuickSession("vehicle",scope) { route,_ ->
                        calls.add(route)
                        when(route) {
                            "devices" -> JSONObject().put("devices", org.json.JSONArray().put(row))
                            "review" -> JSONObject().put("review","test")
                            else -> error("Synthetic timeout")
                        }
                    }
                }
                androidx.compose.runtime.LaunchedEffect(Unit) { controller.refresh() }
                Column { CarShortcuts(controller) }
            }
        }
        ui.waitForIdle()
        val frunk = ui.onNodeWithText("Open frunk",useUnmergedTree=true)
        ui.mainClock.autoAdvance = false
        try {
            frunk.performTouchInput { click() }
            ui.mainClock.advanceTimeBy(1100)
            org.junit.Assert.assertEquals(listOf("devices"),calls)
            frunk.performTouchInput { down(center) }
            ui.mainClock.advanceTimeBy(450)
            frunk.performTouchInput { moveTo(center + androidx.compose.ui.geometry.Offset(0f,400f)) }
            ui.mainClock.advanceTimeBy(1100)
            frunk.performTouchInput { up() }
            org.junit.Assert.assertEquals(listOf("devices"),calls)
            frunk.performTouchInput { down(center) }
            ui.mainClock.advanceTimeBy(800)
            org.junit.Assert.assertEquals(listOf("devices"),calls)
            ui.mainClock.advanceTimeBy(300)
            ui.onRoot().performTouchInput { up() }
            org.junit.Assert.assertEquals(listOf("devices","review","confirm"),calls)
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun portraitDemoAndLock() {
        ui.onNodeWithText("Explore a sample home").performClick()
        ui.onNodeWithText("Birch Cottage · Demo").assertIsDisplayed()
        ui.onNodeWithText("Main floor").performScrollTo().performClick()
        ui.onNodeWithText("Humidity · 41%").assertIsDisplayed()
        ui.onNodeWithText("Home").performClick()
        ui.onNodeWithText("Lock").performScrollTo().performClick()
        ui.onNodeWithText("Explore a sample home").assertIsDisplayed()
        ui.onNodeWithText("Birch Cottage · Demo").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land") fun leavingDetailsLocksTheScreen() {
        ui.onNodeWithText("Explore a sample home").performClick()
        ui.onNodeWithText("Electric car").performScrollTo().performClick()
        ui.onNodeWithText("Power · 7.4 kW").assertIsDisplayed()
        backgroundAndResume()
        ui.onNodeWithText("Power · 7.4 kW").assertDoesNotExist()
        ui.onNodeWithText("Explore a sample home").assertIsDisplayed()
    }

    @Test fun leavingSetupClearsUnsubmittedInput() {
        ui.onNode(hasSetTextAction()).performTextInput("sample-not-an-invitation")
        ui.onNodeWithText("Pair screen").assertIsEnabled()
        backgroundAndResume()
        ui.onNodeWithText("Pair screen").assertIsNotEnabled()
    }

    @Test fun wallCalendarWritesOnlyToChosenSyncingCalendars() {
        val allowed=Source(1,"a","One",true,true,true)
        val sources=listOf(allowed,allowed.copy(key="b",writable=false),allowed.copy(key="c",syncing=false),allowed.copy(key="d"))
        check(writableCalendars(sources,setOf("a","b","c"))==listOf(allowed))
        val draft=EventDraft("Example",java.time.LocalDate.of(2026,3,8),java.time.LocalTime.of(2,15),
            java.time.LocalTime.of(3,30),false,true,java.time.ZoneId.of("America/New_York"))
        check(draft.interval()==null)
        check(draft.copy(day=java.time.LocalDate.of(2026,11,1),from=java.time.LocalTime.of(1,30)).interval()==null)
        val full=draft.copy(allDay=true)
        val (start,end)=checkNotNull(full.interval())
        check(start%86400000L==0L && end-start==86400000L)
        val row=full.values(1)
        check(row.getAsString("eventTimezone")=="UTC" && row.getAsLong("calendar_id")==1L)
        check(row.getAsInteger("accessLevel")==android.provider.CalendarContract.Events.ACCESS_PRIVATE)
        check(draft.copy(from=java.time.LocalTime.NOON).interval()==null)
        check(draft.copy(day=draft.day.plusDays(1)).interval()!=null)
    }

    @Test fun dialChangesOnceOnReleaseAndNeverFromAStaleTarget() {
        val action=JSONObject("""{"id":"a","quick":"target","min":"50","max":"80","step":"1","value":"70"}""")
        val target=checkNotNull(dialTarget(action))
        check(angleChange(179.0,-179.0)==2.0 && angleChange(-179.0,179.0)==-2.0)
        check(target.preview(300.0).toInt()==80 && target.preview(-600.0).toInt()==50)
        val calls=mutableListOf<String>()
        val row=JSONObject("""{"group":"first","slot":"zone","id":"room","online":true,"kind":"climate","state":"Heat"}""")
            .put("actions",org.json.JSONArray().put(action))
        var touches=0
        ui.runOnUiThread {
            ui.activity.setContent {
                val scope=androidx.compose.runtime.rememberCoroutineScope()
                val session=androidx.compose.runtime.remember {
                    QuickSession("first",scope) { route,_ ->
                        calls.add(route)
                        when(route) {
                            "devices" -> JSONObject().put("devices",org.json.JSONArray().put(row))
                            "review" -> JSONObject().put("review","test")
                            else -> error("Synthetic timeout")
                        }
                    }
                }
                RotaryDial("70°","Heat",target,session,Modifier.size(160.dp).testTag("dial")) { touches++ }
            }
        }
        val dial=ui.onNodeWithTag("dial")
        dial.performTouchInput { click() }
        ui.waitForIdle()
        check(calls.isEmpty())
        fun spin() {
            dial.performTouchInput {
                down(center+androidx.compose.ui.geometry.Offset(0f,-height*.39f))
                moveTo(center+androidx.compose.ui.geometry.Offset(width*.31f,-height*.25f))
            }
            ui.waitForIdle()
            check(calls.isEmpty())
            dial.performTouchInput { up() }
            ui.waitForIdle()
        }
        spin()
        check(touches==1 && calls==listOf("devices","review","confirm"))
        calls.clear()
        action.put("value","71")
        spin()
        check(calls==listOf("devices"))
    }

    @Test fun wallAlertReturnsToDashboardOrStaysForManualReview() {
        val d=ui.activity.display
        val raw=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use {it.readText()})
            .put("wall",true).put("cameras",org.json.JSONArray("""[{"slot":"door","label":"Front door"},{"slot":"package","label":"Invalid"}]"""))
        val sample=HomeSnapshot(raw)
        check(sample.cameras.size==1)
        ui.runOnIdle {
            d.model=sample
            d.page="talk"
            d.phase="Listening"
        }
        ui.onNodeWithText("Stop and send").assertExists()
        ui.onNodeWithText("Front door").assertExists()
        ui.runOnIdle { d.showCamera(CameraFocus("door","doorbell")) }
        ui.onNodeWithText("Doorbell").assertExists()
        ui.onNodeWithText("Close camera").assertExists()
        check(d.phase.isEmpty() && d.page.isEmpty())
        fun advance(seconds:Long) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(seconds))
            ui.waitForIdle()
        }
        advance(28)
        check(d.camera!=null)
        advance(3)
        check(d.camera==null)
        ui.runOnIdle { d.showCamera(CameraFocus("door","vehicle")) }
        ui.onNodeWithText("Vehicle detected").assertExists()
        ui.runOnIdle {d.keepCamera()}
        advance(31)
        check(d.camera!=null)
        ui.onNodeWithText("Close camera").performClick()
        ui.waitForIdle()
        check(d.camera==null)
    }

    @Test fun recordedVideoReaderHandlesEndOfStream() {
        val source=ClipSource(byteArrayOf(10,20,30))
        val out=ByteArray(5)
        check(source.readAt(1,out,1,4)==2 && out[1].toInt()==20 && out[2].toInt()==30)
        check(source.readAt(3,out,0,2)==-1)
    }

    @Test fun stereoHeroUsesOnlyTheDesignatedQueue() {
        val d=ui.activity.display
        val view=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use {it.readText()})
        view.put("wall",true).getJSONArray("actions").put("devices")
        view.put("music",JSONObject("""{"name":"Example pair","state":"playing","title":"Track sample","volume":0.12}"""))
        ui.runOnIdle { d.model=HomeSnapshot(view) }
        ui.onNodeWithText("Spotify").performClick()
        ui.onNodeWithText("Track sample").assertExists()
        ui.onNodeWithText("Example pair").assertExists()
        ui.onNodeWithText("Pause").assertExists()
        ui.onNodeWithText("Done").performClick()
        ui.waitForIdle()
        check(d.page.isEmpty())
        val row=JSONObject("""{"slot":"stereo","kind":"media_player","state":"Playing","name":"Example pair","id":"test","online":true,"actions":[{"quick":"pause","id":"p"}]}""")
        val rows=org.json.JSONArray().put(row)
        val steps=mutableListOf<String>()
        suspend fun pause()=stereoAction("Example pair","pause","") { route,data ->
            steps.add(route)
            when(route) {
                "devices" -> JSONObject().put("devices",rows)
                "review" -> {
                    check(data?.getString("action")=="p" && data.getString("id")=="test")
                    JSONObject().put("review","fixture")
                }
                else -> JSONObject()
            }
        }
        kotlinx.coroutines.runBlocking {
            pause()
            check(steps==listOf("devices","review","confirm"))
            steps.clear()
            rows.put(row)
            check(runCatching {pause()}.isFailure && steps==listOf("devices"))
        }
    }

    @Test fun cameraDecodingStartsAtFullSizeAndDownsamplesLargeFrames() {
        val bitmap=android.graphics.Bitmap.createBitmap(1024,576,android.graphics.Bitmap.Config.ARGB_8888)
        val output=java.io.ByteArrayOutputStream()
        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,output))
        val bytes=output.toByteArray()
        check(decodeFrame(bytes,1600).width==1024)
        val preview=decodeFrame(bytes,440)
        check(preview.width in 1..616 && preview.height in 1..346)
        check(runCatching {decodeFrame(byteArrayOf(1,2,3),440)}.isFailure)
    }

    @Test fun findingMusicDoesNotTriggerPlaybackAndEachTapOnlySendsOnce() {
        val calls=mutableListOf<Pair<String,JSONObject>>()
        ui.runOnUiThread {
            ui.activity.setContent {
                Column {
                    MusicSearch(true,{true},{ route,data,audio ->
                        check(audio==null)
                        calls.add(route to checkNotNull(data))
                        if(route=="music/search") {
                            val song=JSONObject().put("choice","opaque").put("title","Sample result")
                                .put("detail","Library")
                            JSONObject().put("kind",data.getString("kind"))
                                .put("results",org.json.JSONArray().put(song))
                        } else JSONObject().put("status","accepted")
                    }) {}
                }
            }
        }
        ui.onNodeWithText("Speak request").assertExists()
        ui.onNodeWithText("Playlists").performClick()
        ui.onNodeWithText("Search").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextInput("Play this playlist")
        ui.onNodeWithText("Search").performClick()
        ui.waitForIdle()
        check(calls.single().first=="music/search" && calls.single().second.getString("kind")=="playlist")
        ui.onNodeWithText("Sample result").assertIsDisplayed()
        ui.onNodeWithText("Add to queue").performClick()
        ui.onNodeWithText("Added to queue").assertExists()
        ui.onNodeWithText("Play now").assertDoesNotExist()
        check(calls.last().second.getString("action")=="queue")
        ui.onNodeWithText("Songs").performClick()
        ui.onNodeWithText("Sample result").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("Song")
        ui.onNode(hasSetTextAction()).performImeAction()
        ui.onNodeWithText("Play now").performClick()
        ui.onNodeWithText("Play requested").assertExists()
        check(calls.map{it.first}==listOf("music/search","music/select","music/search","music/select"))
        check(calls.last().second.getString("action")=="now" && calls.last().second.length()==2)
    }

    @Test fun searchStaysInsideSpotifyAndCameraCancelsIt() {
        val d=ui.activity.display
        val view=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use {it.readText()})
        view.put("wall",true).getJSONArray("actions").put("devices")
        view.put("music",JSONObject("""{"name":"Sample speakers","state":"idle","requests":true}"""))
        view.put("cameras",org.json.JSONArray("""[{"slot":"door","label":"Front door"}]"""))
        ui.runOnIdle { d.model=HomeSnapshot(view) }
        ui.onNodeWithText("Spotify").performClick()
        ui.onNodeWithText("Find music").performClick()
        ui.onNodeWithText("Sample speakers").assertExists()
        ui.onNodeWithText("Speak request").assertIsDisplayed()
        ui.onNodeWithText("Search").assertIsNotEnabled()
        ui.onNodeWithText("Now playing").performClick()
        ui.onNodeWithText("Play").assertExists()
        ui.onNodeWithText("Find music").performClick()
        ui.runOnIdle { d.showCamera(CameraFocus("door","doorbell")) }
        ui.onNodeWithText("Speak request").assertDoesNotExist()
        ui.onNodeWithText("Close camera").performClick()
        ui.waitForIdle()
        check(d.page.isEmpty())
    }

    @Test fun staleMusicChoicesNeverPlay() {
        val calls=mutableListOf<String>()
        lateinit var s:MusicRequests
        ui.runOnUiThread {
            ui.activity.setContent {
                val scope=androidx.compose.runtime.rememberCoroutineScope()
                s=androidx.compose.runtime.remember {
                    MusicRequests(scope,{true}) { action,_,_ ->
                        calls.add(action)
                        JSONObject("""{"kind":"track","seconds":1,"results":[{"title":"T","detail":"D","choice":"c"}]}""")
                    }
                }
            }
        }
        ui.runOnIdle { s.edit("Sample");s.search() }
        ui.waitForIdle()
        val hit=s.hits.single()
        ui.runOnIdle {s.edit("Different");s.select(hit,"now");s.search()}
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(1500)
        ui.runOnIdle {s.select(hit,"queue")}
        check(calls==listOf("music/search","music/search") && s.hits.isEmpty())
    }

    @Test fun manualMovesStayInsideOneUnlockedRegion() {
        val rows=org.json.JSONArray()
        listOf(false,true,true,false,true).forEach{rows.put(JSONObject().put("movable",it))}
        check(canMove(rows,1,2) && !canMove(rows,2,4) && !canMove(rows,0,1) && !canMove(rows,2,2))
    }

    @Test fun localShelfDeduplicatesAndRemoves() {
        val data=Shelf(ui.activity)
        val p=Pick("Demo","playlist")
        repeat(2){ data.save("saved",p) }
        check(data.list("saved")==listOf(p) && p.terms=="playlist Demo")
        data.save("saved",p,true)
        check(data.list("saved").isEmpty())
    }
}
