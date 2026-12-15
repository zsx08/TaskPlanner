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

import java.time.format.DateTimeFormatter
import java.io.OutputStream
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import kotlinx.coroutines.*

internal fun calendarText(data:PlannerData):String {
    val utc=DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    fun time(t:Long)=utc.format(Instant.ofEpochMilli(t))
    fun escape(s:String)=s.replace("\\","\\\\").replace("\r","").replace("\n","\\n").replace(",","\\,").replace(";","\\;")
    val lines=mutableListOf("BEGIN:VCALENDAR","VERSION:2.0","PRODID:-//TaskPlanner//CN")
    fun event(key:String,name:String,place:String,start:Long,end:Long?){
        lines+=listOfNotNull("BEGIN:VEVENT","UID:$key@planner","DTSTAMP:"+time(System.currentTimeMillis()),"DTSTART:"+time(start),
            end?.let { "DTEND:"+time(it) },"SUMMARY:"+escape(name),"LOCATION:"+escape(place),"END:VEVENT")
    }
    for(e in data.entries.filter { !it.inInbox && !it.isArchived }) for(b in e.timeBlocks())
        event(b.id.toString(),e.title,e.properties[LOCATION].orEmpty(),b.plannedStartAtEpochMillis,b.plannedEndAtEpochMillis)
    val dates=mutableSetOf<LocalDate>()
    for(term in data.timetable.ranges().values){
        var date=term.start
        while(date<=term.end && date<=term.start.plusWeeks(54)){ dates+=date;date=date.plusDays(1) }
    }
    data.timetable.courses.flatMap { it.exams }.forEach { dates += LocalDate.parse(it.date) }
    for(d in dates) for(l in data.timetable.lessonsOn(d)) event(l.key,l.course.name,l.course.location,l.startMillis,
        d.atTime(l.course.end).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
    return (lines+"END:VCALENDAR").joinToString("\r\n",postfix="\r\n")
}

internal fun calendarRead(text:String):List<PlannerEntry>{
    require("BEGIN:VCALENDAR" in text)
    return text.replace("\r","").replace("\n ","").split("BEGIN:VEVENT").drop(1).map { block->
        val lines=block.substringBefore("END:VEVENT").lines()
        fun prop(name:String)=lines.firstOrNull { it.substringBefore(':').substringBefore(';')==name }.orEmpty()
        fun value(name:String)=prop(name).substringAfter(':',"").replace("\\, ",", ").replace("\\,",",").replace("\\;", ";").replace("\\n","\n").replace("\\\\","\\")
        fun time(k:String):Long{
            val raw=value(k)
            val zone=if(raw.endsWith('Z')) ZoneOffset.UTC else if("TZID=" in prop(k))
                ZoneId.of(prop(k).substringAfter("TZID=").substringBefore(':').substringBefore(';')) else ZoneId.systemDefault()
            val s=raw.removeSuffix("Z")
            val date=if(s.length==8) LocalDate.parse(s,DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay()
                else LocalDateTime.parse(s,DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm[ss]"))
            return date.atZone(zone).toInstant().toEpochMilli()
        }
        require(prop("RRULE").isEmpty() && prop("RECURRENCE-ID").isEmpty())
        val a=time("DTSTART")
        val b=if(prop("DTEND").isBlank()) {
            require("T" in value("DTSTART") && prop("DURATION").isBlank())
            null
        } else time("DTEND")
        require(b==null || a<b)
        val id=UUID.nameUUIDFromBytes(("calendar/"+value("UID").ifEmpty { block }).toByteArray())
        PlannerEntry(id,EntryType.EVENT,value("SUMMARY").ifBlank { "日程" },value("DESCRIPTION"),
            mapOf(LOCATION to value("LOCATION"),TIME_BLOCKS to listOf(ScheduleSlot(start=a,end=b)).encodeSchedule()),false)
    }
}
internal fun exportExcel(data:PlannerData,out:OutputStream){
    val book=jxl.Workbook.createWorkbook(out)
    val sheet=book.createSheet("事项",0)
    val fields=listOf(AREA,PLAN_DATE,DEADLINE,PROJECT,GOAL,PRIORITY,ARCHIVE_REASON,NEXT_ACTION,REFERENCES)
    fun row(n:Int,values:List<String>)=values.forEachIndexed { i,v->sheet.addCell(jxl.write.Label(i,n,v)) }
    row(0,listOf("名称","介绍","分类","收集箱")+fields.map{it.label})
    data.entries.forEachIndexed { i,e->row(i+1,listOf(e.title,e.description,e.type.label,if(e.inInbox)"是" else "否")+fields.map { f->
        val v=e.properties[f].orEmpty()
        when(f) {
            AREA-> data.options.find{it.id==v}?.label.orEmpty()
            GOAL,PROJECT->data.entries.find{it.id.toString()==v}?.title.orEmpty()
            DEADLINE->v.toLongOrNull()?.ideaTime().orEmpty()
            else->v
        }
    }) }
    book.write()
    book.close()
}

@Composable internal fun Exchange(planner:PlannerState) {
    val context=LocalContext.current
    val resolver=context.contentResolver
    var message by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    var format by rememberSaveable { mutableStateOf("json") }
    val table=planner.timetable ?: return
    val data=PlannerData(planner.entries.orEmpty(),planner.options,table)
    val save=rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri->
        if(uri!=null) scope.launch {
            message=withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(resolver.openOutputStream(uri,"wt")).use { out->
                        if(format=="xls") exportExcel(data,out) else out.write((if(format=="ics") calendarText(data) else data.records().encode()).toByteArray())
                    }
                    "已导出"
                }.getOrElse { "导出失败，请检查目录权限及空间" }
            }
        }
    }
    val open=rememberLauncherForActivityResult(OpenDocument()){ uri->
        if(uri!=null) scope.launch {
            val rows=withContext(Dispatchers.IO){runCatching {
                val raw=requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { r->
                    val s=StringBuilder()
                    r.forEachLine { require(s.length+it.length<4000000);s.appendLine(it) }
                    s.toString()
                }
                calendarRead(raw).distinctBy { it.id }.filter { e->data.entries.none { it.id==e.id } }
            }.getOrNull()}
            if(rows.isNullOrEmpty()) message=if(rows==null) "须为含开始及结束的非重复 ICS，最大 4 MB" else "没有新日程"
            else AlertDialog.Builder(context).setTitle("导入 ${rows.size} 个新日程？")
                .setMessage(rows.take(8).joinToString("\n"){it.title}).setNegativeButton("取消",null)
                .setPositiveButton("导入"){_,_->planner.batch(rows)}.show()
        }
    }
    EntryText("此处导出的是明文文件，只保存到可信位置。跨设备迁移请使用「数据与同步」的加密备份。",14,EntryDanger)
    for((k,label) in mapOf("json" to "完整数据 JSON","xls" to "事项清单 Excel","ics" to "日程与课程 ICS"))
        EntryButton(label,{format=k;save.launch("Planner-${LocalDate.now()}.$k")})
    EntryButton("导入 ICS 日程",{open.launch(arrayOf("*/*"))})
    SystemCalendar(planner)
    EntryButton("检查数据完整性",{
        message=runCatching {
            val round=data.records().toData()
            val warnings=round.entries.filter { e->
                val p=e.progress(planner.day)
                p.marked.any { (i,s)->s.depends?.let { !p.canDepend(i,it) }==true } ||
                readSchedule(e.properties[TIME_BLOCKS]).any { !e.inInbox && it.toTimeBlock(e.id)==null } ||
                e.properties[e.type.parentField]?.let { id->round.entries.none { it.id.toString()==id } } ==true
            }
            if(warnings.isEmpty()) "通过 · ${round.entries.size} 条事项，${round.timetable.courses.size} 个课程时段"
            else "请检查依赖、日程或上级 · "+warnings.joinToString { it.title }
        }.getOrElse { "数据解析失败，请检查最近备份" }
    })
    EntryText(message,14,EntryAccent)
}
