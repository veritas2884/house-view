package app.houseview.client

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal val planKinds=listOf("Grocery","Chore","Dinner","Note","Countdown","Reminder")
internal data class PlanItem(val id:String,val kind:String,val title:String,val start:LocalDate,
    val repeat:Int=0,val done:LocalDate?=null) {
    fun occurs(day:LocalDate):Boolean {
        if(kind=="Grocery") return done==null || done==day
        val n=ChronoUnit.DAYS.between(start,day)
        return n==0L || (n>0 && repeat in listOf(1,7) && n%repeat==0L)
    }
    fun completed(day:LocalDate)=done!=null && (repeat==0 || done==day)
    fun line(day:LocalDate):String {
        val n=ChronoUnit.DAYS.between(day,start)
        return if(kind=="Countdown") when(n) {
            0L -> "$title today"
            1L -> "$title tomorrow"
            else -> "$n days to $title"
        } else "$kind · $title"
    }
}

internal class FamilyPlan(context:Context) {
    private val prefs=context.getSharedPreferences("family_plan",Context.MODE_PRIVATE)
    var items by mutableStateOf(emptyList<PlanItem>())
        private set
    var error by mutableStateOf(false)
        private set

    fun clearMemory() { items=emptyList() }
    fun load() {
        runCatching {
            val a=JSONArray(prefs.getString("items","[]"))
            items=List(a.length()) { i ->
                val r=a.getJSONObject(i)
                PlanItem(r.getString("id"),r.getString("kind"),r.getString("title"),
                    LocalDate.parse(r.getString("date")),r.optInt("repeat"),
                    r.optString("done").takeIf(String::isNotEmpty)?.let(LocalDate::parse))
            }
        }.onSuccess {error=false}.onFailure {error=true;clearMemory()}
    }
    fun save(next:List<PlanItem>):Boolean {
        if(error || next.size>250)return false
        val a=JSONArray()
        next.forEach { row -> a.put(JSONObject().put("id",row.id).put("title",row.title)
            .put("kind",row.kind).put("date",row.start.toString()).put("repeat",row.repeat)
            .put("done",row.done?.toString().orEmpty())) }
        prefs.edit().putString("items",a.toString()).apply()
        items=next
        return true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FamilyPlanner(d:Display) {
    val plan=d.familyPlan
    val today=wallMinute().toInstant().atZone(ZoneId.systemDefault()).toLocalDate()
    var day by remember {mutableStateOf(d.planDate ?: today)}
    var kind by remember { mutableStateOf(if(d.planDate!=null) "Note" else "Grocery") }
    var repeat by remember(kind) { mutableIntStateOf(0) }
    var text by remember {mutableStateOf("")}
    var pick by remember {mutableStateOf(false)}
    var remove by remember {mutableStateOf<PlanItem?>(null)}
    val fmt=DateTimeFormatter.ofPattern("EEE, MMM d")
    val rows=plan.items
    if(plan.error) {
        Text("Planner unavailable. Reopen Family to retry.")
        return
    }
    Text("Shared on this wall",style=MaterialTheme.typography.titleLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        planKinds.forEach { k -> FilterChip(kind==k,{kind=k},{Text(k)}) }
    }
    if(kind!="Grocery") Row(verticalAlignment=Alignment.CenterVertically) {
        OutlinedButton(onClick={day=day.minusDays(1)}) {Text("‹")}
        TextButton(onClick={pick=true}){Text(day.format(fmt))}
        OutlinedButton(onClick={day=day.plusDays(1)}){Text("›")}
        TextButton(onClick={day=today}){Text("Today")}
    }
    if(pick) {
        val state=rememberDatePickerState(initialSelectedDateMillis=day.toEpochDay()*86400000L)
        DatePickerDialog(onDismissRequest={pick=false},confirmButton={
            TextButton(onClick={state.selectedDateMillis?.let {day=Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()};pick=false}){Text("Choose")}
        },dismissButton={ TextButton(onClick={pick=false}){Text("Cancel")} }) {DatePicker(state)}
    }
    if(kind=="Chore" || kind=="Reminder") Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        listOf(0 to "Once",1 to "Daily",7 to "Weekly").forEach { (n,label) ->
            FilterChip(repeat==n,{repeat=n},{Text(label)})
        }
    }
    val start=if(kind=="Grocery") today else day
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text,{text=it.take(100)},singleLine=true,label={Text(if(kind=="Grocery") "Add to shopping list" else kind)},modifier=Modifier.weight(1f))
        Button(onClick={
            val item=PlanItem(UUID.randomUUID().toString(),kind,text.trim(),start,repeat)
            if(plan.save(rows+item)) text=""
        },enabled=text.isNotBlank() && rows.size<250 && (kind!="Countdown" || !day.isBefore(today))) { Text("Add") }
    }
    if(rows.size>=250)Text("Planner full. Remove finished items to add more.")
    val list=rows.filter { it.kind==kind && (it.kind!="Dinner" || it.start in day..day.plusDays(6)) }
        .sortedWith(compareBy({it.completed(start)},{it.start}))
    if(kind=="Dinner") Text("Seven nights from "+day.format(fmt),style=MaterialTheme.typography.titleMedium)
    if(list.isEmpty()) Text(when(kind) {
        "Grocery" -> "Groceries stay on this wall until checked off."
        "Dinner" -> "Pick a date and add a meal. The week appears here."
        else -> "Nothing saved here yet."
    },color=Muted)
    list.forEach { row ->
        val recurring=row.repeat>0
        val occurrence=if(recurring) today else start
        val done=row.completed(occurrence)
        val canCheck=row.kind=="Grocery" || (row.kind in listOf("Chore","Reminder") && (!recurring || row.occurs(today)))
        Row(Modifier.fillMaxWidth().background(Deep,RoundedCornerShape(12.dp)).padding(6.dp),
            verticalAlignment=Alignment.CenterVertically) {
            if(canCheck) Checkbox(done,{on->
                plan.save(rows.map { if(it.id==row.id) it.copy(done=if(on) occurrence else null) else it })
            })
            Column(Modifier.weight(1f).padding(horizontal=8.dp)) {
                Text(if(row.kind=="Countdown" && !row.start.isBefore(today)) row.line(today) else row.title)
                if(row.kind!="Grocery") Text(row.start.format(fmt)+when(row.repeat) {
                    1 -> " · Daily"
                    7 -> " · Weekly"
                    else -> ""
                },style=MaterialTheme.typography.labelMedium,color=Ice)
            }
            TextButton(onClick={remove=row}) { Text("Remove") }
        }
    }
    remove?.let { item ->
        AlertDialog(onDismissRequest={remove=null},title={Text(if(item.repeat>0) "Remove recurring item?" else "Remove item?")},
            text={Text(item.title)},confirmButton={TextButton({plan.save(rows.filterNot { it.id==item.id });remove=null}) {Text("Remove")}},
            dismissButton={TextButton({remove=null}) {Text("Cancel")}})
    }
}
