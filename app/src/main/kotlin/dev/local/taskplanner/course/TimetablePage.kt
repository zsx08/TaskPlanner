package dev.local.taskplanner.course

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.entry.*
import dev.local.taskplanner.navigation.PlannerState
import java.time.LocalDate

@Composable
internal fun TimetablePage(planner: PlannerState, onClose: () -> Unit) {
    val table = planner.timetable
    var selected by rememberSaveable { mutableStateOf("main") }
    var creating by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) planner.importCourses(uri, selected)
    }
    var editing by rememberSaveable { mutableStateOf<Course?>(null) }
    var term by rememberSaveable { mutableStateOf(false) }
    var compact by rememberSaveable { mutableStateOf(false) }
    val horizontal = rememberScrollState()
    val vertical = rememberScrollState()
    val busy = planner.busy
    BackHandler { if (!busy) onClose() }
    if (table == null) {
        Column(Modifier.fillMaxSize().background(CardPaper).padding(16.dp)) {
            EntryButton("返回", onClose)
            EntryText(planner.courseMessage ?: "正在读取课表…")
            if (planner.courseMessage != null) EntryButton("重试", planner::loadTimetable)
        }
        return
    }
    val draft = editing
    if (draft != null) {
        val existing = table.courses.any { it.id == draft.id }
        FormSurface { CourseEditor(planner, draft, existing, busy, planner.error, onClose = { editing = null },
            onDelete = { planner.saveTimetable(table.preserveBeforeEdit(LocalDate.now()).remove(draft)) { editing = null } },
            onSave = { course,sync ->
                planner.saveTimetable(table.saveCourse(course,LocalDate.now(),sync)) { editing = null }
            }) }
        return
    }
    val ranges = table.ranges()
    val range = ranges[selected] ?: ranges.getValue("main")
    if (term) {
        val initial = if (creating) Timetable(start = range.end.plusDays(1)) else table.copy(start = range.start, end = range.end)
        TermDialog(initial, busy, planner.error, { term = false }) { start, end ->
            val target = if (creating) java.util.UUID.randomUUID().toString() else selected
            planner.saveTimetable(table.preserveBeforeEdit(LocalDate.now()).setTerm(target, TermDates(start,end))) {
                selected = target
                term = false
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Paper)) {
        MorningHeader("课表", back = { if (!busy) onClose() }) {
            EntryButton("导入 XLS", { picker.launch(arrayOf("*/*")) }, enabled = !busy)
            EntryButton("添加", { editing = Course(termId = selected) }, filled = true, enabled = !busy)
        }
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                EntryChoiceInput("当前编辑学期", selected, ranges.map { (id, dates) ->
                    FieldChoice(id, "${dates.start} 至 ${dates.end}")
                }, { selected = it }, optional = false)
            }
            EntryButton("改日期", { creating = false; term = true }, enabled = !busy)
            EntryButton("新学期", { creating = true; term = true }, enabled = !busy)
        }
        val message = planner.error ?: planner.courseMessage
        if (message != null) EntryText(message, size = 14, color = if (planner.error != null) EntryDanger else EntryAccent,
            modifier = Modifier.padding(start = 12.dp, top = 6.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            EntryText(if (compact || LocalPlannerLayout.current.width >= 680.dp) "长按课程编辑" else "左右滑动查看各天，长按课程编辑",
                size = 13, color = EntryMuted, modifier = Modifier.weight(1f))
            EntryButton(if (compact) "详情" else "整周", { compact = !compact })
        }
        WeekGrid(table.courses.filter { it.termId == selected }, compact, horizontal, vertical) { if (!busy) editing = it }
    }
}

