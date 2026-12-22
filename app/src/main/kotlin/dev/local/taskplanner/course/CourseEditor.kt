package dev.local.taskplanner.course

import android.app.AlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.entry.*
import java.time.LocalTime

@Composable
internal fun CourseEditor(
    planner: dev.local.taskplanner.navigation.PlannerState,
    initial: Course, existing: Boolean, busy: Boolean, error: String?,
    onClose: () -> Unit, onDelete: () -> Unit, onSave: (Course, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var course by rememberSaveable { mutableStateOf(initial.withHomework(initial.homework)) }
    var validation by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler { if (!busy) onClose() }

    fun submit(sync:Boolean=false) {
        validation = when {
            course.name.isBlank() -> "请填写课程名称"
            course.end <= course.start -> "结束时间须晚于开始时间"
            runCatching { parseWeeks(course.weeks) }.isFailure -> "周次可填全周、单周、双周或 1-3,5-8"
            course.exams.any { !it.valid } -> "请填写各场考试名称和日期，结束时间须晚于开始时间"
            course.tasks.any { it.name.isBlank() } -> "请填写关联任务名称"
            course.review && course.spacing.isNotBlank() && !course.validSpacing() -> "请用逗号分隔 1～365 天的间隔，最多 20 次"
            else -> null
        }
        if(validation!=null) return
        val draft=course.copy(
            name = course.name.trim(), alias=course.alias.trim(), location = course.location.trim(), weeks = course.weeks.trim(),
            tasks = course.tasks.map { it.copy(name = it.name.trim()) },
        )
        if(!sync) { onSave(draft,false); return }
        val peers=planner.timetable?.peers(draft).orEmpty()
        if(peers.isEmpty()) { validation="本学期没有其他同名课程";return }
        AlertDialog.Builder(context).setTitle("同步「${draft.name}」到 ${peers.size} 个时段？")
            .setMessage(peers.joinToString("、") { "${weekdays[it.weekday-1]} ${it.start}" }+
                "\n保存本课并覆盖同名课的别名、教师信息、资料、复习、默认作业和其他关联任务。合并考试，共享项目与普通任务。各自的上课时间、周次、教室和单次作业设置保留。")
            .setNegativeButton("取消",null).setPositiveButton("保存并同步"){_,_->onSave(draft,true)}.show()
    }

    Column(Modifier.fillMaxSize().background(CardPaper).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            EntryText(if (existing) "编辑课程" else "添加课程", size = 22, bold = true, modifier = Modifier.weight(1f))
            EntryButton("关闭", onClose, enabled = !busy)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            EntryTextInput("名称", course.name, { course = course.copy(name = it) })
            EntryTextInput("课程别名（选填，用于任务和复习）",course.alias,{course=course.copy(alias=it)})
            EntryTextInput("上课地点", course.location, { course = course.copy(location = it) })
            EntryChoiceInput("星期", course.weekday.toString(),
                weekdays.mapIndexed { index, label -> FieldChoice((index + 1).toString(), label) },
                { course = course.copy(weekday = it.toInt()) }, optional = false)
            CourseTime(course) { course = it }
            EntryTextInput("上课周次（全周、单周、双周或 1-3,5-8）", course.weeks, { course = course.copy(weeks = it) })
            EntryTextInput("教师及其他信息", course.details, { course = course.copy(details = it) })
            Toggle("复习", course.review) { course = course.copy(review = it) }
            if(course.review) {
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    EntryButton("仅当天",{course=course.copy(spacing="")},filled=course.spacing.isBlank())
                    EntryButton("间隔复习",{course=course.copy(spacing="1,2,4,7,15")},filled=course.spacing.isNotBlank())
                }
                EntryTextInput("每次完成后间隔天数（逗号分隔，留空仅当天）",course.spacing,{course=course.copy(spacing=it)})
            }
            EntryTextInput("课程资料 · 笔记、链接",course.resources,{course=course.copy(resources=it)},multiline=true)
            ReferenceTools(course.resources){course=course.copy(resources=it)}
            Markdown(course.resources)
            EntryButton("同步设置到本学期所有同名课",{ submit(true) },Modifier.fillMaxWidth(),enabled=!busy)
            EntryText("课程考试 · ${course.exams.size} 场",16,bold=true)
            for(exam in course.exams) key(exam.id) {
                Column(Modifier.fillMaxWidth().paperCard(Sky).padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    ExamFields(exam) { next ->
                        course=course.copy(exams=course.exams.map { if(it.id==exam.id) next else it })
                    }
                    EntryButton("移除这场考试",{
                        course=course.copy(exams=course.exams-exam)
                    },color=EntryDanger)
                }
            }
            EntryButton("添加考试",{course=course.copy(exams=course.exams+CourseExam())})
            if (existing) {
                CourseEntries(initial, planner, EntryType.PROJECT)
                CourseEntries(initial, planner, EntryType.TASK)
            } else EntryText("保存课程后可关联或新建项目和任务", 13, EntryMuted)
            Toggle("需要作业", course.homework) { course = course.withHomework(it) }
            EntryText("勾选后自动添加作业关联任务。日程中可单独调整某次课的作业。",13,EntryMuted)
            EntryText("课程关联任务 · ${course.tasks.size}",16,bold=true)
            EntryText("手动添加的关联任务按期生成普通任务，未完成的会保留到下一天。修改或移除规则不影响已生成的任务。",13,EntryMuted)
            for ((index, task) in course.tasks.withIndex()) key(task.id) {
                Column(Modifier.fillMaxWidth().paperCard(EntryAccent).padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    fun update(next: CourseTask) {
                        course = course.copy(tasks = course.tasks.map { if (it.id == task.id) next else it })
                    }
                    if(task.isHomework) EntryText("作业 · 每次课一项",14,EntryAccent,bold=true)
                    EntryTextInput("任务名称 ${index + 1}", task.name, { update(task.copy(name = it)) })
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        EntryButton("随课程",{update(task.copy(fixedWeekday=0))},filled=task.fixedWeekday==0)
                        EntryButton("周内固定时间",{update(task.copy(fixedWeekday=course.weekday))},filled=task.fixedWeekday!=0)
                    }
                    if(task.fixedWeekday!=0) {
                        if(task.isHomework) EntryText("按每次课所在周的指定日期生成，停课或本次无作业时跳过。",13,EntryMuted)
                        EntryChoiceInput("每周",task.fixedWeekday.toString(),weekdays.mapIndexed { i,day ->
                            FieldChoice((i+1).toString(),day)
                        },{ update(task.copy(fixedWeekday=it.toInt())) },optional=false)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            EntryButton("课前", { update(task.copy(offsetDays = -maxOf(1,kotlin.math.abs(task.offsetDays)))) }, filled = task.offsetDays < 0)
                            EntryButton("当天", { update(task.copy(offsetDays = 0)) }, filled = task.offsetDays == 0)
                            EntryButton("课后", { update(task.copy(offsetDays = maxOf(1,kotlin.math.abs(task.offsetDays)))) }, filled = task.offsetDays > 0)
                        }
                        if (task.offsetDays != 0) key(task.id,task.offsetDays < 0) {
                            var days by rememberSaveable { mutableStateOf(kotlin.math.abs(task.offsetDays).toString()) }
                            EntryTextInput(if(task.offsetDays < 0) "提前天数" else "推后天数",days,{ input ->
                                if (input.isEmpty() || input.toIntOrNull() in 1..999) {
                                    days = input
                                    update(task.copy(offsetDays = (input.toIntOrNull() ?: 1) * if(task.offsetDays < 0) -1 else 1))
                                }
                            },numeric=true)
                            if(days.isEmpty()) EntryText("留空按 1 天安排",13,EntryMuted)
                        }
                    }
                    ClockInput("任务时间（选填）", task.time) { update(task.copy(time = it)) }
                    if(task.time.isBlank()) EntryText("默认 00:00，视图不显示时刻。",13,EntryMuted)
                    DeadlineFields("关联任务",task.deadline) { update(task.copy(deadline=it)) }
                    EntryButton("移除任务", {
                        course = if(task.isHomework) course.withHomework(false) else course.copy(tasks = course.tasks - task)
                    }, color = EntryDanger)
                }
            }
            EntryButton("添加关联任务", { course = course.copy(tasks = course.tasks + CourseTask()) }, Modifier.fillMaxWidth())
        }
        (validation ?: error)?.let { EntryText(it, color = EntryDanger) }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (existing) EntryButton("删除课程", {
                AlertDialog.Builder(context).setTitle("删除「${initial.name}」？")
                    .setMessage("会移除此课程和未来安排。以前尚未完成的复习和作业将继续保留。")
                    .setNegativeButton("取消", null).setPositiveButton("确认删除") { _, _ -> onDelete() }.show()
            }, color = EntryDanger, enabled = !busy)
            EntryButton("保存", { submit() }, Modifier.weight(1f), filled = true, enabled = !busy)
        }
    }
}

