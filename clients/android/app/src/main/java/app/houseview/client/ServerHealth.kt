package app.houseview.client

import org.json.JSONObject

internal data class ServerIssue(val message:String,val urgent:Boolean=false)
internal fun containerNote(r:JSONObject)=when(r.optString("flag").lowercase()) {
    "down" -> "Down"
    "sick" -> "Unhealthy"
    "starting" -> "Starting"
    "held" -> "Held by guard"
    "sleep" -> "Sleeping by design"
    "ok" -> r.optString("state","Running")
    else -> "Status unknown"
}

// Mirror the collector's operating states without passing through free-form alert text.
internal fun serverIssues(data:JSONObject):List<ServerIssue> = buildList {
    fun addIssue(message:String,urgent:Boolean=false){add(ServerIssue(message,urgent))}
    fun rows(group:String,key:String="list"):List<JSONObject> {
        val a=data.optJSONObject(group)?.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull {a.optJSONObject(it)}
    }
    val stamp=data.optLong("ts")
    // Source jobs refresh independently of the two-second overall sample.
    val maxAges=mapOf("containers" to 30,"vms" to 60,"disks" to 90,"nvme" to 240,"books" to 90,
        "backups" to 240,"plex" to 30,"plex_server" to 480,"arrs" to 180,"seerr" to 240,"tautulli" to 240)
    if(stamp>0) for((key,limit) in maxAges) {
        val at=data.optJSONObject(key)?.optLong("ts") ?: continue
        if(stamp-at !in -10L..limit.toLong()) addIssue(key.replace('_',' ').replaceFirstChar { it.uppercase() }+" · delayed data")
    }
    if(data.optJSONObject("plex")?.opt("ok")==false)addIssue("Plex unavailable",true)
    if(data.optJSONObject("stream_mount")?.opt("up")==false)addIssue("Stream mount down",true)
    for(r in rows("nvme")) {
        when {
            r.optInt("critical_warning")!=0 -> addIssue("NVMe critical warning",true)
            r.optBoolean("rising") -> addIssue("NVMe media errors rising",true)
            r.optBoolean("suspect") -> addIssue("Check NVMe health")
        }
    }
    for(r in rows("containers")) {
        val flag=r.optString("flag").lowercase()
        if(flag!="ok" && flag!="sleep")
            addIssue(r.optString("name")+" · "+containerNote(r),flag=="sick" || flag=="down")
    }
    for(r in rows("disks")) {
        val used=r.optDouble("pct")
        if(r.opt("mounted")==false)addIssue(r.optString("label")+" offline",true)
        else if(used>=90)addIssue(r.optString("label")+" · "+used.toInt()+"% full",used>=97)
    }
    for(r in rows("backups","runs"))if(r.opt("ok")==false) {
        val old=r.optBoolean("before_rebuild")
        addIssue(r.optString("mode")+if(old)" backup predates rebuild · failed" else " backup failed",!old)
    }
    val guard=data.optJSONObject("books")
    if(guard?.opt("whole")==false)addIssue("Audiobook library incomplete")
    else if(guard?.optBoolean("hold")==true)addIssue("Audiobook guard active")
    for(r in rows("vms")) if(r.optString("state")!="running") addIssue(r.optString("name")+" · "+r.optString("state"))
    for(r in rows("arrs")) {
        if(r.opt("ok")==false)addIssue(r.optString("label")+" unavailable",true)
        else if(r.optInt("warnings")>0)addIssue(r.optString("label")+" · "+r.optInt("warnings")+" need attention")
    }
    val plex=data.optJSONObject("plex_server")
    if(plex!=null) {
        if(!plex.isNull("remote") && plex.optString("remote")!="mapped")addIssue("Check Plex remote access")
        if(!plex.isNull("signin") && plex.optString("signin")!="ok")addIssue("Check Plex sign-in")
    }
}.sortedByDescending {it.urgent}
