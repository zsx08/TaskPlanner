package dev.local.taskplanner.entry

import android.app.*
import android.content.*
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.local.taskplanner.MainActivity
import dev.local.taskplanner.course.*
import dev.local.taskplanner.entry.EntryField.*
import java.time.*
import kotlinx.coroutines.*

internal data class AlertRule(val blocks:String="", val ddl:String="",val daily:String="",val work:String="")
internal data class Notice(val key:String,val time:Long,val title:String)
internal fun propertiesInvalid(values:Map<String,String>,fields:List<EntryField>,type:EntryType):Boolean {
    if(type==EntryType.ROUTINE){
        val end=values[ROUTINE_END.name].orEmpty()
        if(end.isNotBlank() && end<values[ROUTINE_START.name].orEmpty().ifBlank { LocalDate.now().toString() }) return true
        val time=values[ROUTINE_ALERT.name].orEmpty()
        if(time.isNotBlank() && runCatching { LocalTime.parse(time) }.isFailure) return true
    }
    return listOf(DDL_ALERT,SLOT_ALERT).any { field->
        val s=values[field.name].orEmpty()
        field in fields && s.isNotBlank() && s.minutes().size!=s.replace('，',',').split(',').size
    }
}
internal fun String.minutes()=replace('，',',').split(',').mapNotNull { it.trim().toLongOrNull()?.takeIf { n->n in 0..43200 } }.distinct()
internal fun alerts(entries:List<PlannerEntry>,table:Timetable,today:LocalDate,rules:AlertRule):List<Notice> = buildList {
    fun before(id:String,time:Long,minutes:String,title:String) {
        for(m in minutes.minutes()) add(Notice("$id/$m",time-60000L*m,title))
    }
    val day=PlannerDay.current(today.atMinute(0))
    for(e in entries.available()) {
        val p=e.properties
        if(e.inInbox || e.isArchived || p[SILENT]=="是") continue
        val id=e.id.toString()
        val state=e.progress(day)
        if(!state.finished && !state.stopped && !state.partial) {
            p[DEADLINE]?.toLongOrNull()?.let { before(id,it,p[DDL_ALERT] ?: rules.ddl,"截止 · "+e.title) }
            for(slot in readSchedule(p[TIME_BLOCKS])) if(slot.start!=null && slot.result.isEmpty())
                before(slot.id.toString(),slot.start,p[SLOT_ALERT] ?: rules.blocks,"日程 · "+e.title)
            for((i,part) in state.marked) if(part.status==SubtaskStatus.WAITING && part.remind!=null)
                add(Notice("$id/$i/w",part.remind,"等待确认 · "+e.title+" "+part.name))
            p[CUSTOM_ALERT]?.toLongOrNull()?.let { add(Notice("$id/custom",it,e.title)) }
        }
        if(e.isDaily) for(d in listOf(today,today.plusDays(1))) {
            val routine=Routine(p)
            val t=runCatching {LocalTime.parse(p[ROUTINE_ALERT] ?: rules.daily)}.getOrNull() ?: continue
            if(routine.due(d) && routine.times(d)==0) add(Notice("$id/$d",d.atMinute(t.toSecondOfDay()/60),"例行 · "+e.title))
        }
    }
    if(rules.blocks.minutes().isNotEmpty()) for(i in 0L..31L)
        for(lesson in table.lessonsOn(today.plusDays(i))) if(lesson.key !in table.completed)
            before(lesson.key,lesson.startMillis,rules.blocks,"课程 · "+lesson.course.name)
    if(rules.ddl.minutes().isNotEmpty()) for(item in table.assignmentsOn(today)) {
        if(item.key !in table.completed) item.deadline?.let {
            before("work/"+item.key,it,rules.ddl,"截止 · "+table.workLabel(item))
        }
    }
    val time=runCatching { LocalTime.parse(rules.work) }.getOrNull()
    if(time!=null) for(d in listOf(today,today.plusDays(1))) {
        val n=table.assignmentsOn(d).count { it.key !in table.completed }
        if(n>0) add(Notice("work/$d",d.atMinute(time.toSecondOfDay()/60),"还有 $n 项课程任务"))
    }
}