@Composable
internal fun ExamFields(exam: CourseExam, change: (CourseExam) -> Unit) {
    EntryTextInput("考试名称",exam.name,{change(exam.copy(name=it))})
    DateOnly("考试日期",exam.date) { change(exam.copy(date=it)) }
    ClockInput("考试开始",exam.start,false) { change(exam.copy(start=it)) }
    ClockInput("考试结束",exam.end,false) { change(exam.copy(end=it)) }
    EntryTextInput("考场",exam.room,{change(exam.copy(room=it))})
}

@Composable
private fun DeadlineFields(label:String,rule:CourseDeadline?,change:(CourseDeadline?)->Unit) {
    Toggle("设置${label}默认截止时间",rule!=null) { enabled ->
        change(if(enabled) CourseDeadline(0,"23:59",java.time.LocalDate.now().toString()) else null)
    }
    if(rule!=null) {
        var days by rememberSaveable { mutableStateOf(rule.days.toString()) }
        EntryTextInput("生成后几天截止（0 为当天）",days,{ value ->
            if(value.isEmpty() || value.toIntOrNull() in 0..999) {
                days=value
                change(rule.copy(days=value.toIntOrNull() ?: 0))
            }
        },numeric=true)
        ClockInput("截止时分",rule.time,false) { change(rule.copy(time=it)) }
    }
}

