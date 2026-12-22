package dev.local.taskplanner.entry

import android.app.AlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.util.UUID
import java.time.LocalDate

@Composable
private fun ProjectDayPanel(log:String?,active:Boolean,change:(String)->Unit) {
    val date=LocalDate.now().toString()
    val records=remember(log){ projectDays(log) }
    val current=records[date] ?: ProjectDay()
    if(active) {
        EntryText("每天一个子任务，勾选只完成当天。整个项目需手动点击“完成项目”。",13,EntryMuted)
        EntryButton((if(current.done) "✓ " else "□ ")+date+" · 今日子任务",{
            change(writeProjectDay(log,date,current.copy(done=!current.done)))
        },filled=current.done)
        EntryTextInput("今日内容与总结",current.summary,{
            change(writeProjectDay(log,date,current.copy(summary=it)))
        },multiline=true)
    }
    val history=if(active) records-date else records
    if(history.isNotEmpty()) {
        var expanded by rememberSaveable { mutableStateOf(!active) }
        EntryButton("每日记录（${history.size}）"+if(expanded) " ▴" else " ▾",{expanded=!expanded})
        if(expanded) for((key,record) in history.toSortedMap(reverseOrder())) {
            EntryText(key+if(record.done) " · 已完成" else " · 未完成",14,EntryAccent)
            if(record.summary.isNotBlank()) EntryText(record.summary,14)
        }
    }
}

private val IntakeAdvancedFields = setOf(EntryField.AREA, EntryField.TIME_KIND, EntryField.START_CONDITION)

