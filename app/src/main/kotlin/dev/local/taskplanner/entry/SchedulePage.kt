package dev.local.taskplanner.entry

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.course.Lesson
import dev.local.taskplanner.course.WorkState
import dev.local.taskplanner.course.LessonChange
import dev.local.taskplanner.course.TimeField
import dev.local.taskplanner.course.Timetable
import dev.local.taskplanner.course.weekdays
import dev.local.taskplanner.navigation.PlannerState
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

// Keep the pager's pixel range within Int bounds.
private val firstDay = LocalDate.of(1900, 1, 1)
private val lastDay = LocalDate.of(2100, 12, 31)
private fun LocalDate.page() = (coerceIn(firstDay, lastDay).toEpochDay() - firstDay.toEpochDay()).toInt()

internal enum class CalendarSpan(val label:String) {
    DAY("日计划"), WEEK("周计划"), MONTH("月计划");

    fun pageOf(date:LocalDate):Int {
        val d=date.coerceIn(firstDay,lastDay)
        return when(this) {
            DAY -> d.page()
            WEEK -> d.page()/7 // 1900-01-01 is a Monday.
            MONTH -> (d.year-firstDay.year)*12+d.monthValue-1
        }
    }

    fun start(page:Int):LocalDate = when(this) {
        DAY -> firstDay.plusDays(page.toLong())
        WEEK -> firstDay.plusWeeks(page.toLong())
        MONTH -> firstDay.plusMonths(page.toLong())
    }