@Composable
private fun CourseEntries(course: Course, planner: dev.local.taskplanner.navigation.PlannerState, type: EntryType) {
    val all = planner.entries.orEmpty()
    val active = all.available().filterNot { it.inInbox || it.isArchived }
    val candidates = active.filter { it.type == type }
    val index = remember(all) { EntryIndex(all) }
    val parentField = requireNotNull(type.parentField)
    val parents = active.filter { it.type.childType == type }
    val label = type.label
    val shared = planner.timetable?.courses.orEmpty().filter { it.id==course.id ||
        (course.settingsId.isNotEmpty() && course.settingsId==it.settingsId && course.termId==it.termId && course.name==it.name) }
    fun belongs(item:PlannerEntry)=shared.any { it.owns(item.properties[EntryField.COURSE]) }
    var open by rememberSaveable { mutableStateOf(false) }
    var id by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var deadline by rememberSaveable { mutableStateOf("") }
    var heart by rememberSaveable { mutableStateOf(false) }
    var parentId by rememberSaveable { mutableStateOf("") }
    fun edit(item: PlannerEntry?) {
        id = item?.id?.toString().orEmpty()
        name = item?.title.orEmpty()
        deadline = item?.properties?.get(EntryField.DEADLINE).orEmpty()
        heart = item?.fromHeart==true
        parentId = item?.properties?.get(parentField).orEmpty()
        open = true
    }
    EntryText("课程$label",16,bold=true)
    if (type == EntryType.TASK) EntryText("普通任务只创建一次，每次上课都要做的事项请在下方设置。",13,EntryMuted)
    for (item in candidates.filter { belongs(it) }) {
        val parent = parents.find { it.id.toString() == item.properties[parentField] }
        val status = if (type == EntryType.TASK) {
            val progress = item.progress(planner.day)
            "${progress.marked.values.count { it.status==SubtaskStatus.DONE }}/${progress.count}"
        } else "${index.percent(item,planner.day)}%"
        val display=if(type==EntryType.TASK) "${course.shortName}：${item.title}" else item.title
        val due=item.properties[EntryField.DEADLINE]?.toLongOrNull()?.let { " · 截止 "+it.ideaTime() }.orEmpty()
        EntryButton("$display  $status$due" + (parent?.let { " · ${it.title}" } ?: ""),
            { edit(item) }, Modifier.fillMaxWidth())
    }
    EntryButton("新建或关联$label", { edit(null) }, enabled = !planner.busy && planner.entries != null)
    if (open) androidx.compose.ui.window.Dialog(onDismissRequest = { open = false }) {
        Column(Modifier.background(CardPaper,CardShape).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EntryText("${course.name} · 课程$label",17,bold=true)
            val item = candidates.find { it.id.toString() == id }
            val choices = candidates.filter { p -> p == item || planner.timetable?.courses.orEmpty().none { it.owns(p.properties[EntryField.COURSE]) } }
            EntryChoiceInput(label, id, listOf(FieldChoice("", "新建$label")) + choices.map {
                FieldChoice(it.id.toString(),it.title)
            }, { value -> edit(candidates.find { it.id.toString() == value }) }, optional=false)
            EntryTextInput("${label}名称",name,{ name = it })
            if(type==EntryType.PROJECT) Toggle("从心 · 每天一个子任务",heart) { heart=it }
            EntryDateInput("截止时间（选填）",deadline,{deadline=it},showTodayShortcut=true)
            if(type==EntryType.PROJECT) EntryChoiceInput("同时${parentField.label}（可选）",parentId,parents.map { FieldChoice(it.id.toString(),it.title) },{parentId=it})
            EntryText("单独保存，解除课程关联会保留${label}和原有进度。",13,EntryMuted)
            if (item != null && belongs(item))
                EntryButton("解除课程关联",{
                    planner.batch(listOf(item.copy(properties=item.properties-EntryField.COURSE)))
                    open=false
                },enabled=!planner.busy)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                EntryButton("返回",{open=false})
                EntryButton("保存$label",{
                    val entry=item ?: PlannerEntry(java.util.UUID.randomUUID(),type,name.trim(),"",emptyMap(),false)
                    val fields=entry.properties.toMutableMap()
                    if(type==EntryType.PROJECT) {
                        if(heart) fields[EntryField.HEART]="是" else fields.remove(EntryField.HEART)
                    }
                    if(deadline.isBlank()) fields.remove(EntryField.DEADLINE) else fields[EntryField.DEADLINE]=deadline
                    if(item==null || !belongs(item)) fields[EntryField.COURSE]=course.id
                    if(type==EntryType.PROJECT) { if(parentId.isEmpty()) fields.remove(parentField) else fields[parentField]=parentId }
                    if(type==EntryType.TASK && item==null) fields[EntryField.SUBTASK_PROGRESS]=EntryProgress().encode()
                    planner.batch(listOf(entry.copy(title=name.trim(),properties=fields)))
                    open=false
                },filled=true,enabled=!planner.busy && name.isNotBlank() && (id.isEmpty() || item!=null))
            }
        }
    }
}

