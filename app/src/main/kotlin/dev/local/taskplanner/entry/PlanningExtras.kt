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

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import java.time.temporal.ChronoUnit

internal data class Capture(val title:String,val date:LocalDate?,val time:Long?,val kind:EntryType)
internal fun parseCapture(text:String,today:LocalDate):Capture {
    val token=Regex("今天|明天|后天|下?周[一二三四五六日天]|[0-9]{1,2}月[0-9]{1,2}日").find(text)?.value
    val date=when(token){
        "今天"->today
        "明天"->today.plusDays(1)
        "后天"->today.plusDays(2)
        null->null
        else-> if("周" in token) {
            val weekday="一二三四五六日".indexOf(token.last().let{if(it=='天') '日' else it})+1
            val delta=weekday-today.dayOfWeek.value
            today.plusDays(delta.toLong()+if("下" in token||delta<0)7 else 0)
        } else runCatching { LocalDate.of(today.year,token.substringBefore("月").toInt(),token.substringAfter("月").dropLast(1).toInt()) }.getOrNull()
    }
    val match=Regex("(下午|晚上|上午)?([01]?[0-9]|2[0-3])[:：点]([0-5][0-9])?分?").find(text)
    val stamp=match?.let{
        val h=it.groupValues[2].toInt()
        (date ?: today).atMinute((h+if(it.groupValues[1] in listOf("下午","晚上")&&h<12)12 else 0)*60+(it.groupValues[3].toIntOrNull() ?: 0))
    }
    val type=when { text.startsWith("项目 ") -> EntryType.PROJECT; text.startsWith("想法 ") -> EntryType.IDEA;else->EntryType.TASK }
    val title=text.removePrefix("项目 ").removePrefix("想法 ").replaceFirst(token.orEmpty(),"").replaceFirst(match?.value.orEmpty(),"").replace("截止","").trim()
    return Capture(title.ifBlank {text},date,stamp,type)
}

@Composable internal fun ReferenceTools(value:String,change:(String)->Unit) {
    val context=LocalContext.current
    val pick=rememberLauncherForActivityResult(OpenDocument()){ uri->
        if(uri!=null) runCatching {
            context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            change((value+"\n"+uri.toString()).trim())
        }.onFailure { android.widget.Toast.makeText(context,"文件不支持持久授权",android.widget.Toast.LENGTH_SHORT).show() }
    }
    EntryButton("关联本机图片或文档",{pick.launch(arrayOf("*/*"))})
    EntryText("仅保存引用，其他设备需要重新关联本机文件。",12,EntryMuted)
    for(line in value.lines().filter { it.startsWith("https://")||it.startsWith("content://") }){
        EntryButton("打开 · "+Uri.decode(line.substringAfterLast('/')).takeLast(30),{
            runCatching {
                val uri=Uri.parse(line)
                val intent=Intent(Intent.ACTION_VIEW,uri)
                if(uri.scheme=="content") {
                    require(context.contentResolver.persistedUriPermissions.any { it.uri==uri && it.isReadPermission })
                    intent.setDataAndType(uri,context.contentResolver.getType(uri) ?: "*/*")
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(intent)
            }.onFailure { android.widget.Toast.makeText(context,"无法打开，请重新关联",android.widget.Toast.LENGTH_SHORT).show() }
        })
    }
}

@Composable internal fun Markdown(value:String) {
    if(value.isBlank()) return
    var show by remember {mutableStateOf(false)}
    EntryButton(if(show)"收起预览" else "Markdown 预览",{show=!show})
    if(show) for(s in value.lines()){
        val title=s.startsWith("#")
        EntryText(s.trimStart('#',' ').replace("**","").replaceFirst(Regex("^- "),"• "),
            if(title)18 else 14,if(title)EntryAccent else EntryInk,title||s.startsWith("**"))
    }
}

internal fun weekSave(entries:List<PlannerEntry>,monday:LocalDate):String {
    val a=monday.atMinute(0)
    val b=monday.plusWeeks(1).atMinute(0)
    val rows=entries.filterNot { it.isArchived || it.inInbox }.mapNotNull { e->
        val slots=readSchedule(e.properties[TIME_BLOCKS]).filter { it.start!=null && it.start in a until b }
        if(slots.isEmpty()) null else e.copy(properties=mapOf(TIME_BLOCKS to slots.encodeSchedule()))
    }
    return PlannerData(rows,emptyList(),Timetable()).records().encode()
}

internal fun weekApply(raw:String,date:LocalDate,current:List<PlannerEntry>):List<PlannerEntry> {
    val old=raw.decodeRecords().toData().entries
    val first=old.flatMap { it.timeBlocks() }.minOfOrNull { it.plannedStartAtEpochMillis }?.localDate() ?: return emptyList()
    val monday=first.minusDays(first.dayOfWeek.value-1L)
    val delta=ChronoUnit.DAYS.between(monday,date.minusDays(date.dayOfWeek.value-1L))
    fun shift(t:Long)=Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).plusDays(delta).toInstant().toEpochMilli()
    return old.mapNotNull { e->
        val cur=current.find { it.id==e.id && !it.isArchived && !it.inInbox && it.type.hasSchedule }
        val slots=readSchedule(e.properties[TIME_BLOCKS]).map {
            ScheduleSlot(start=shift(it.start!!),end=it.end?.let(::shift))
        }.filterNot { s->cur?.timeBlocks()?.any { it.plannedStartAtEpochMillis==s.start && it.plannedEndAtEpochMillis==s.end }==true }
        if(slots.isEmpty()) null else slots.fold(cur ?: e.copy(id=UUID.randomUUID(),properties=emptyMap())) { x,s->x.schedule(s) }
    }
}

