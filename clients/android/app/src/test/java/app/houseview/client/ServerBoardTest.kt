package app.houseview.client

import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w720dp-h1280dp-port-hdpi")
class ServerBoardTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()

    @Test fun heldSleepingAndFailedHaveDifferentPriorities() {
        val data=JSONObject("""{"containers":{"list":[{"name":"A","flag":"sleep"},{"name":"B","flag":"held"},
            {"name":"C","flag":"sick","state":"running"},{"name":"D","flag":"down"}]},
            "disks":{"list":[{"label":"cache","pct":91}]}}""")
        val issues=serverIssues(data)
        check(issues.map {it.urgent}==listOf(true,true,false,false))
        check(issues[0].message=="C · Unhealthy" && issues[2].message=="B · Held by guard")
        check(containerNote(JSONObject().put("flag","sleep"))=="Sleeping by design")
        check(containerNote(JSONObject())=="Status unknown")
        val delayed=JSONObject("""{"ts":1000,"containers":{"ts":960,"list":[{"name":"test","flag":"starting"}]}}""")
        check(serverIssues(delayed).map {it.message}==listOf("Containers · delayed data","test · Starting"))
    }

    @Test fun wallRoutingAndSummaryFallback() {
        val d=ui.activity.display
        val raw=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use{it.readText()})
        raw.put("wall",true).put("serverBoard",true)
        raw.getJSONArray("actions").put("devices")
        ui.runOnIdle { d.paired=true;d.wall=true;d.model=HomeSnapshot(raw) }
        ui.onNodeWithText("Media server").performClick()
        ui.onNodeWithText("History").assertIsDisplayed()
        ui.onNodeWithText("Home").performClick()
        ui.runOnIdle { check(d.page.isEmpty()) }
    }

    @Test fun allSectionsAndSampleAge() {
        val d=ui.activity.display
        val raw=JSONObject(ui.activity.assets.open("Birch.json").bufferedReader().use{it.readText()})
        val model=HomeSnapshot(raw)
        val sample=JSONObject("""{"cpu":{"total":34,"watts":71,"temp_c":53,"mhz":3490,"cores":[20,42,60,13,7,45,21,67],"load":[1.8,1.5,1.2]},
          "mem":{"pct":62,"used":26597266432,"total":42949672960},"net":{"rx_bps":4825000,"tx_bps":950000},
          "plex":{"ok":true,"count":2,"transcodes":1,"direct":1,"kbps":16200,"wan_kbps":7200,"streams":[
          {"user":"viewer01","state":"playing","title":"Midnight on the Lake","sub":"The long way home","where":"WAN",
          "platform":"TV","resolution":"1080p","decision":"direct play","progress":0.6,"offset_ms":3660000,"duration_ms":6100000,
          "vcodec":"HEVC","acodec":"AAC","kbps":9000},
          {"user":"viewer02","state":"paused","title":"High Tide","platform":"Tablet","resolution":"720p","progress":0.21,"decision":"transcode","offset_ms":420000,"duration_ms":2000000,"kbps":7200}]},
          "libraries":{"users":8,"list":[{"name":"Cinema","type":"movie","count":412},{"name":"Shows","type":"series","count":89}]},
          "containers":{"total":2,"running":2,"trouble":0,"list":[{"name":"demo","state":"running","flag":"sick"}]},
          "tautulli":{"by_hour":[1,2,5,7]},"vms":{"list":[{"name":"Test guest","state":"running"}]}}""")
        val now=System.currentTimeMillis()/1000
        sample.put("ts",now)
        check(boardCurrent(sample,now) && !boardCurrent(sample,now+16) && !boardCurrent(sample,now-6))
        ui.runOnIdle {
            ui.activity.setContent {
                HouseTheme { Surface(color=Ink) { ServerBoard(d,model) { path ->
                    if(path=="board") sample.toString().toByteArray()
                    else """{"fast":{"cpu":[10,35,27,50,39,30,27,15,17,20,29,42,40,30]},"slow":{"cpu":[5,20,15]}}""".toByteArray()
                } } }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("viewer01").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Midnight on the Lake").assertIsDisplayed()
        ui.onNodeWithText("Review").performClick()
        ui.onNodeWithText("Close").performClick()
        for((tab,target) in mapOf("System" to "Resources","Containers" to "demo","Storage" to "Volumes",
            "Virtual machines" to "Test guest","Downloads" to "Requests","History" to "Plays by day","Upkeep" to "Backups")) {
            ui.onAllNodesWithText(tab).onFirst().performClick()
            ui.onNodeWithText(target).assertIsDisplayed()
            if(tab=="System")ui.onNodeWithText("24 hours").performClick()
        }
    }
}