@Composable
private fun CourseTime(course: Course, change: (Course) -> Unit) {
    val periods = sections.getValue(course.section)
    val choices = sections.map { (number, range) -> FieldChoice(number.toString(), "第${number}大节  ${range.times()}") } +
        FieldChoice("custom", "自定义时间")
    EntryChoiceInput("大节", if (course.custom) "custom" else course.section.toString(), choices, { selected ->
        if (selected == "custom") {
            change(course.copy(customStart = course.start.toString(), customEnd = course.end.toString()))
        } else if (course.custom || selected.toInt() != course.section) {
            val range = sections.getValue(selected.toInt())
            change(course.copy(section = selected.toInt(), first = range.first, count = range.count(),
                customStart = "", customEnd = ""))
        }
    }, optional = false)
    if (course.custom) {
        TimeField("开始时间", course.start) { change(course.copy(customStart = it)) }
        TimeField("结束时间", course.end) { change(course.copy(customEnd = it)) }
        return
    }
    val counts = when (course.section) {
        2, 6 -> listOf(2, 3)
        3 -> listOf(2, 4)
        else -> listOf(2)
    }
    if (counts.size == 1) {
        EntryText("2 小节 · ${periods.times()}（固定）", color = EntryMuted)
        return
    }
    EntryChoiceInput("小节数", course.count.toString(), counts.map {
        FieldChoice(it.toString(), if (it == 4) "4 小节（第三、四大节连上）" else "$it 小节")
    }, { change(course.copy(count = it.toInt(), first = periods.first)) }, optional = false)
    val ranges = (periods.first..maxOf(periods.first, periods.last - course.count + 1)).map { first ->
        val range = first until first + course.count
        FieldChoice(first.toString(), "第$first–${range.last}小节  ${range.times()}")
    }
    if (ranges.size == 1) EntryText(ranges.first().label, size = 14, color = EntryMuted)
    else EntryChoiceInput("时间", course.first.toString(), ranges,
        { change(course.copy(first = it.toInt())) }, optional = false)
}

@Composable
private fun Toggle(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EntryText(label, bold = true, modifier = Modifier.weight(1f))
        EntryButton("需要", { change(true) }, filled = enabled)
        EntryButton("不需要", { change(false) }, filled = !enabled)
    }
}

@Composable
internal fun TimeField(label: String, time: LocalTime, change: (String) -> Unit) {
    ClockInput(label,time.toString(),false,change)
}