@Composable internal fun WeekTools(planner:PlannerState,date:LocalDate,close:()->Unit) {
    val table=planner.timetable ?: return
    val entries=planner.entries.orEmpty()
    val monday=date.minusDays(date.dayOfWeek.value-1L)
    var name by rememberSaveable {mutableStateOf("")}
    Dialog(onDismissRequest=close){
        Column(Modifier.background(Paper,CardShape).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            EntryText("$monday 所在周",16,bold=true)
            EntryText("保存及套用本周时间块，课程按课表保留。套用优先沿用原事项。",13,EntryMuted)
            EntryTextInput("周模板名称",name,{name=it})
            EntryButton("保存周模板",{planner.extra("week/$name",weekSave(entries,monday),close)},
                enabled=name.isNotBlank() && "week/$name" !in table.extras)
            for((k,v) in table.extras.filterKeys{it.startsWith("week/")}) {
                val changes=weekApply(v,date,entries)
                Row {
                    EntryButton("套用 ${k.substringAfter('/')} · ${changes.size} 项",{planner.batch(changes);close()},
                        Modifier.weight(1f),enabled=changes.isNotEmpty())
                    EntryButton("删除",{planner.extra(k,null)},color=EntryDanger)
                }
            }
            val prefs=LocalContext.current.getSharedPreferences("planning",0)
            val windows=gaps(date,scheduleFor(date,entries,table),prefs.getInt("begin",420),prefs.getInt("end",1380)).flatMap { gap->
                (gap.first..(gap.last+1-45) step 60).filter { date.atMinute(it)>System.currentTimeMillis() }
            }
            val suggestions=recommendations(entries,System.currentTimeMillis(),"","",false).filter {
                it.type==EntryType.TASK && it.timeBlocks().none { b->b.endOrStart>System.currentTimeMillis() }
            }.zip(windows).take(4)
            EntryText("$date · 空档排期建议",16,bold=true)
            for((e,start) in suggestions) EntryText("%02d:%02d  ".format(start/60,start%60)+e.title,14)
            EntryButton("采纳建议 · 每项 45 分钟",{
                planner.batch(suggestions.map { (e,start)->e.schedule(ScheduleSlot(start=date.atMinute(start),end=date.atMinute(start+45))) })
                close()
            },enabled=suggestions.isNotEmpty())
            EntryButton("关闭",close)
        }
    }
}