@Composable
internal fun EntryEditor(
    existing: PlannerEntry?,
    entries: List<PlannerEntry>,
    options: List<ManagedOption>,
    fullEdit: Boolean,
    shared:String,
    timetable:dev.local.taskplanner.course.Timetable?,
    parent: PlannerEntry?,
    onCancelTask: (UUID) -> Unit,
    scheduleDate: LocalDate?,
    newIdea: Boolean,
    initialType: EntryType?,
    converting: Boolean,
    onReturn: (PlannerEntry) -> Unit,
    saving: Boolean,
    error: String?,
    onClose: () -> Unit,
    onDelete: (UUID) -> Unit,
    onRestore: (PlannerEntry) -> Unit,
    onFinishGroup: (PlannerEntry) -> Unit,
    onSave: (PlannerEntry) -> Unit,
    onSaveAndOpen: (PlannerEntry,Int) -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val id = rememberSaveable { existing?.id?.toString() ?: UUID.randomUUID().toString() }
    var title by rememberSaveable { mutableStateOf(existing?.title ?: shared.lineSequence().firstOrNull().orEmpty().take(80)) }
    var description by rememberSaveable { mutableStateOf(existing?.description ?: if(shared==title) "" else shared) }
    val fixedParentField=when(parent?.type) {
        EntryType.PROJECT -> EntryField.SUPER_PROJECT
        EntryType.GOAL -> EntryField.GOAL
        else -> null
    }
    var type by rememberSaveable {
        mutableStateOf(existing?.type ?: when {
            parent != null -> EntryType.PROJECT
            newIdea -> EntryType.IDEA
            initialType != null -> initialType
            scheduleDate != null -> EntryType.EVENT
            else -> EntryType.TASK
        })
    }
    var values by rememberSaveable {
        val initial = HashMap(existing?.properties.orEmpty().mapKeys { it.key.name })
        if (parent != null) initial[requireNotNull(fixedParentField).name] = parent.id.toString()
        if (parent?.type == EntryType.GOAL) {
            initial[EntryField.AREA.name]=parent.properties[EntryField.AREA].orEmpty()
            initial[EntryField.AREA_MODE.name]="inherit"
        }
        initial[EntryField.COMMITMENT.name] = if (existing?.type == EntryType.IDEA) existing.stage.name else IdeaStage.IDEA.name
        mutableStateOf<Map<String,String>>(initial)
    }
    var missingTitle by rememberSaveable { mutableStateOf(false) }
    var formError by rememberSaveable { mutableStateOf<String?>(null) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    val inLibrary = existing?.inInbox == false && !converting
    val storedProgress = existing?.properties?.get(EntryField.SUBTASK_PROGRESS)
    var progressJson by rememberSaveable { mutableStateOf(storedProgress.orEmpty()) }
    val minimumCount=if(type==EntryType.PROJECT) 0 else 1
    var countText by rememberSaveable(type) {
        mutableStateOf(if(existing?.type==type && !storedProgress.isNullOrBlank())
            EntryProgress.decode(storedProgress).count.toString() else minimumCount.toString())
    }
    val inputDate = rememberSaveable { scheduleDate ?: LocalDate.now() }
    val savedSlots = remember(existing) {
        if (existing?.inInbox == false) readSchedule(existing.properties[EntryField.TIME_BLOCKS]).map { it.id }.toSet()
        else emptySet()
    }
    var scheduleJson by rememberSaveable {
        mutableStateOf(existing?.properties?.get(EntryField.TIME_BLOCKS).orEmpty())
    }
    var drafts by rememberSaveable { mutableStateOf<Map<String,String>>(emptyMap()) }
    val blankId = rememberSaveable { UUID.randomUUID() }
    val slots = remember(scheduleJson,drafts,type,scheduleDate) {
        val original = readSchedule(scheduleJson).ifEmpty {
            if (type == EntryType.EVENT || scheduleDate != null) listOf(ScheduleSlot(id=blankId)) else emptyList()
        }
        original.map { it.withTimes(drafts,inputDate) }
    }
    val scheduleFirst = type == EntryType.EVENT || (scheduleDate != null && type.hasSchedule)
    val editTime: (String,String)->Unit = { k,v -> drafts=HashMap(drafts).apply { put(k,v) } }
    val changeSlots: (List<ScheduleSlot>)->Unit = { next ->
        drafts=HashMap(drafts.filterKeys { key -> next.any { it.id.toString()==key.substringBefore('/') } })
        scheduleJson=next.encodeSchedule()
    }
    val progress = remember(progressJson) { EntryProgress.decode(progressJson) }
    val previewCount = countText.toIntOrNull()?.coerceAtLeast(minimumCount) ?: minimumCount
    val daily = type == EntryType.ROUTINE
    val fields = type.fields()
    val plan = type == EntryType.IDEA && values[EntryField.COMMITMENT.name] == IdeaStage.PLAN.name
    val heart=type==EntryType.PROJECT && values[EntryField.HEART.name]=="是"
    val visibleFields = fields.filterNot {
        it==EntryField.HEART || it==EntryField.DEADLINE ||
        it == EntryField.COURSE || it == EntryField.URGENCY || (it == EntryField.EXPECTED_START && !plan) ||
            it == fixedParentField
    }
    val (advancedFields, basicFields) = visibleFields.partition { it.advanced || (!inLibrary && it in IntakeAdvancedFields) }
    val weighted = when(type) {
        EntryType.PROJECT -> !values[EntryField.SUPER_PROJECT.name].isNullOrBlank()
        EntryType.TASK -> existing?.properties?.get(EntryField.PROJECT)?.let { id ->
            entries.any { it.type==EntryType.PROJECT && it.id.toString()==id }
        } == true
        else -> false
    }

    fun formState() = listOf(title, description, type, values, progressJson, countText, scheduleJson, drafts)
    val initialForm = rememberSaveable { ArrayList(formState()) }
    fun closeForm() {
        if (formState() == initialForm) onClose()
        else AlertDialog.Builder(context).setTitle("放弃未保存的修改？")
            .setNegativeButton("继续编辑", null).setPositiveButton("放弃") { _, _ -> onClose() }.show()
    }
    fun submit(inInbox: Boolean, confirmed: Boolean = false, finish:Boolean=false, openIndex:Int?=null) {
        formError = null
        if (title.isBlank()) {
            missingTitle = true
            return
        }
        val entryId = UUID.fromString(id)
        if (plan && !inInbox && existing?.isArchived != true &&
            (values[EntryField.EXPECTED_START.name]?.toLongOrNull() ?: 0L) <= System.currentTimeMillis()) {
            formError = "请选择未来的计划提醒时间。"
            return
        }
        val count = countText.ifEmpty { minimumCount.toString() }.toIntOrNull()
        if(weighted && !values[EntryField.WEIGHT.name].isNullOrBlank() &&
            values[EntryField.WEIGHT.name]?.toDoubleOrNull()?.let { it.isFinite() && it>0 } != true) {
            formError="项目内权重请填写正数，留空默认为 1。"
            return
        }
        if(!inInbox && type==EntryType.GOAL && listOf(EntryField.TARGET,EntryField.AMOUNT).any { f->
            val v=values[f.name].orEmpty()
            v.isNotBlank() && v.toDoubleOrNull()?.let { it.isFinite() && (it>0 || it==0.0 && f==EntryField.AMOUNT) }!=true
        }) {
            formError="目标值应大于零，当前值可从零开始"
            return
        }
        if (type in listOf(EntryType.PROJECT,EntryType.TASK) && count != null && count > 10000) {
            formError = "单次拆分最多支持 10000 个直属子任务。"
            return
        }
        if(!inInbox && propertiesInvalid(values,fields,type)) {
            formError="检查结束日期、提醒时间（08:00）和提前分钟（0～43200，逗号分隔）"
            return
        }
        if (type.hasProgress && !heart && (count == null || count < minimumCount)) {
            formError = "子任务数至少为 $minimumCount。"
            return
        }
        if (type.hasSchedule && slots.any { it.invalidInput(drafts) }) {
            formError = "请检查日程时间，年份填 4 位，其余填 1–2 位。"
            return
        }
        val plannedSlots = if (type.hasSchedule) slots.map {
            if(it.start==null && (!inInbox || !it.empty)) it.copy(start=inputDate.atMinute(0)) else it
        }.filterNot { it.empty } else emptyList()
        val warnings = buildList {
            if (existing != null && existing.type != type)
                add("更改分类会移除原分类专属属性，原下属可能成为独立条目。")
            if (count != null && type.hasProgress && (progress.marked.keys +
                    EntryProgress.decode(storedProgress).marked.keys).any { it >= count })
                add(if(type==EntryType.PROJECT || type==EntryType.TASK) "超出数量的子任务将移至任务库独立保留。" else "减少子任务数会移除超出范围的完成、停止或等待记录。")
        }
        if (!confirmed && warnings.isNotEmpty()) {
            AlertDialog.Builder(context).setTitle("确认修改？").setMessage(warnings.joinToString("\n"))
                .setNegativeButton("返回检查", null).setPositiveButton("继续保存") { _, _ -> submit(inInbox, true,finish,openIndex) }.show()
            return
        }
        if (!inInbox && ((type == EntryType.EVENT && plannedSlots.isEmpty()) ||
            plannedSlots.any { it.toTimeBlock(entryId) == null })) {
            formError = "请填写开始时间，选填的结束时间须晚于开始。"
            return
        }
        focus.clearFocus()
        val preserved = if (existing?.type == type) existing.properties.filterKeys {
            it !in fields && it != EntryField.SUBTASK_PROGRESS && it != EntryField.TIME_BLOCKS
        } else emptyMap()
        val day = PlannerDay.current()
        val properties = (preserved + fields.mapNotNull { field ->
                values[field.name]?.trim()?.takeIf { it.isNotEmpty() }?.let { field to it }
            }).toMutableMap()
        existing?.properties?.get(EntryField.ARCHIVED_AT)?.let { properties[EntryField.ARCHIVED_AT] = it }
        if (type == EntryType.IDEA) {
            if (!plan) properties.remove(EntryField.EXPECTED_START)
            if (plan || properties[EntryField.COMMITMENT] != IdeaStage.CANDIDATE.name) properties.remove(EntryField.PLAN_DUE)
        }
        if (type.hasProgress && !heart && count != null && count>0) {
            properties[EntryField.SUBTASK_PROGRESS] = progress.forDay(day, daily).normalized(count, day).encode()
        }
        if (daily) {
            val rule = values[EntryField.REPEAT_RULE.name].orEmpty().ifBlank { "每天" }
            if (!rule.validRule() && !inInbox) {
                formError = "请检查例行事项的重复规则和数字范围。"
                return
            }
            properties[EntryField.REPEAT_RULE] = rule
            for (field in listOf(EntryField.PAUSED, EntryField.ROUTINE_LOG, EntryField.ROUTINE_START, EntryField.ROUTINE_END, EntryField.EXCEPTIONS)) {
                properties.remove(field)
                values[field.name]?.takeIf { it.isNotBlank() }?.let { properties[field] = it }
            }
            if (!inInbox && EntryField.ROUTINE_START !in properties)
                properties[EntryField.ROUTINE_START] = LocalDate.now().toString()
            val routine = Routine(properties)
            if (routine.status(LocalDate.now()) == "完成" && !EntryProgress.decode(properties[EntryField.SUBTASK_PROGRESS]).finished)
                properties[EntryField.ROUTINE_LOG] = routine.record(LocalDate.now(), "")
        }
        fun applyExtra(field: EntryField) {
            properties.remove(field)
            values[field.name]?.takeIf { it.isNotBlank() }?.let { properties[field]=it }
        }
        if (type==EntryType.PROJECT) {
            applyExtra(EntryField.AREA_MODE)
            applyExtra(EntryField.HEART_LOG)
            applyExtra(EntryField.HIDE_BOARD)
        }
        if (weighted) applyExtra(EntryField.WEIGHT)
        if (type==EntryType.GOAL) applyExtra(EntryField.SEQUENCE)
        if (inLibrary && existing?.type==type && (type.childType!=null || type==EntryType.TASK)) {
            applyExtra(EntryField.RETURN_AT)
            if ((properties[EntryField.RETURN_AT]?.toLongOrNull() ?: Long.MAX_VALUE)<=System.currentTimeMillis()) {
                formError="请选择未来的返回时间"
                return
            }
        }
        if (plannedSlots.isNotEmpty()) properties[EntryField.TIME_BLOCKS] = plannedSlots.encodeSchedule()
        if (type.childType!=null || type==EntryType.TASK) {
            properties[EntryField.TOUCHED]=System.currentTimeMillis().toString()
            if(type.childType!=null && listOf(EntryField.AMOUNT,EntryField.MILESTONES,EntryField.PROJECT_LOG).any {
                properties[it]!=existing?.properties?.get(it)
            }) {
                val snapshot=listOfNotNull(properties[EntryField.AMOUNT],properties[EntryField.MILESTONES],
                    properties[EntryField.PROJECT_LOG]?.takeLast(200)).joinToString(" · ")
                properties[EntryField.JOURNAL]=listOfNotNull(properties[EntryField.JOURNAL],System.currentTimeMillis().ideaTime()+"  "+snapshot).joinToString("\n")
            }
        }
        val result=PlannerEntry(
            id = entryId, type = type, title = title.trim(), description = description.trim(),
            properties = properties,
            inInbox = inInbox,
        )
        if (openIndex!=null) onSaveAndOpen(result,openIndex) else if(finish) onFinishGroup(result) else onSave(result)
    }

    BackHandler { if (!saving) closeForm() }
    Column(Modifier.fillMaxSize().background(CardPaper)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val heading = when {
                converting -> "转为${type.label}"
                parent != null -> "添加${type.label}"
                newIdea -> "添加构想"
                fullEdit -> "编辑条目"
                existing == null -> "添加条目"
                else -> "条目信息"
            }
            EntryText(heading, size = 23, bold = true)
            EntryButton("关闭", ::closeForm, enabled = !saving)
        }
        if (!converting && existing != null && (existing.inInbox || (existing.type == EntryType.EVENT && !existing.isArchived))) {
            EntryButton(
                label = "删除",
                onClick = {
                    AlertDialog.Builder(context).setTitle("删除条目？")
                        .setMessage(if (existing.inInbox) "将「${existing.title}」从收集箱删除。"
                            else "将删除「${existing.title}」的全部日程时间段。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确认删除") { _, _ -> onDelete(existing.id) }
                        .show()
                },
                modifier = Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 6.dp),
                color = EntryDanger,
                enabled = !saving,
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if(type==EntryType.PROJECT) {
                if(existing?.isArchived!=true) EntryChoiceInput("从心",if(heart) "是" else "否",
                    listOf(FieldChoice("否","否"),FieldChoice("是","是")), { mode ->
                        values=HashMap(values).apply { put(EntryField.HEART.name,mode) }
                    },optional=false)
                if(existing!=null && !existing.isArchived) EntryChoiceInput("在视图中隐藏项目",values[EntryField.HIDE_BOARD.name] ?: "否",
                    listOf(FieldChoice("否","否"),FieldChoice("是","是")), { v ->
                        values=HashMap(values).apply { put(EntryField.HIDE_BOARD.name,v) }
                    },optional=false)
                val log=values[EntryField.HEART_LOG.name]
                if(heart || !log.isNullOrBlank()) {
                    ProjectDayPanel(log,heart && existing?.isArchived!=true) { updated ->
                        values=HashMap(values).apply { put(EntryField.HEART_LOG.name,updated) }
                    }
                }
            }
            if (existing != null && inLibrary) {
                existing.properties[EntryField.HISTORY_LOG]?.let { EntryText(it, 13, EntryMuted) }
                if (existing.isArchived) {
                    EntryText("${existing.properties[EntryField.ARCHIVE_REASON] ?: existing.archiveGroup} · ${existing.properties[EntryField.ARCHIVED_AT]?.toLongOrNull()?.ideaTime().orEmpty()}", 15, EntryAccent)
                    val marks = existing.progress(PlannerDay.current()).marked
                    for ((index, mark) in marks.toSortedMap()) EntryText("子任务 ${index+1} · ${mark.status.label} ${mark.completedAt?.ideaTime() ?: mark.condition}", 13, EntryMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EntryButton("恢复条目", {
                            AlertDialog.Builder(context).setTitle("恢复已保存的条目？")
                                .setMessage("整组已完成或停止的进度会重置。构想回到候选，已转化的结果保留。")
                                .setNegativeButton("取消", null).setPositiveButton("恢复") { _, _ -> onRestore(existing) }.show()
                        }, enabled = !saving)
                        EntryButton("永久删除", {
                            AlertDialog.Builder(context).setTitle("永久删除「${existing.title}」？")
                                .setMessage("归档记录将被移除，下属条目保留。")
                                .setNegativeButton("取消", null).setPositiveButton("永久删除") { _, _ -> onDelete(existing.id) }.show()
                        }, color = EntryDanger, enabled = !saving)
                    }
                } else if (existing.type.childType != null) {
                    val children = existing.directChildren(entries)
                    val pending = children.count { !it.isArchived && !it.achieved(PlannerDay.current()) }
                    EntryText(existing.groupStatus(entries, PlannerDay.current()), 15, EntryAccent)
                    GroupOverview(existing,entries)
                    EntryButton("完成${existing.type.label}", {
                        AlertDialog.Builder(context).setTitle("确认完成「${existing.title}」？")
                            .setMessage(if(heart) "保存本次修改和每日记录，完成并归档整个项目。" else "按已保存的内容归档，同时归档已完成的下属任务。")
                            .setNegativeButton("取消", null).setPositiveButton("完成并归档") { _, _ -> if(heart) submit(false,finish=true) else onFinishGroup(existing) }.show()
                    }, enabled = !saving && pending == 0 && type==existing.type)
                    if (pending > 0) EntryText("还有 $pending 个下属条目未完成", 13, EntryMuted)
                }
            }
            EntryTextInput("名称", title, {
                title = it
                missingTitle = false
            })
            if (inLibrary) EntryTextInput("介绍", description, { description = it }, multiline = true)
            if (inLibrary) Markdown(description)
            if (existing==null && parent==null && !newIdea && scheduleDate==null && title.isNotBlank()) {
                val parsed=parseCapture(title,LocalDate.now())
                if(parsed.title!=title || parsed.time!=null) EntryButton("识别 · ${parsed.date ?: parsed.time?.ideaTime().orEmpty()} ${parsed.title}",{
                    val ddl="截止" in title
                    title=parsed.title
                    if(type==EntryType.TASK) type=parsed.kind
                    values=HashMap(values).apply{
                        if(ddl) put(EntryField.DEADLINE.name,(parsed.time ?: (parsed.date ?: LocalDate.now()).atMinute(1439)).toString())
                        else parsed.date?.let { put(EntryField.PLAN_DATE.name,it.toString()) }
                    }
                    if(!ddl && parsed.time!=null) scheduleJson=(slots.filterNot { it.empty }+ScheduleSlot(start=parsed.time)).encodeSchedule()
                })
            }
            val owner = if(type==EntryType.TASK) entries.firstOrNull { it.id.toString()==existing?.properties?.get(EntryField.PROJECT) } else null
            if (owner!=null) {
                EntryText("所属${owner.type.label} · ${owner.title}", color=EntryAccent)
            } else if (parent != null) {
                EntryText("所属${parent.type.label} · ${parent.title}", color = EntryAccent)
            } else if (!converting && !newIdea && !(inLibrary && existing?.type == EntryType.IDEA)) {
                EntryChoiceInput(
                    label = "分类",
                    value = type.name,
                    choices = EntryType.entries.filterNot { inLibrary && it == EntryType.IDEA }
                        .map { FieldChoice(it.name, it.label) },
                    onChange = { type = EntryType.valueOf(it) },
                    optional = false,
                )
            }
            if (existing != null) {
                EntryLinks(existing, entries)
                if (inLibrary && !existing.isArchived && existing.type==type && (type.childType!=null || type==EntryType.TASK)) {
                    if (type==EntryType.GOAL) ProjectSequence(existing.directChildren(entries).filter { it.type==EntryType.PROJECT },values[EntryField.SEQUENCE.name].orEmpty()) {
                        values=HashMap(values).apply { put(EntryField.SEQUENCE.name,it) }
                    }
                }
            }
            if(EntryField.DEADLINE in fields) {
                EntryPropertyInput(EntryField.DEADLINE,values[EntryField.DEADLINE.name].orEmpty(),entries,options) { value ->
                    values=HashMap(values).apply { put(EntryField.DEADLINE.name,value) }
                }
            }
            if (scheduleFirst) {
                ScheduleEditor(slots,savedSlots,drafts,inputDate,editTime,changeSlots)
            }
            if (type.hasProgress && !heart && inLibrary) {
                EntryTextInput(if(type==EntryType.PROJECT) "子任务数（可为 0）" else "子任务数", countText, { countText = it }, numeric = true)
                if(type==EntryType.PROJECT || type==EntryType.TASK)
                    EntryText("子任务可继续拆分。部署后会单独显示在视图的任务区。",13,EntryMuted)
                val today = PlannerDay.current()
                val preview = progress.forDay(today, daily).copy(count = previewCount)
                val openPart: ((Int)->Unit)? = if(type in listOf(EntryType.PROJECT,EntryType.TASK) && existing?.isArchived!=true)
                    { index -> submit(false,openIndex=index) } else null
                if(previewCount>0) ProgressEditor(preview, type==EntryType.TASK, type==EntryType.PROJECT, openPart, { progressJson = it.encode() }) { index, value ->
                    progressJson = preview.change(index, value, today).encode()
                }
            }
            val updateFields: (Map<String, String>) -> Unit = { changes ->
                values = HashMap(values).apply {
                    putAll(changes)
                    if (type==EntryType.PROJECT) {
                        val goal=entries.find { it.id.toString()==get(EntryField.GOAL.name) && it.type==EntryType.GOAL }
                        if (EntryField.GOAL.name in changes && goal!=null) {
                            put(EntryField.AREA.name,goal.properties[EntryField.AREA].orEmpty())
                            put(EntryField.AREA_MODE.name,"inherit")
                        } else if (EntryField.AREA.name in changes && goal!=null) put(EntryField.AREA_MODE.name,"manual")
                    }
                }
            }
            val parentChoices = remember(entries, existing, type) {
                if (existing == null || type.childType == null) entries
                else {
                    val blocked = existing.descendants(entries).mapTo(hashSetOf(existing.id)) { it.id }
                    entries.filterNot { it.id in blocked }
                }
            }
            EditorFields(if (fullEdit) visibleFields else basicFields, values, parentChoices, options, updateFields)
            if(weighted) EntryTextInput("项目内权重（默认 1）",values[EntryField.WEIGHT.name].orEmpty(),
                { updateFields(mapOf(EntryField.WEIGHT.name to it)) })
            if (type == EntryType.PROJECT) {
                val goal=entries.find { it.id.toString()==values[EntryField.GOAL.name] && it.type==EntryType.GOAL }
                if(goal!=null) {
                    if(values[EntryField.AREA_MODE.name]=="inherit") EntryText("所属领域跟随「${goal.title}」，可手动修改",13,EntryAccent)
                    else EntryButton("恢复跟随目标领域",{updateFields(mapOf(EntryField.GOAL.name to goal.id.toString()))})
                }
            }
            if (EntryField.COURSE in fields) {
                val courses=timetable?.courses.orEmpty()
                val ref=values[EntryField.COURSE.name].orEmpty()
                EntryChoiceInput(if(type==EntryType.TASK) "所属课程（可选）" else "关联课程",courses.find { it.owns(ref) }?.id ?: ref,courses.map {
                    FieldChoice(it.id,"${it.name} · ${dev.local.taskplanner.course.weekdays[it.weekday-1]} ${it.start}")
                }, { updateFields(mapOf(EntryField.COURSE.name to it)) },
                    fallbackLabel=if(ref.isBlank()) null else "原课程已移除",emptyLabel="请先在课表添加课程")
            }
            if (daily && existing?.isArchived != true)
                RoutinePanel(values.mapKeys { EntryField.valueOf(it.key) }) { field, value ->
                    updateFields(mapOf(field.name to value))
                }
            if (fullEdit) {
                if (type.hasSchedule && !scheduleFirst) ScheduleEditor(slots,savedSlots,drafts,inputDate,editTime,changeSlots)
            } else if (!inLibrary || advancedFields.isNotEmpty() || type.hasSchedule) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                        focus.clearFocus()
                        advancedExpanded = !advancedExpanded
                    },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EntryText("高级选项", size = 14, color = EntryAccent, bold = true)
                    EntryText(if (advancedExpanded) "▴" else "▾", color = EntryAccent)
                }
                AnimatedVisibility(visible = advancedExpanded,
                    enter=androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(duration(210))),
                    exit=androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(duration(180)))) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (!inLibrary) {
                            EntryTextInput("介绍", description, { description = it }, multiline = true)
                            if (type.hasProgress && !heart) EntryTextInput("子任务数", countText, { countText = it }, numeric = true)
                        }
                        if (type.hasSchedule && !scheduleFirst) ScheduleEditor(slots,savedSlots,drafts,inputDate,editTime,changeSlots)
                        EditorFields(advancedFields, values, parentChoices, options, updateFields)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
        val message = if (missingTitle) "请填写名称。" else formError ?: error
        if (type.hasSchedule) {
            val overlap=remember(slots,entries,timetable){
                slots.flatMap { s->
                    if(s.start==null || s.end==null || s.start>=s.end) emptyList() else {
                        val rows=scheduleFor(s.start.localDate(),entries.filterNot { it.id==existing?.id },timetable)
                        rows.filter { r->r.start<r.end && r.start<s.end && r.end>s.start }.map { it.title } +
                        slots.filter { it.id!=s.id && it.start!=null && it.end!=null && it.start<s.end && it.end>s.start }.map { "其他时段" }
                    }
                }.distinct()
            }
            if(overlap.isNotEmpty()) EntryText("可保留重叠 · "+overlap.take(2).joinToString("、"),13,Amber,modifier=Modifier.padding(horizontal=15.dp))
        }
        if (message != null) {
            EntryText(message, color = EntryDanger, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
        }
        if(existing!=null && inLibrary && !existing.isArchived &&
            (existing.type in listOf(EntryType.TASK,EntryType.ROUTINE) || existing.type.childType!=null)) {
            val returnAt=values[EntryField.RETURN_AT.name].orEmpty()
            if(existing.type==type && returnAt.isNotEmpty()) {
                EntryText("暂回至 "+returnAt.toLongOrNull()?.ideaTime().orEmpty()+" · 保存后生效",13,EntryAccent,
                    modifier=Modifier.padding(horizontal=16.dp))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=4.dp),
                horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                if(existing.type==type && (type.childType!=null || type==EntryType.TASK)) {
                    TemporaryReturn(returnAt,Modifier.weight(1.25f),!saving) { time ->
                        values=HashMap(values).apply { put(EntryField.RETURN_AT.name,time) }
                    }
                }
                if (existing.type in listOf(EntryType.TASK, EntryType.PROJECT)) {
                    EntryButton("退回候选", {
                        AlertDialog.Builder(context).setTitle("退回候选？")
                            .setMessage("将已保存的「${existing.title}」移入归档，并在想法库生成候选。")
                            .setNegativeButton("取消", null).setPositiveButton("退回候选") { _, _ -> onReturn(existing) }.show()
                    }, Modifier.weight(1f),compact=true, enabled = !saving)
                }
                if (existing.type == EntryType.TASK) EntryButton("取消计划", {
                    AlertDialog.Builder(context).setTitle("取消计划？")
                        .setMessage("将已保存的任务「${existing.title}」标为失败并连同所有下级任务一起归档，保留任务内容和进度。")
                        .setNegativeButton("保留任务", null)
                        .setPositiveButton("确认归档") { _, _ -> onCancelTask(existing.id) }.show()
                }, Modifier.weight(1f), compact=true, enabled = !saving)
                EntryButton("直接删除", {
                    val label = existing.type.label
                    val impact = when (existing.type) {
                        EntryType.GOAL -> "直属子目标和项目将解除与此目标的关联。"
                        EntryType.PROJECT -> "直属子项目和任务将解除与此项目的关联，关联日程保留。"
                        EntryType.TASK -> "任务自身的日程将删除，直属子任务将移至任务库独立保留。"
                        else -> "该条目的日程也会删除。"
                    }
                    AlertDialog.Builder(context).setTitle("永久删除$label？")
                        .setMessage("将永久删除「${existing.title}」，不会归档，无法恢复。\n\n$impact")
                        .setNegativeButton("保留$label", null)
                        .setPositiveButton("确认删除") { _, _ -> onDelete(existing.id) }.show()
                }, Modifier.weight(1f), compact=true, enabled = !saving, color = EntryDanger)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (converting || newIdea || parent != null) {
                EntryButton(if (converting) "确认转化" else "保存", { submit(false) }, Modifier.weight(1f),
                    filled = true, enabled = !saving)
            } else if (inLibrary) {
                EntryButton("保存", { submit(inInbox = false) }, Modifier.weight(1f), filled = true, enabled = !saving)
            } else {
                EntryButton("收集", { submit(inInbox = true) }, Modifier.weight(1f), enabled = !saving)
                EntryButton("完成", { submit(inInbox = false) }, Modifier.weight(1f), filled = true, enabled = !saving)
            }
        }
    }
}

