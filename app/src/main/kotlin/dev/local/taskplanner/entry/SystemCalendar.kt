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

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*

private data class CalendarRow(val id:Long,val tag:String,val name:String,val place:String,val from:Long,val until:Long)

internal data class CalendarBlock(val tag:String,val name:String,val place:String,val from:Long,val until:Long)

internal fun calendarBlocks(data:PlannerData,first:LocalDate):List<CalendarBlock> {
    val last=first.plusDays(60)
    val rows=linkedMapOf<String,CalendarBlock>()
    var d=first
    while(d<last) {
        for(item in scheduleFor(d,data.entries,data.timetable)) {
            if(item.entry?.isArchived==true || item.start<first.atMinute(0)) continue
            val tag="TaskPlanner/"+item.key
            rows[tag]=CalendarBlock(tag,item.entry?.title ?: item.title,item.location,item.start,item.end)
        }
        d=d.plusDays(1)
    }
    return rows.values.toList()
}

private fun systemEvents(context:Context,id:Long,first:LocalDate):List<CalendarRow> {
    val cols=arrayOf(Events._ID,Events.DESCRIPTION,Events.TITLE,Events.EVENT_LOCATION,Events.DTSTART,Events.DTEND)
    val where="calendar_id=? AND deleted=0 AND allDay=0 AND rrule IS NULL AND dtend>=dtstart AND "+
        "((dtstart>=? AND dtstart<?) OR description LIKE 'TaskPlanner/%')"
    val args=arrayOf(id.toString(),first.atMinute(0).toString(),first.plusDays(60).atMinute(0).toString())
    return requireNotNull(context.contentResolver.query(Events.CONTENT_URI,cols,where,args,null)).use { c->
        buildList {
            while(c.moveToNext()) add(CalendarRow(c.getLong(0),c.getString(1).orEmpty(),
                c.getString(2).orEmpty().ifBlank { "日程" },c.getString(3).orEmpty(),c.getLong(4),c.getLong(5)))
        }
    }
}

