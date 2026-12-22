package dev.local.taskplanner.entry

import android.app.AlertDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.navigation.*
import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.sync.*
import dev.local.taskplanner.course.*
import java.time.*
import java.util.UUID
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun PlannerTools(planner:PlannerState,initial:String="",closed:()->Unit={}) {
    var tool by rememberSaveable { mutableStateOf(initial) }
    if(initial.isEmpty()) LazyRow(Modifier.padding(bottom=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        items(listOf("外观设置","回顾统计","行动推荐","事项模板","导入导出","首页布局")) { label ->
            EntryButton(label,{tool=label})
        }
    }
    if(tool.isBlank()) return
    fun close() { tool="";closed() }
    Dialog(onDismissRequest=::close) {
        Column(Modifier.fillMaxWidth().background(Paper,CardShape).padding(15.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                EntryText(tool,20,bold=true,modifier=Modifier.weight(1f))
                EntryButton("关闭",::close)
            }
            planner.error?.let {EntryText(it,13,EntryDanger)}
            Column(Modifier.weight(1f,false).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                when(tool) {
                    "回顾统计"->Review(planner)
                    "事项模板"->Templates(planner)
                    "行动推荐"->Suggestions(planner,::close)
                    "导入导出"->Exchange(planner)
                    "外观设置"->AppearanceSettings()
                    "首页布局"->LayoutSettings(planner)
                }
            }
        }
    }
}

internal data class ReviewNumbers(
    val finished:Int,val subtasks:Int,val failed:Int,val routines:Int,val work:Int,
    val projects:Int,val hourly:Map<Int,Int>,val area:Map<String,Long>
)
internal fun report(data:PlannerData,a:LocalDate,b:LocalDate):ReviewNumbers {
    val entries=data.entries.filterNot { it.inInbox }
    val start=a.atMinute(0)
    val end=b.atMinute(1440)
    val day=PlannerDay.current()
    val stamps=entries.flatMap { EntryProgress.decode(it.properties[SUBTASK_PROGRESS]).marked.values }.filter { it.taskId==null }.mapNotNull { it.completedAt }.filter { it in start until end }
    val tasks=entries.filter { it.type==EntryType.TASK }
    val finished=tasks.count { e->
        val p=e.progress(day)
        val time=p.marked.values.mapNotNull { it.completedAt }.maxOrNull() ?: e.properties[ARCHIVED_AT]?.toLongOrNull()?.minus(1)
        time!=null && time in start until end && (e.success || !e.isArchived && p.finished)
    }
    fun sums(f:EntryField)=entries.groupBy { e->data.options.find { it.id==e.properties[f] }?.label ?: "未分类" }
        .mapValues { (_,group)->group.sumOf { e->e.timeBlocks().sumOf {
            (minOf(end,it.endOrStart)-maxOf(start,it.plannedStartAtEpochMillis)).coerceAtLeast(0L)/60000
        } } }.filterValues { it>0 }
    var routine=0
    for(e in entries.filter { it.isDaily }) {
        val r=Routine(e.properties)
        var date=a
        while(date<=b){ routine+=r.times(date);date=date.plusDays(1) }
    }
    return ReviewNumbers(finished,stamps.size,tasks.count { it.archiveGroup=="失败" && it.properties[ARCHIVED_AT]?.toLongOrNull()?.let { t-> t in start until end }==true },
        routine,data.timetable.checkedOn.count { (k,d)->k.count { it=='/' }>=2 && d>=a.toString() && d<=b.toString() },
        entries.filter { it.properties[TOUCHED]?.toLongOrNull()?.let { t-> t in start until end }==true }
            .mapNotNull { if(it.type==EntryType.PROJECT) it.id.toString() else it.properties[PROJECT] }.distinct().size,
        stamps.groupingBy { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).hour }.eachCount(),sums(AREA))
}