@Composable
private fun TermDialog(
    table: Timetable, busy: Boolean, error: String?, close: () -> Unit, save: (LocalDate, LocalDate) -> Unit,
) {
    var start by rememberSaveable { mutableStateOf(table.start.toString()) }
    var end by rememberSaveable { mutableStateOf(table.end.toString()) }
    val from = LocalDate.parse(start)
    val until = LocalDate.parse(end)
    val valid = until >= from && until < from.plusYears(1)
    Dialog(onDismissRequest = { if (!busy) close() }) {
        Column(Modifier.background(CardPaper).verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EntryText("学期时间", size = 20, bold = true)
            DateField("开始日期", from) { start = it.toString() }
            DateField("结束日期", until) { end = it.toString() }
            EntryText("开始日期所在周为第 1 周，每周一开始。放假期间自动停课。", size = 14, color = EntryMuted)
            if (from.year !in 2026..2027 || until.year !in 2026..2027) {
                EntryText("2026、2027 年以外仅按节日日期推算，不含调休。", size = 14, color = EntryMuted)
            }
            if (!valid) EntryText("请按先后顺序选择一年内的日期", color = EntryDanger)
            if (error != null) EntryText(error, color = EntryDanger)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EntryButton("取消", close, Modifier.weight(1f), enabled = !busy)
                EntryButton("保存", { save(from, until) }, Modifier.weight(1f), filled = true, enabled = valid && !busy)
            }
        }
    }
}

@Composable
private fun DateField(label: String, date: LocalDate, change: (LocalDate) -> Unit) {
    val context = LocalContext.current
    EntryPicker(label, date.toString()) {
        inputDate(context,label,date,change=change)
    }
}

private val gridLine get() = EntryLine
private val cellColor get() = CardPaper
private val courseInk get() = EntryAccent

@Composable
private fun WeekGrid(
    courses: List<Course>, compact: Boolean, horizontal: ScrollState, vertical: ScrollState, edit: (Course) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = when {
            compact -> (maxWidth - 44.dp) / 7
            maxWidth >= 680.dp -> (maxWidth - 76.dp) / 7
            else -> 126.dp
        }
        Column {
            GridRow(null, width, compact, horizontal, emptyList(), edit)
            Column(Modifier.weight(1f).verticalScroll(vertical)) {
                for (section in sections.keys) GridRow(section, width, compact, horizontal, courses, edit)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridRow(
    section: Int?, width: Dp, compact: Boolean, horizontal: ScrollState, courses: List<Course>, edit: (Course) -> Unit,
) {
    val header = section == null
    val cell = Modifier.fillMaxHeight().background(if (header) Mint else cellColor)
        .border(0.5.dp, gridLine)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = if (header) 42.dp else 94.dp)) {
        Column(Modifier.width(if (compact) 44.dp else 76.dp).then(cell).padding(vertical = 6.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (section != null) {
                val periods = sections.getValue(section)
                EntryText("第${section}节", if (compact) 11 else 14, bold = true)
                EntryText(startTime(periods.first).toString(), if (compact) 10 else 13, color = EntryMuted)
                EntryText(endTime(periods.last).toString(), if (compact) 10 else 13, color = EntryMuted)
            }
        }
        Row(Modifier.weight(1f).then(if (compact) Modifier else Modifier.horizontalScroll(horizontal))) {
            weekdays.forEachIndexed { index, day ->
                Column(Modifier.width(width).then(cell),
                    horizontalAlignment = if (header) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = if (header) Arrangement.Center else Arrangement.Top) {
                    if (header) EntryText(day, if (compact) 11 else 15, bold = true, color = EntryMuted)
                    for (course in courses.filter { it.weekday == index + 1 &&
                        (it.row == section || (section == 4 && it.merged)) }.sortedBy { it.start }) {
                        Column(Modifier.fillMaxWidth().padding(2.dp).background(Paper, CardShape).combinedClickable(
                            onClick = {}, onLongClickLabel = "编辑课程", onLongClick = { edit(course) },
                        ).padding(if (compact) 3.dp else if (width < 120.dp) 5.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            EntryText(course.name, if (compact) 11 else 14, color = courseInk, bold = true)
                            val detail = listOf(course.details, course.weeks, course.location)
                                .filter { it.isNotBlank() }.joinToString("；")
                            if (!compact) EntryText(detail, 12, color = EntryMuted)
                            else if (course.weeks != "全周") EntryText(course.weeks, 10, color = EntryMuted)
                            if (!compact && (course.custom || course.merged || (course.section in listOf(2, 6) && course.count == 2))) {
                                EntryText("${course.start}–${course.end}", 12, color = EntryAccent)
                            }
                        }
                    }
                }
            }
        }
    }
}