@Composable internal fun SystemCalendar(planner:PlannerState) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val first=planner.day.start.localDate()
    val resolver=context.contentResolver
    var result by remember {mutableStateOf("")}
    var running by remember {mutableStateOf(false)}
    val permissions=arrayOf(Manifest.permission.READ_CALENDAR,Manifest.permission.WRITE_CALENDAR)
    fun run(block:suspend ()->Unit) {
        scope.launch {
            running=true
            try {block()} catch(e:Exception){
                if(e is CancellationException) throw e
                result="系统日历不可用，请检查权限、账号或日历状态"
            } finally {running=false}
        }
    }
    fun preview(id:Long,label:String,push:Boolean)=run {
        val data=PlannerData(planner.entries.orEmpty(),planner.options,planner.timetable ?: return@run)
        val existing=withContext(Dispatchers.IO){systemEvents(context,id,first)}
        val local=withContext(Dispatchers.Default){calendarBlocks(data,first)}
        val tagged=existing.filter { it.tag.startsWith("TaskPlanner/") }.associateBy { it.tag }
        val changes=local.filter { b->tagged[b.tag]?.let {
            it.from!=b.from || it.until!=b.until || it.name!=b.name || it.place!=b.place
        } ?: existing.none { it.name==b.name && it.from==b.from && it.until==b.until } }
        val imports=existing.filter { !it.tag.startsWith("TaskPlanner/") }.mapNotNull { row->
            val uid=UUID.nameUUIDFromBytes("calendar/$id/${row.id}/$label".toByteArray())
            val prev=data.entries.find { it.id==uid }
            if(prev!=null && (prev.isArchived || prev.inInbox || prev.type!=EntryType.EVENT)) return@mapNotNull null
            val entry=prev ?: PlannerEntry(uid,EntryType.EVENT,row.name,"",emptyMap(),false)
            val slotId=UUID.nameUUIDFromBytes("slot/$uid".toByteArray())
            val slot=readSchedule(entry.properties[TIME_BLOCKS]).find {it.id==slotId} ?: ScheduleSlot(id=slotId)
            val next=entry.copy(title=row.name,properties=if(row.place.isBlank()) entry.properties-LOCATION else entry.properties+(LOCATION to row.place))
                .schedule(slot.copy(start=row.from,end=row.until.takeIf { it > row.from }))
            if(prev==null && local.any {it.name==row.name && it.from==row.from && it.until==row.until}) null else next.takeIf {it!=prev}
        }
        val names=if(push)changes.map { it.name } else imports.map { it.title }
        if(names.isEmpty()){result="无需更新";return@run}
        AlertDialog.Builder(context).setTitle(if(push)"写入 $label · ${names.size} 项" else "从 $label 导入 ${names.size} 项")
            .setMessage((if(push)"发送名称、时间与地点到该系统日历。日历账号可能同步到云端。" else "按系统日历更新以前从这里导入的日程。")+
                "\n不会删除记录。\n"+names.take(12).joinToString("\n"))
            .setNegativeButton("取消",null).setPositiveButton("确定") { _,_->
                if(data.entries!=planner.entries || data.timetable!=planner.timetable || planner.busy) result="本地数据有变，请重新预览"
                else if(!push) {planner.batch(imports);result="已提交 ${imports.size} 条日程"}
                else run {
                    withContext(Dispatchers.IO){
                        val ops=ArrayList<ContentProviderOperation>()
                        for(b in changes) {
                            val prior=tagged[b.tag]
                            val op=if(prior==null) ContentProviderOperation.newInsert(Events.CONTENT_URI)
                                .withValue(Events.CALENDAR_ID,id).withValue(Events.DESCRIPTION,b.tag)
                            else ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Events.CONTENT_URI,prior.id))
                                .withSelection("calendar_id=? AND description=? AND dtstart=? AND dtend=?",
                                    arrayOf(id.toString(),b.tag,prior.from.toString(),prior.until.toString())).withExpectedCount(1)
                            ops.add(op.withValue(Events.TITLE,b.name).withValue(Events.EVENT_LOCATION,b.place)
                                .withValue(Events.DTSTART,b.from).withValue(Events.DTEND,b.until)
                                .withValue(Events.EVENT_TIMEZONE,ZoneId.systemDefault().id).build())
                        }
                        resolver.applyBatch(CalendarContract.AUTHORITY,ops)
                    }
                    result="已写入 ${changes.size} 条日程"
                }
            }.show()
    }
    fun select()=run {
        val rows=withContext(Dispatchers.IO){
            requireNotNull(resolver.query(Calendars.CONTENT_URI,arrayOf(Calendars._ID,Calendars.CALENDAR_DISPLAY_NAME,Calendars.ACCOUNT_NAME),
                "calendar_access_level>=?",arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),null)).use { c->
                buildList { while(c.moveToNext())add(c.getLong(0) to "${c.getString(1)} · ${c.getString(2)}") }
            }
        }
        if(rows.isEmpty())result="没有可写日历，可使用 ICS 导入导出"
        else AlertDialog.Builder(context).setTitle("选择日历").setItems(rows.map{it.second}.toTypedArray()){_,i->
            AlertDialog.Builder(context).setTitle("同步方向").setItems(arrayOf("从系统日历导入","写入系统日历")){_,j->
                preview(rows[i].first,rows[i].second,j==1)
            }.show()
        }.show()
    }
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ grants->
        if(permissions.all { grants[it]==true }) select() else result="未授予日历权限"
    }
    EntryButton("手动同步系统日历",{
        if(permissions.all {context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED}) select()
        else request.launch(permissions)
    },enabled=!running)
    EntryText("范围为今天起 60 天。导入普通单次日程，写入时包含课表。",12,EntryMuted)
    if(result.isNotBlank())EntryText(result,13,EntryAccent)
}