@Composable
private fun EditorFields(
    fields: List<EntryField>,
    values: Map<String, String>,
    entries: List<PlannerEntry>,
    options: List<ManagedOption>,
    onChange: (Map<String, String>) -> Unit,
) {
    for (field in fields) {
        val value = values[field.name].orEmpty()
        if (field == EntryField.IMPORTANCE) {
            ImportancePicker(value, values[EntryField.URGENCY.name].orEmpty()) { importance, urgency ->
                onChange(mapOf(field.name to importance, EntryField.URGENCY.name to urgency))
            }
        } else {
            EntryPropertyInput(field, value, entries, options) { next -> onChange(mapOf(field.name to next)) }
        }
    }
}

@Composable
private fun EntryPropertyInput(
    field: EntryField,
    value: String,
    entries: List<PlannerEntry>,
    options: List<ManagedOption>,
    onChange: (String) -> Unit,
) {
    when (field.kind) {
        FieldKind.TEXT -> if (field == EntryField.REPEAT_RULE) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RuleInput(value, onChange)
            }
        } else if (field == EntryField.BEGIN) DateOnly(field.label,value,change=onChange)
        else if (field == EntryField.ROUTINE_ALERT) ClockInput(field.label,value,change=onChange)
        else if (field == EntryField.PLAN_DATE) DateOnly(field.label, value, "今天做", onChange)
        else EntryTextInput(field.label, value, onChange)
        FieldKind.NOTES -> {
            EntryTextInput(if(field==EntryField.MILESTONES) "里程碑 · 每行一个" else field.label,value,onChange,multiline=true)
            if(field==EntryField.MILESTONES) Milestones(value,onChange)
            if(field==EntryField.REFERENCES) ReferenceTools(value,onChange)
        }
        FieldKind.DATE_TIME -> EntryDateInput(field.label, value, onChange, showTodayShortcut = field == EntryField.DEADLINE,
            allowDateOnly = field == EntryField.EARLIEST_START)
        FieldKind.CHOICE -> {
            val kind = field.managed
            val choices = if (kind == null) field.choices else options.filter { it.kind == kind && it.active }
                .map { FieldChoice(it.id, it.label) }
            val oldLabel = options.firstOrNull { it.kind == kind && it.id == value && !it.active }?.label
                ?.let { "$it（已停用）" }
            EntryChoiceInput(
                field.label, value, choices, onChange,
                optional = field != EntryField.COMMITMENT,
                fallbackLabel = oldLabel,
                emptyLabel = "请在「我的」中添加选项",
            )
        }
        FieldKind.GOAL, FieldKind.PROJECT -> {
            val relatedType = if (field.kind == FieldKind.GOAL) EntryType.GOAL else EntryType.PROJECT
            val choices = entries.available().filter { !it.inInbox && !it.isArchived && it.type == relatedType }
                .map { FieldChoice(it.id.toString(), it.title) }
            val oldParent = entries.firstOrNull { it.id.toString() == value && it.type == relatedType }
            val unavailable = when {
                value.isBlank() -> null
                oldParent?.isArchived == true -> "${oldParent.title}（已归档）"
                else -> "原关联已失效"
            }
            EntryChoiceInput(field.label, value, choices, onChange, fallbackLabel = unavailable)
        }
    }
}