    fun dates(page:Int):List<LocalDate> {
        val first=start(page)
        val count=when(this) { DAY -> 1; WEEK -> 7; MONTH -> first.lengthOfMonth() }
        return List(count){ first.plusDays(it.toLong()) }.takeWhile { it<=lastDay }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SchedulePage(planner: PlannerState, entries: List<PlannerEntry>) {
    val today = planner.day.start.localDate()
    var span by rememberSaveable { mutableStateOf(CalendarSpan.DAY) }
    var anchor by rememberSaveable { mutableStateOf((planner.requestedDate ?: today).toEpochDay()) }
    val pager = key(span) { rememberPagerState(initialPage = span.pageOf(LocalDate.ofEpochDay(anchor))) {
        span.pageOf(lastDay) + 1
    } }
    val scope = rememberCoroutineScope()
    val now=wallMinute()
    suspend fun navigate(page:Int) {
        if(look.motion) pager.animateScrollToPage(page,animationSpec=androidx.compose.animation.core.tween(220))
        else pager.scrollToPage(page)
    }
    val selected = LocalDate.ofEpochDay(anchor).takeIf { span.pageOf(it)==pager.currentPage && it in firstDay..lastDay }
        ?: span.start(pager.currentPage)
    fun switchTo(next:CalendarSpan,date:LocalDate) {
        anchor=date.coerceIn(firstDay,lastDay).toEpochDay()
        if(next==span) scope.launch { pager.scrollToPage(next.pageOf(date)) }
        else span=next
    }
    val context = LocalContext.current
    val timetable = planner.timetable
    var lessonKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(planner.requestedDate) {
        val target = planner.requestedDate ?: return@LaunchedEffect
        switchTo(CalendarSpan.DAY,target)
        planner.requestedDate = null
    }

    val layout = LocalPlannerLayout.current
    val week = selected.minusDays(selected.dayOfWeek.value.toLong() - 1)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MorningHeader("日程", "${selected.year}年${selected.monthValue}月") {
            if (timetable != null) EntryButton("校历", {
                val date = selected.toString()
                val changes = timetable.adjustments.filter { (key, value) ->
                    key.endsWith("/$date") && value.target.isNotEmpty()
                }.toList()
                val options = listOf("按默认校历", "当天放假", "当天正常上课") +
                    changes.map { "恢复原安排 · ${it.second.name}" }
                android.app.AlertDialog.Builder(context).setTitle("$date · 课程安排")
                    .setItems(options.toTypedArray()) { _, i ->
                        val table = planner.timetable ?: return@setItems
                        val overrides = table.holidayOverrides - date
                        planner.saveTimetable(when (i) {
                            0 -> table.copy(holidayOverrides = overrides)
                            1,2 -> table.copy(holidayOverrides = overrides + (date to if (i == 1) "off" else "on"))
                            else -> table.copy(adjustments = table.adjustments - changes[i-3].first)
                        })
                    }.show()
            }, enabled = !planner.busy)
            EntryButton("今天", { switchTo(span,today) })
            EntryButton("添加日程", { planner.editSchedule(selected, null) }, filled = true, enabled = !planner.busy)
        }
        Row(Modifier.widthIn(max=960.dp).fillMaxWidth().padding(horizontal=layout.gutter),
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for(mode in CalendarSpan.entries) EntryButton(mode.label,{ switchTo(mode,selected) },
                Modifier.weight(1f),filled=mode==span,compact=layout.short)
        }
        Row(Modifier.widthIn(max = 960.dp).fillMaxWidth().padding(horizontal = layout.gutter), verticalAlignment = Alignment.CenterVertically) {
            EntryButton("‹", { scope.launch { navigate(pager.currentPage - 1) } },
                enabled = pager.canScrollBackward)
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) {
                inputDate(context,"跳转日期",selected) { d -> switchTo(span,d) }
            }, contentAlignment = Alignment.Center) {
                val caption=when(span) {
                    CalendarSpan.DAY -> "$selected  ${weekdays[selected.dayOfWeek.value - 1]}"
                    CalendarSpan.WEEK -> "$week 至 ${week.plusDays(6).coerceAtMost(lastDay)}"
                    CalendarSpan.MONTH -> "${selected.year}年${selected.monthValue}月"
                }
                EntryText(caption, size=if(layout.tablet) 16 else 14,bold = true,
                    color = if (selected == today) EntryAccent else EntryInk)
            }
            EntryButton("›", { scope.launch { navigate(pager.currentPage + 1) } },
                enabled = pager.canScrollForward)
        }
        if (span==CalendarSpan.DAY && !layout.short) Row(Modifier.widthIn(max = 960.dp).fillMaxWidth().padding(horizontal = layout.gutter, vertical = 8.dp)
            .paperCard().padding(5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(7) { offset ->
                val date = week.plusDays(offset.toLong())
                val active = selected == date
                val ink = if (active) OnAccent else if (date == today) EntryAccent else EntryInk
                Column(Modifier.weight(1f).background(if (active) EntryAccent else if (date == today) Mint else CardPaper,
                    androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .clickable(enabled = date in firstDay..lastDay) { scope.launch { navigate(date.page()) } }
                    .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    EntryText(weekdays[offset].takeLast(1), 12, ink)
                    EntryText(date.dayOfMonth.toString(), 17, ink, bold = true)
                }
            }
        }
        planner.error?.let { EntryText(it, color = EntryDanger, modifier = Modifier.padding(12.dp)) }
        HorizontalPager(state = pager, modifier = Modifier.widthIn(max = 960.dp).fillMaxWidth().weight(1f)) { page ->
            if(span!=CalendarSpan.DAY) {
                key(span,page) {
                    PeriodAgenda(span,page,today,selected,entries,timetable) { switchTo(CalendarSpan.DAY,it) }
                }
                return@HorizontalPager
            }
            val date = firstDay.plusDays(page.toLong())
            val rows = remember(date, entries, timetable, planner.day) { scheduleFor(date, entries, timetable) }
            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = layout.gutter, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(layout.gap)) {
                if (rows.isEmpty()) item {
                    EmptyMessage("当天暂无日程")
                }
                items(rows, key = { it.key }) { row ->
                    val edit = {
                        if (row.lesson != null) lessonKey = row.key
                        else planner.editSchedule(date, row.entry)
                    }
                    val current=now>=row.start && now<row.end
                    val conflicts=remember(rows,row) { rows.filter { it.overlaps(row) } }
                    val color=when {
                        conflicts.isNotEmpty() -> EntryDanger
                        current -> EntryAccent
                        row.lesson!=null -> Wash.PROJECT.ink
                        else -> row.entry?.tone?.ink ?: Sky
                    }
                    Row(Modifier.fillMaxWidth().paperCard(color,true)
                        .then(if(current || conflicts.isNotEmpty()) Modifier.border(1.5.dp,color,CardShape) else Modifier)
                        .combinedClickable(enabled = !planner.busy,
                        onClick = edit, onLongClick = edit, onLongClickLabel = "编辑日程")
                        .padding(horizontal = if(look.compact) 10.dp else 14.dp, vertical = if(look.compact) 8.dp else 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        IconTile(if (row.lesson != null) Mark.Book else Mark.Clock,color)
                        if (layout.tablet) EntryText(row.time, size = 16, color = color, bold = true, modifier = Modifier.width(150.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!layout.tablet) EntryText(row.time, size = 14, color = color, bold = true)
                            EntryText(row.title, size = 17, bold = true)
                            if(current) EntryText("● 当前时段",13,EntryAccent,true)
                            if (conflicts.isNotEmpty()) EntryText("时间冲突 · " + conflicts.joinToString("、") { it.title }, 13, EntryDanger)
                            val kind = row.entry?.type?.label ?: when {
                                row.lesson?.exam == true -> "考试"
                                row.lesson != null && timetable?.hasHomework(row.lesson) == true -> "课程 · 有作业"
                                else -> "课程"
                            }
                            val place = row.location.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                            EntryText("$kind$place", size = 14, color = EntryMuted)
                        }
                        val entry = row.entry
                        if (entry == null) {
                            val done = timetable?.completed?.contains(row.key) == true
                            EntryButton(if (done) "✓" else "完成", { planner.toggleCourse(row.key) },
                                filled = done, enabled = !planner.busy)
                        } else if (entry.isArchived) {
                            EntryText(entry.properties[EntryField.ARCHIVE_REASON] ?: "归档",13,EntryMuted)
                        } else if (!entry.isDaily || date == today) {
                            val progress = entry.progress(planner.day)
                            EntryButton(if (progress.finished) "✓" else if (progress.count == 1) "完成" else "进度", {
                                if (progress.count == 1 && progress.marked[0]?.status != SubtaskStatus.STOPPED)
                                    planner.changeSubtask(entry.id, 0, false)
                                else {
                                    val labels = Array(minOf(progress.count, 1000)) { i ->
                                        progress.marked[i]?.name.orEmpty().ifBlank { "子任务 ${i+1}" } + " · ${progress.marked[i]?.status?.label ?: "未完成"}"
                                    }
                                    android.app.AlertDialog.Builder(context).setTitle("切换子任务状态")
                                        .setItems(labels) { _, i -> planner.changeSubtask(entry.id, i, false) }.show()
                                }
                            }, filled = progress.finished, enabled = !planner.busy)
                        }
                    }
                }
            }
        }
    }
    if (lessonKey != null && timetable != null) {
        val lesson = timetable.lessonsOn(selected).firstOrNull { it.key == lessonKey } ?: return
        EditLesson(lesson, timetable, planner.busy, planner.error, { lessonKey = null }, { planner.saveTimetable(it) }) { next ->
            val target = next.adjustments[lesson.key]?.target.orEmpty()
            planner.saveTimetable(next) {
                lessonKey = null
                if (lesson.exam) {
                    next.courses.flatMap { it.exams }.find { it.id==lesson.examId }?.date?.let {
                        scope.launch { pager.scrollToPage(LocalDate.parse(it).page()) }
                    }
                } else if (target != "cancel") scope.launch { pager.scrollToPage((if (target.isBlank()) lesson.origin else LocalDate.parse(target)).page()) }
            }
        }
    }
}

@Composable
private fun PeriodAgenda(span:CalendarSpan,page:Int,today:LocalDate,selected:LocalDate,
    entries:List<PlannerEntry>,table:Timetable?,open:(LocalDate)->Unit) {
    val layout=LocalPlannerLayout.current
    val dates=remember(span,page){span.dates(page)}
    var rows by remember(dates) { mutableStateOf<Map<LocalDate,List<ScheduledItem>>?>(null) }
    LaunchedEffect(dates,entries,table,today) {
        rows=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val scheduled=entries.available().filter { EntryField.TIME_BLOCKS in it.properties }
            dates.associateWith { scheduleFor(it,scheduled,table) }
        }
    }
    val agenda=rows ?: return EmptyMessage("正在读取日程…")
    if(span==CalendarSpan.WEEK) {
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(layout.gutter),
            verticalArrangement=Arrangement.spacedBy(layout.gap)) {
            items(dates,key={it.toEpochDay()}) { date ->
                val list=agenda.getValue(date)
                val tint=if(date==today) EntryAccent else Wash.PLAN.ink
                Column(Modifier.fillMaxWidth().paperCard(tint).clickable { open(date) }.padding(12.dp),
                    verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        EntryText("${date.monthValue}月${date.dayOfMonth}日  ${weekdays[date.dayOfWeek.value-1]}"+
                            if(date==today) " · 今天" else "",16,tint,true,Modifier.weight(1f))
                        EntryText(if(list.isEmpty()) "暂无日程" else "${list.size} 项",13,EntryMuted)
                        Glyph(Mark.Next,16.dp,EntryMuted)
                    }
                    for(row in list) Row(Modifier.fillMaxWidth()) {
                        val conflict=list.any { row.overlaps(it) }
                        EntryText(row.time,13,if(conflict) EntryDanger else tint,true,Modifier.width(108.dp))
                        EntryText((if(conflict) "冲突 · " else "")+row.label,14,modifier=Modifier.weight(1f))
                    }
                }
            }
        }
        return
    }
    val offset=dates.first().dayOfWeek.value-1
    val weeks=(dates.size+offset+6)/7
    Column(Modifier.fillMaxSize().padding(horizontal=layout.gutter)) {
        Row(Modifier.fillMaxWidth()) {
            repeat(7) { Box(Modifier.weight(1f).padding(vertical=5.dp),contentAlignment=Alignment.Center) {
                EntryText(weekdays[it].takeLast(1),13,EntryMuted,true)
            } }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val cell=maxOf(if(layout.tablet) 104.dp else 82.dp,maxHeight/weeks)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                repeat(weeks) { w ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(7) { d ->
                            val date=dates.getOrNull(w*7+d-offset)
                            val slot=Modifier.weight(1f).height(cell).padding(1.dp)
                            if(date==null) Spacer(slot) else {
                                val list=agenda.getValue(date)
                                val shape=androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                                Column(slot.background(if(date==today) Mint else CardPaper,shape)
                                    .then(if(date==selected) Modifier.border(1.dp,EntryAccent,shape) else Modifier)
                                    .clickable { open(date) }.padding(3.dp)) {
                                    EntryText(date.dayOfMonth.toString(),14,if(date==today) EntryAccent else EntryInk,true)
                                    val limit=if(layout.tablet) 3 else 2
                                    for(item in list.take(limit)) {
                                        val tint=if(list.any { item.overlaps(it) }) EntryDanger
                                            else if(item.lesson!=null) Wash.PROJECT.ink else Wash.PLAN.ink
                                        androidx.compose.foundation.text.BasicText(
                                            (if(layout.tablet) item.time.substringBefore('–')+" " else "")+item.title,
                                            Modifier.fillMaxWidth().padding(top=2.dp).background(wash(tint,.11f),shape).padding(horizontal=2.dp),
                                            style=androidx.compose.ui.text.TextStyle(color=tint,fontSize=if(layout.tablet) 13.sp else 11.sp),
                                            maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    }
                                    if(list.size>limit) EntryText("+${list.size-limit}",11,EntryMuted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun EditLesson(
    lesson: Lesson, table: Timetable, busy: Boolean, error: String?, close: () -> Unit, homeworkChange: (Timetable) -> Unit, save: (Timetable) -> Unit,
) {
    val course = lesson.course
    if (lesson.exam) {
        val original = table.courses.first { it.id == course.id }
        var draft by rememberSaveable(lesson.key) { mutableStateOf(original.exams.first { it.id==lesson.examId }) }
        Dialog(onDismissRequest = close) {
            Column(Modifier.background(CardPaper,CardShape).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EntryText(course.name,17,bold=true)
                dev.local.taskplanner.course.ExamFields(draft) { draft = it }
                val valid = draft.valid
                if (!valid) EntryText("请检查名称、日期和起止时间",color=EntryDanger)
                if (error != null) EntryText(error,color=EntryDanger)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    EntryButton("取消",close,enabled=!busy)
                    EntryButton("移除",{
                        save(table.upsert(original.copy(exams=original.exams.filterNot { it.id==draft.id })))
                    },color=EntryDanger,enabled=!busy)
                    EntryButton("保存考试",{
                        save(table.upsert(original.copy(exams=original.exams.map { if(it.id==draft.id) draft else it })))
                    },filled=true,enabled=!busy && valid)
                }
            }
        }
        return
    }
    var name by rememberSaveable { mutableStateOf(course.name) }
    var location by rememberSaveable { mutableStateOf(course.location) }
    var start by rememberSaveable { mutableStateOf(course.start.toString()) }
    var end by rememberSaveable { mutableStateOf(course.end.toString()) }
    val context = LocalContext.current
    var date by rememberSaveable { mutableStateOf(lesson.date.toString()) }
    val range = table.ranges().getValue(course.termId)
    val selected = LocalDate.parse(date)
    val valid = name.isNotBlank() && start < end && selected in range.start..range.end
    Dialog(onDismissRequest = { if (!busy) close() }) {
        Column(Modifier.background(CardPaper).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EntryText("仅修改 ${lesson.date} 的课程", size = 17, bold = true)
            val homework = table.hasHomework(lesson)
            EntryButton((if(homework) "☑ " else "☐ ") +
                (if(lesson.date == LocalDate.now()) "今日有作业" else "本次有作业"),
                { homeworkChange(table.setHomework(lesson,!homework)) },Modifier.fillMaxWidth(),filled=homework,enabled=!busy)
            if(homework) {
                val key="${lesson.key}/homework"
                val state=WorkState.decode(table.work[key])
                val task=course.homeworkTask
                val due=(state.deadline ?: task.deadline?.on(task.dateFor(lesson.date)))?.takeIf { it>0 }
                EntryDateInput("本次作业截止时间（即时保存）",due?.toString().orEmpty(),{ value ->
                    if(!busy) homeworkChange(table.copy(work=table.work+
                        (key to state.copy(deadline=value.toLongOrNull() ?: 0L).encode())))
                })
            }
            EntryText("勾选立即添加，取消即删除本次作业及进度。",13,EntryMuted)
            EntryButton("上课日期  $date", {
                inputDate(context,"上课日期",selected) { date=it.toString() }
            })
            EntryTextInput("名称", name, { name = it })
            EntryTextInput("上课地点", location, { location = it })
            TimeField("开始时间", LocalTime.parse(start)) { start = it }
            TimeField("结束时间", LocalTime.parse(end)) { end = it }
            if (!valid) EntryText("请填写名称，日期须在学期内，结束时间须晚于开始。", color = EntryDanger)
            EntryButton("仅本次停课", {
                android.app.AlertDialog.Builder(context).setTitle("确定本次停课？")
                    .setMessage("本次课程及关联作业、复习将隐藏。可在原日期的「校历」中恢复。")
                    .setNegativeButton("取消",null).setPositiveButton("停课") { _,_ ->
                        save(table.copy(adjustments = table.adjustments + (lesson.key to LessonChange(course.name,
                            course.location,course.start.toString(),course.end.toString(),"cancel"))))
                    }.show()
            }, color = EntryDanger, enabled = !busy)
            if (error != null) EntryText(error, color = EntryDanger)
            if (lesson.key in table.adjustments) {
                EntryButton("恢复课表安排", { save(table.copy(adjustments = table.adjustments - lesson.key)) },
                    Modifier.fillMaxWidth(), enabled = !busy)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EntryButton("取消", close, Modifier.weight(1f), enabled = !busy)
                EntryButton("保存", {
                    val change = LessonChange(name.trim(), location.trim(), start, end, if (selected == lesson.origin) "" else date)
                    save(table.copy(adjustments = table.adjustments + (lesson.key to change)))
                }, Modifier.weight(1f), filled = true, enabled = !busy && valid)
            }
        }
    }
}
