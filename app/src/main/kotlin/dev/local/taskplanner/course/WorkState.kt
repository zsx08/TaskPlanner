package dev.local.taskplanner.course

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.entry.*
import dev.local.taskplanner.navigation.PlannerState
import org.json.JSONObject
import java.time.LocalDate

internal fun Course.intervals()=spacing.replace('，',',').split(',').mapNotNull { it.trim().toIntOrNull()?.takeIf { n->n in 1..365 } }.take(20)
internal fun Course.validSpacing()=intervals().size==spacing.replace('，',',').split(',').size
internal data class WorkState(
    val title:String="",val parts:List<String> = emptyList(),val checked:Set<Int> = emptySet(),
    val rating:String="",val cancelled:Boolean=false,
    // Null inherits the course rule. Zero clears it for this occurrence.
    val deadline:Long?=null
) {
    fun encode()=JSONObject().put("title",title).put("parts",parts.joinToString("\n"))
        .put("checked",checked.joinToString(",")).put("rating",rating).put("cancelled",cancelled).put("deadline",deadline).toString()
    companion object {
        fun decode(raw:String?):WorkState {
            if(raw.isNullOrEmpty()) return WorkState()
            val j=JSONObject(raw)
            return WorkState(j.optString("title"),j.optString("parts").lines().filter(String::isNotBlank),
                j.optString("checked").split(',').mapNotNull(String::toIntOrNull).toSet(),j.optString("rating"),j.optBoolean("cancelled"),j.optString("deadline").toLongOrNull())
        }
    }
}
@Composable internal fun WorkDialog(item:AssignedWork,table:Timetable,planner:PlannerState,close:()->Unit) {
    val k=item.key
    val old=WorkState.decode(table.work[k])
    var deadline by rememberSaveable(k) { mutableStateOf(item.deadline?.toString().orEmpty()) }
    var title by rememberSaveable { mutableStateOf(old.title) }
    var lines by rememberSaveable { mutableStateOf(old.parts.joinToString("\n")) }
    var checked by remember { mutableStateOf(old.checked) }
    var rating by rememberSaveable { mutableStateOf(old.rating) }
    val parts=lines.lines().filter(String::isNotBlank)
    fun save(cancel:Boolean) {
        val done=checked.filterTo(mutableSetOf()){it in parts.indices}
        val state=WorkState(title,parts,done,rating,cancel,
            if(deadline==item.deadline?.toString().orEmpty()) old.deadline else deadline.toLongOrNull() ?: 0L)
        var next=table.copy(work=table.work+(k to state.encode()))
        if(!cancel && parts.isNotEmpty() && (done.size==parts.size)!=(k in table.completed)) next=next.toggle(k,LocalDate.now())
        planner.saveTimetable(next,close)
    }
    Dialog(onDismissRequest=close){
        Column(Modifier.background(Paper,CardShape).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            EntryText("${item.date} · ${item.title}",17,bold=true)
            EntryTextInput("本次内容",title,{title=it},multiline=true)
            if(!item.isReview) EntryDateInput("本次截止时间（选填）",deadline,{deadline=it},showTodayShortcut=true)
            EntryTextInput("子任务 · 每行一项",lines,{lines=it},multiline=true)
            parts.forEachIndexed { i,s ->EntryButton((if(i in checked) "✓ " else "□ ")+s,
                { checked=if(i in checked) checked-i else checked+i },filled=i in checked) }
            if(item.isReview) EntryChoiceInput("掌握情况",rating,listOf("困难","一般","掌握").map { FieldChoice(it,it) },
                {rating=it})
            if(item.isReview) EntryText("困难会在完成次日再复习，掌握后停止本轮间隔复习。",12,EntryMuted)
            Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                EntryButton("返回",close)
                EntryButton("取消本次",{save(true)},color=EntryDanger)
                EntryButton("保存",{save(false)},filled=true)
            }
        }
    }
}