internal object Alerts {
    @Synchronized fun next(context:Context,entries:List<PlannerEntry>,now:Long):Long? {
        val prefs=context.getSharedPreferences("planner-sync",0)
        if(!prefs.getBoolean("alerts",true)) return null
        val today=now.localDate()
        fun rule(id:String)=prefs.getString("notice-$id","").orEmpty()
        val rules=AlertRule(rule("blocks"),rule("ddl"),rule("daily"),rule("work"))
        if(rules==AlertRule() && entries.none { e-> e.properties.keys.any { it in listOf(DDL_ALERT,SLOT_ALERT,CUSTOM_ALERT,ROUTINE_ALERT) } ||
            e.progress(PlannerDay.current(now)).marked.values.any { it.remind!=null } }) return null
        val notices=alerts(entries,CourseStore(context).read(),today,rules)
        val manager=context.getSystemService(NotificationManager::class.java)
        val sent=prefs.getStringSet("notice-sent",emptySet()).orEmpty()
        val keys=mutableSetOf<String>()
        for(n in notices.filter { it.time in now-3600000..now }) {
            val key="${n.key}/${n.time}"
            keys.add(key)
            if(key in sent || !manager.areNotificationsEnabled()) continue
            val open=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
            val b=if(Build.VERSION.SDK_INT>=26) {
                manager.createNotificationChannel(NotificationChannel("schedule","日程与任务",NotificationManager.IMPORTANCE_HIGH))
                Notification.Builder(context,"schedule")
            } else @Suppress("DEPRECATION") Notification.Builder(context)
            manager.notify(key,2,b.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("事项提醒")
                .setContentText(n.title).setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
        }
        prefs.edit().putStringSet("notice-sent",keys).apply()
        return minOf(today.plusDays(1).atMinute(0),notices.filter { it.time>now }.minOfOrNull { it.time } ?: Long.MAX_VALUE)
    }
}

@Composable internal fun AlertPanel() {
    val context=LocalContext.current
    val prefs=context.getSharedPreferences("planner-sync",0)
    val scope=rememberCoroutineScope()
    var quick by remember { mutableStateOf(prefs.getBoolean("quick",false)) }
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ granted->
        if(granted && quick) dev.local.taskplanner.PlannerWidget.quick(context,true)
    }
    EntryButton(if(quick)"关闭通知栏收集" else "开启通知栏收集",{
        quick=!quick
        prefs.edit().putBoolean("quick",quick).apply()
        if(quick && Build.VERSION.SDK_INT>=33) request.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        dev.local.taskplanner.PlannerWidget.quick(context,quick)
    })
    EntryText("仅本机生效 · 留空关闭，可设多次。",13,EntryMuted)
    val values=remember { mutableStateMapOf<String,String>() }
    var result by remember { mutableStateOf("") }
    val labels=mapOf("blocks" to "日程及课程提前分钟（如 15,5）","ddl" to "截止提前分钟（如 1440,120）",
        "daily" to "例行时间（如 08:00）","work" to "课程任务汇总（如 20:00）")
    for ((id,label) in labels) {
        val value=values[id] ?: prefs.getString("notice-$id","").orEmpty()
        if(id=="daily" || id=="work") ClockInput(label,value){values[id]=it}
        else EntryTextInput(label,value,{values[id]=it})
    }
    EntryButton("保存本机提醒",{
        val edit=prefs.edit()
        for((id,v) in values) {
            if(v.isNotBlank() && (if(id in listOf("blocks","ddl")) v.minutes().size!=v.replace('，',',').split(',').size
                else runCatching { LocalTime.parse(v) }.isFailure)) { result="请检查时间和提前分钟";return@EntryButton }
            edit.putString("notice-$id",v)
        }
        edit.apply()
        if(Build.VERSION.SDK_INT>=33) request.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        scope.launch { withContext(Dispatchers.IO) { IdeaReminders.sync(context) }; result="提醒设置已保存" }
    })
    if(result.isNotEmpty()) EntryText(result,13)
}
