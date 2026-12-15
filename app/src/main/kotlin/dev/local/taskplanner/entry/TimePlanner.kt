package dev.local.taskplanner.entry

import android.app.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.navigation.*
import dev.local.taskplanner.entry.EntryField.*
import java.time.*
import java.util.UUID
import kotlin.math.*


internal fun LocalDate.atMinute(n:Int):Long = atStartOfDay().plusMinutes(n.toLong()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
private fun Long.minuteIn(date:LocalDate):Int = when {
    this<=date.atMinute(0) -> 0
    this>=date.atMinute(1440) -> 1440
    else -> Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalTime().toSecondOfDay()/60
}
internal fun gaps(date:LocalDate, rows:List<ScheduledItem>, start:Int, end:Int):List<IntRange> = buildList {
    var cursor=start
    for (row in rows.sortedBy { it.start }) {
        if (row.start == row.end) continue
        val next=row.start.minuteIn(date).coerceAtMost(end)
        if(next>cursor) add(cursor until next)
        cursor=max(cursor,row.end.minuteIn(date))
    }
    if(cursor<end) add(cursor until end)
}
internal fun PlannerEntry.schedule(slot:ScheduleSlot):PlannerEntry {
    val old=readSchedule(properties[TIME_BLOCKS])
    val slots=if(old.any { it.id==slot.id }) old.map { if(it.id==slot.id) slot else it } else old+slot
    return copy(properties=properties+(TIME_BLOCKS to slots.encodeSchedule()))
}
private fun clock(n:Int)="%02d:%02d".format(n/60,n%60)
private fun hours(n:Int)="${n/60}时${n%60}分"
private fun LocalDate.monday()=minusDays(dayOfWeek.value-1L)

@Composable
internal fun TimePlanner(planner:PlannerState, entries:List<PlannerEntry>) {
    val today=planner.day.start.localDate()
    val tablet=LocalPlannerLayout.current.tablet
    val context=LocalContext.current
    var mode by rememberSaveable { mutableStateOf(if(tablet) "周" else "日") }
    var date by rememberSaveable { mutableStateOf(today) }
    var pending by rememberSaveable { mutableStateOf<UUID?>(null) }
    val tasks=entries.available().filter { it.type==EntryType.TASK && !it.isArchived && !it.inInbox && it.hasUnfinishedWork(planner.day) }
        .sortedBy { it.timeBlocks().any { b -> b.endOrStart>=planner.day.start } }
    val table=planner.timetable
    val first=when(mode) { "月"->date.withDayOfMonth(1).monday(); "周"->date.monday();else->date }
    val dates=List(when(mode) { "月"->42;"周"->7;else->1 }) { first.plusDays(it.toLong()) }
    val rows=remember(entries,table,first,mode){ dates.associateWith { scheduleFor(it,entries,table) } }
    val prefs=remember { context.getSharedPreferences("planning",0) }
    var begin by remember { mutableIntStateOf(prefs.getInt("begin",420)) }
    var end by remember { mutableIntStateOf(prefs.getInt("end",1380)) }
    val free=gaps(date,rows.getValue(date),begin,end)
    val spare=free.sumOf { it.last+1-it.first }
    val used=end-begin-spare
    var hint by remember { mutableStateOf("") }
    var weekly by rememberSaveable { mutableStateOf(false) }
    if(weekly) WeekTools(planner,date){weekly=false}
    fun shift(n:Long) { date=when(mode) { "月"->date.plusMonths(n);"周"->date.plusWeeks(n);else->date.plusDays(n) } }
    fun commit(task:PlannerEntry,slot:ScheduleSlot) {
        if (planner.busy || task !in planner.entries.orEmpty() || slot.start == null || (slot.end != null && slot.end <= slot.start)) return
        val conflicts=scheduleFor(slot.start.localDate(),entries,table).filter {
            slot.end != null && it.start < it.end && it.key!=slot.id.toString() && it.start<slot.end && slot.start<it.end }
        hint=if(conflicts.isEmpty()) "已安排 · ${task.title}" else "已保留重叠安排 · "+conflicts.joinToString { it.title }
        planner.batch(listOf(task.schedule(slot)))
        pending=null
    }
    fun assign(task:PlannerEntry,d:LocalDate,min:Int) {
        val start=d.atMinute(min)
        commit(task,ScheduleSlot(start=start,end=start+3600000L))
    }
    fun details(row:ScheduledItem,d:LocalDate) {
        val task=row.entry
        if(task==null) { planner.requestedDate=d; planner.selectTab(AppDestination.Schedule); return }
        if(task.isArchived) { planner.openLibraryEditor(task);return }
        val slot=readSchedule(task.properties[TIME_BLOCKS]).first { it.id.toString()==row.key }
        AlertDialog.Builder(context).setTitle(row.title+"  "+row.time)
            .setItems(arrayOf("编辑","复制到其他日期","本时段已完成","本时段跳过","中断并另行安排","清除时段结果","移除此时段")) { _,i ->
                when(i) {
                    0 -> planner.editSchedule(d,task)
                    1 -> inputDate(context,"复制到日期",d){ target ->
                        val start=target.atMinute(row.start.minuteIn(row.start.localDate()))
                        commit(task,ScheduleSlot(start=start,end=slot.end?.let { start+(row.end-row.start) }))
                    }
                    6 -> {
                        val left=readSchedule(task.properties[TIME_BLOCKS]).filterNot { it.id==slot.id }
                        if(left.isEmpty() && task.type==EntryType.EVENT) planner.editSchedule(d,task)
                        else planner.batch(listOf(task.copy(properties=task.properties+(TIME_BLOCKS to left.encodeSchedule()))))
                    }
                    else -> {
                        commit(task,slot.copy(result=mapOf(2 to "完成",3 to "跳过",4 to "中断")[i].orEmpty()))
                        if(i==4) pending=task.id
                    }
                }
            }.show()
    }
    val now=Instant.ofEpochMilli(wallMinute()).atZone(ZoneId.systemDefault()).toLocalTime()
    Column(Modifier.fillMaxSize().padding(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
            EntryButton("‹",{shift(-1)})
            EntryButton("$date",{
                inputDate(context,"跳转日期",date){date=it}
            })
            EntryButton("›",{shift(1)})
            listOf("日","周","月").forEach { t->EntryButton(t,{mode=t},filled=mode==t) }
            EntryButton("今天",{date=today})
            EntryButton("周模板与排期",{weekly=true})
            EntryButton("＋ 日程",{planner.editSchedule(date,null)})
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            EntryText("${clock(begin)}–${clock(end)}  ·  已排 ${hours(used)}  ${used*100/(end-begin)}%  ·  空闲 ${hours(spare)}  ",14,EntryAccent,true,
                Modifier.clickable {
                    inputNumbers(context,"每日可用时段","结束时间须晚于开始时间",clock(begin)+clock(end),listOf("起始时","起始分","结束时","结束分")){ raw ->
                        if(raw.length!=8) return@inputNumbers false
                        val a=clockDigits(raw.take(4))?.toSecondOfDay()?.div(60) ?: return@inputNumbers false
                        val b=clockDigits(raw.takeLast(4))?.toSecondOfDay()?.div(60) ?: return@inputNumbers false
                        if(b<=a) return@inputNumbers false
                        begin=a;end=b;prefs.edit().putInt("begin",a).putInt("end",b).apply()
                        true
                    }
                }.padding(vertical=6.dp))
            for(span in free) EntryText(" ${clock(span.first)}–${clock(span.last+1)} ",12,Sky)
        }
        val chosen=entries.find { it.id==pending && !it.isArchived && !it.inInbox }
        EntryText(planner.error ?: chosen?.let{"点空白处安排「${it.title}」 · 再点任务取消"} ?: hint.ifBlank {
            "点日期看当天 · 长按拖动 · 长按底边调长度 · 点容量设置时段"
        },12,if(planner.error!=null) EntryDanger else EntryMuted)
        if(mode=="月") {
            Row { "一二三四五六日".forEach { EntryText("周$it",13,EntryAccent,modifier=Modifier.weight(1f)) } }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                dates.chunked(7).forEach { week->Row {
                    for(d in week) Column(Modifier.weight(1f).height(if(tablet) 116.dp else 88.dp).border(1.dp,EntryLine)
                        .background(if(d==today) Mint else CardPaper).clickable {date=d;mode="日"}.padding(3.dp).clip(RoundedCornerShape(2.dp))) {
                        val list=rows.getValue(d)
                        EntryText("${d.dayOfMonth}"+if(list.isEmpty()) "" else " · ${list.size}",13,if(d.month==date.month) EntryInk else EntryMuted,true)
                        list.take(3).forEach { row->EntryText(row.title.take(if(tablet) 8 else 4),11,if(list.any { it.overlaps(row) }) EntryDanger else Sky) }
                    }
                } }
            }
            return@Column
        }
        var origin by remember { mutableStateOf(Offset.Zero) }
        val density=LocalDensity.current.density
        val scroll=rememberScrollState((420*density).toInt())
        val horizontal=rememberScrollState()
        val palette=listOf(Wash.TODAY,Wash.PLAN,Wash.DAILY,Wash.PROJECT,Wash.STUDY,Wash.OTHER)
        Row(Modifier.weight(1f)) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val side=if(tablet) 185.dp else 100.dp
                val width=maxOf(96.dp,(maxWidth-side-43.dp)/dates.size)
                val px=width.value*density
                fun drag(task:PlannerEntry,slot:ScheduleSlot?=null):Modifier=Modifier.composed {
                    var source by remember { mutableStateOf(Offset.Zero) }
                    Modifier.onGloballyPositioned { source=it.positionInRoot() }.pointerInput(task,first,px,slot) {
                    var pos=Offset.Zero
                    var original=Offset.Zero
                    var resize=false
                    fun target():Pair<LocalDate,Int>? {
                        val x=((pos.x-origin.x)/px).let { floor(it).toInt() }
                        val y=(((pos.y-origin.y)/density/15).roundToInt()*15)
                        return dates.getOrNull(x)?.takeIf { y in 0..1439 }?.let { it to y }
                    }
                    detectDragGesturesAfterLongPress(onDragStart={p->
                        pos=source+p
                        resize=slot?.end!=null && p.y>size.height-min(size.height/3f,16*density)
                        original=Offset.Zero
                    },onDragCancel={hint=""},onDragEnd={
                        val to=target()
                        if(to!=null) {
                            if(slot==null) assign(task,to.first,to.second)
                            else {
                                val delta=(original.y/density/15).roundToInt()*900000L
                                if(resize) commit(task,slot.copy(end=max(slot.start!!+900000L,slot.end!!+delta)))
                                else {
                                    val offset=(original.x/px).roundToInt()*86400000L+delta
                                    commit(task,slot.copy(start=slot.start!!+offset,end=slot.end?.plus(offset)))
                                }
                            }
                        } else hint="松手位置在时间表外，未修改"
                    }) { change,amount->
                        change.consume()
                        original+=amount
                        pos=source+change.position
                        hint=target()?.let { (d,m)->"${task.title} · $d ${clock(m)}" } ?: "拖入左侧时间表"
                    }
                }
                }
                Row { Column(Modifier.weight(1f).horizontalScroll(horizontal)) {
                    Row(Modifier.padding(start=42.dp)) {
                        for(d in dates) Box(Modifier.width(width).height(35.dp).background(if(d==date) Mint else Paper)
                            .clickable {date=d},contentAlignment=Alignment.Center) {
                            EntryText("周${"一二三四五六日"[d.dayOfWeek.value-1]} · ${d.dayOfMonth}",13,if(d==today) Sky else EntryAccent,true)
                        }
                    }
                    Row(Modifier.verticalScroll(scroll)) {
                        Column(Modifier.width(42.dp)) { repeat(24) { EntryText(clock(it*60),12,EntryMuted,modifier=Modifier.height(60.dp)) } }
                        Row(Modifier.onGloballyPositioned { origin=it.positionInRoot() }) {
                            for(d in dates) Box(Modifier.width(width).height(1440.dp).background(CardPaper)
                                .pointerInput(chosen,d) { detectTapGestures { p->
                                    if(chosen!=null) assign(chosen,d,((p.y/density/15).toInt()*15).coerceIn(0,1425))
                                    else date=d
                                } }) {
                                repeat(24){ Box(Modifier.offset(y=(60*it).dp).size(width,60.dp).border(.5.dp,EntryLine)) }
                                val dayRows=rows.getValue(d)
                                // Give point markers a visual lane without adding any scheduled time.
                                val spans=dayRows.map { row ->
                                    val minute=row.start.minuteIn(d)
                                    val height=if(row.start==row.end) 26 else max(12,row.end.minuteIn(d)-minute)
                                    val top=min(minute,1440-height)
                                    top until top+height
                                }
                                val laneEnds=mutableListOf<Int>()
                                val lanes=IntArray(spans.size)
                                for(index in spans.indices.sortedBy { spans[it].first }) {
                                    val span=spans[index]
                                    val i=laneEnds.indexOfFirst { it<span.first }
                                    lanes[index]=if(i<0){laneEnds.add(span.last);laneEnds.lastIndex} else {laneEnds[i]=span.last;i}
                                }
                                dayRows.forEachIndexed { index,row->key(row.key) {
                                    val conflicts=dayRows.filter { row.overlaps(it) }
                                    val span=spans[index]
                                    val start=span.first
                                    val minutes=span.last+1-start
                                    val shared=spans.indices.any { i -> i!=index && spans[i].first<=span.last && span.first<=spans[i].last }
                                    val w=width/(if(shared) laneEnds.size else 1)
                                    val e=row.entry
                                    val tag=e?.properties?.get(AREA) ?: row.lesson?.course?.name
                                    val accent=if(conflicts.isNotEmpty()) EntryDanger else palette[(tag.hashCode() and Int.MAX_VALUE)%palette.size].ink
                                    val paint=Brush.verticalGradient(listOf(wash(accent,.22f),wash(accent,.10f)))
                                    val slot=e?.let { readSchedule(it.properties[TIME_BLOCKS]).find { s->s.id.toString()==row.key } }
                                    val handle=if(e!=null && !e.isArchived && slot!=null) drag(e,slot) else Modifier
                                    Box(Modifier.offset(x=w*lanes[index],y=start.dp).size(w,minutes.dp)
                                        .padding(1.dp).clip(RoundedCornerShape(8.dp)).background(paint)
                                        .border(if(conflicts.isEmpty()) .5.dp else 1.5.dp,
                                            if(conflicts.isEmpty()) accent.copy(alpha=.34f) else accent,RoundedCornerShape(8.dp)).then(handle)
                                        .clickable { details(row,d) }) {
                                        Box(Modifier.width(3.dp).fillMaxHeight().background(accent))
                                        Column(Modifier.padding(start=6.dp,top=2.dp,end=2.dp)) {
                                            val available=minutes-6
                                            val showTime=available>=38 && w>=84.dp
                                            val lines=((available-(if(showTime) 16 else 0))/(16*LocalDensity.current.fontScale)).toInt().coerceIn(1,4)
                                            BasicText((if(conflicts.isEmpty()) "" else "重叠 · ")+(if(row.start==row.end) "• ${row.time} " else "")+row.label,
                                                style=TextStyle(color=if(conflicts.isEmpty()) EntryInk else EntryDanger,
                                                    fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.SemiBold),
                                                maxLines=lines,overflow=TextOverflow.Ellipsis)
                                            if(showTime) BasicText(row.time,style=TextStyle(color=EntryMuted,fontSize=11.sp),
                                                maxLines=1,overflow=TextOverflow.Ellipsis)
                                        }
                                        if(slot?.end!=null) Box(Modifier.align(Alignment.BottomCenter).padding(bottom=2.dp).size(20.dp,3.dp).background(EntryMuted))
                                    }
                                } }
                                if(d==today) Box(Modifier.offset(y=(now.hour*60+now.minute-4).dp).fillMaxWidth().height(9.dp),
                                    contentAlignment=Alignment.CenterStart) {
                                    Box(Modifier.fillMaxWidth().height(2.dp).background(EntryDanger))
                                    Box(Modifier.size(9.dp).background(EntryDanger,CircleShape))
                                }
                            }
                        }
                    }
                }
                LazyColumn(Modifier.width(side).padding(start=6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    item { EntryText("任务 · ${tasks.size}",14,EntryAccent,true) }
                    if(chosen!=null) item { EntryButton("取消排期",{pending=null}) }
                    items(tasks,key={it.id.toString()}) { t->
                        Column(Modifier.fillMaxWidth().paperCard().then(drag(t)).clickable { pending=if(pending==t.id) null else t.id }.padding(9.dp)) {
                            EntryText(t.title,14,if(pending==t.id) EntryAccent else EntryInk,true)
                            val blocks=t.timeBlocks()
                            if(blocks.isNotEmpty()) EntryText("已排 ${blocks.size} 段",11,EntryMuted)
                            t.properties[PLAN_DATE]?.let { EntryText(it,11,Sky) }
                        }
                    }
                }
                }
            }
        }
    }
}