@Composable private fun Review(planner:PlannerState) {
    val table=planner.timetable ?: return
    val data=PlannerData(planner.entries.orEmpty(),planner.options,table)
    var unit by rememberSaveable { mutableStateOf("周") }
    var date by rememberSaveable { mutableStateOf(LocalDate.now()) }
    EntryChoiceInput("周期",unit,listOf("日","周","月","学期").map {FieldChoice(it,it)},{unit=it},optional=false)
    DateOnly("查看日期",date.toString(),"今天"){ date=if(it.isBlank()) LocalDate.now() else LocalDate.parse(it) }
    val week=date.minusDays(date.dayOfWeek.value-1L)
    val term=table.ranges().values.firstOrNull { date in it.start..it.end }
    if(unit=="学期" && term==null) { EntryText("该日期不在已设置的学期内");return }
    val (a,b)=when(unit){
        "日" -> date to date
        "周" -> week to week.plusDays(6)
        "月" -> date.withDayOfMonth(1) to date.withDayOfMonth(date.lengthOfMonth())
        else -> term!!.start to term.end
    }
    EntryText("$a  –  $b",14,EntryAccent,true)
    val n=remember(data,a,b){report(data,a,b)}
    EntryText("完成任务 ${n.finished} · 子任务打勾 ${n.subtasks}\n推进项目 ${n.projects} · 例行打卡 ${n.routines}\n课程任务完成 ${n.work} · 取消计划 ${n.failed}")
    if(n.finished+n.failed>0) EntryText("已结项任务取消率 ${n.failed*100/(n.finished+n.failed)}%",14)
    val slots=remember(data,a,b) {data.entries.filterNot {it.inInbox}.flatMap { readSchedule(it.properties[TIME_BLOCKS]) }
        .filter { it.start?.localDate()?.let { day-> day in a..b }==true }}
    EntryText("安排 ${slots.size} 段 · 完成 ${slots.count {it.result=="完成"}} · 中断 ${slots.count {it.result=="中断"}} · 跳过 ${slots.count {it.result=="跳过"}}",13,EntryMuted)
    for(slot in slots.filter {it.note.isNotBlank()}) EntryText(slot.start!!.ideaTime()+" "+slot.note,13)
    EntryText("打勾时段分布",15,bold=true)
    EntryText(n.hourly.toSortedMap().map { "${it.key}时 ${it.value} 次" }.joinToString("  ").ifBlank{"暂无记录"},13)
    EntryText("任务与日程安排时长 · 重叠按条目分别计算",13,EntryMuted)
    run {
        val values=n.area
        EntryText("领域",16,bold=true)
        val total=values.values.sum()
        for((name,min) in values.entries.sortedByDescending { it.value }) {
            EntryText("$name  ${min/60} 时 ${min%60} 分   ${100*min/total}%",13)
            Box(Modifier.fillMaxWidth().height(5.dp).background(Mint)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(min.toFloat()/total).background(EntryAccent))
            }
        }
    }
    EntryText("目标进展 · 当前",16,bold=true)
    for(g in data.entries.filter { !it.inInbox && !it.isArchived && it.type==EntryType.GOAL })
        EntryText(g.title+"  ${g.groupPercent(data.entries,planner.day)}%",14)
    EntryText("例行与兴趣记录",16,bold=true)
    for(e in data.entries.filter { it.isDaily && !it.inInbox }) EntryText(e.title+"  "+Routine(e.properties).rate(a,b),14)
    val backlog=remember(table,planner.day){ table.assignmentsOn(LocalDate.now()).count{it.key !in table.completed} }
    EntryText("当前待处理课程任务  $backlog",14)
    var trend by remember(table,a,b,planner.day) { mutableStateOf(emptyList<Pair<LocalDate,Int>>()) }
    LaunchedEffect(table,a,b,planner.day) {
        trend=withContext(Dispatchers.Default){
            val last=minOf(b,LocalDate.now())
            (6L downTo 0L).map { last.minusDays(it) }.filter {it>=a}.map { d->
                val future=table.checkedOn.filterValues { it>d.toString() }.keys
                val snapshot=table.copy(completed=table.completed-future,checkedOn=table.checkedOn-future)
                d to snapshot.assignmentsOn(d).count { it.key !in snapshot.completed }
            }
        }
    }
    if(trend.isNotEmpty()) {
        EntryText("期内最近七天积压 · 按现有课表和完成日回推",12,EntryMuted)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)){
            val peak=trend.maxOf { it.second }.coerceAtLeast(1)
            for((d,v) in trend) Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                EntryText(v.toString(),12,EntryAccent)
                Box(Modifier.fillMaxWidth().height((2+v*50/peak).dp).background(Mint))
                EntryText("${d.monthValue}/${d.dayOfMonth}",11,EntryMuted)
            }
        }
    }
    val k="review/$unit/$a"
    var note by rememberSaveable(k){mutableStateOf(table.extras[k].orEmpty())}
    EntryTextInput("本期成果、阻碍和下一步",note,{note=it},multiline=true)
    Markdown(note)
    EntryButton("保存${unit}回顾",{planner.extra(k,note)},filled=true,enabled=!planner.busy && note!=table.extras[k])
    if(note.isNotEmpty() && note==table.extras[k]) EntryText("已保存",13,EntryAccent)
}
