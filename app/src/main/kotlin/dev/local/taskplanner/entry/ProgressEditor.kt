package dev.local.taskplanner.entry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.input.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

@Composable
internal fun ProgressEditor(
    progress: EntryProgress,
    collapseDetails:Boolean,
    project:Boolean,
    openTask: ((Int)->Unit)?,
    reorder: (EntryProgress) -> Unit,
    onChange: (Int, SubtaskProgress) -> Unit,
) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val index = selected.coerceIn(0, progress.count - 1)
    val subtask = progress.marked[index] ?: SubtaskProgress()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(progress.count) { i ->
                val state = progress.marked[i]?.status ?: SubtaskStatus.OPEN
                val suffix = state.symbol.takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()
                EntryButton(progress.marked[i]?.name.orEmpty().ifBlank { "子任务 ${i + 1}" } + suffix, { selected = i }, filled = i == index)
            }
        }
        EntryText("子任务 ${index + 1} · ${subtask.status.label}", size = 14, color = EntryMuted)
        subtask.completedAt?.let { EntryText("完成于 ${it.ideaTime()}",13,EntryAccent) }
        if (openTask != null) {
            if (!project && !progress.split()) {
                EntryButton("拆分为子任务", { onChange(index,subtask.copy(taskId="new")) })
                EntryText("当前方框代表任务本身。拆分后可逐个编辑子任务。",13,EntryMuted)
            } else {
                EntryButton(if(subtask.deployed) "✓ 已部署到任务区 · 点击撤回" else "部署到任务区", {
                    onChange(index,subtask.copy(deployed=!subtask.deployed))
                }, filled=subtask.deployed)
                EntryButton("保存并编辑此子任务", { openTask(index) })
            }
        }
        if ((project || openTask!=null) && subtask.status != SubtaskStatus.STOPPED) {
            val done = subtask.status == SubtaskStatus.DONE
            val allowed = done || progress.prerequisitesDone(index)
            EntryButton(if (done) "撤销完成" else "标记完成", {
                onChange(index, subtask.toggleCompletion(System.currentTimeMillis()))
            }, filled = !done, enabled = allowed)
            if (!allowed) EntryText("请先完成前置子任务", 13, EntryMuted)
        }
        var expanded by rememberSaveable(index) { mutableStateOf(false) }
        if(collapseDetails) EntryButton(if(expanded) "收起名称与备注" else "展开名称与备注",{expanded=!expanded})
        if(!collapseDetails || expanded) {
            EntryTextInput("名称（选填）",subtask.name,{ onChange(index,subtask.copy(name=it)) })
            EntryTextInput("备注",subtask.note,{ onChange(index,subtask.copy(note=it)) })
        }
        if (progress.count > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (by in listOf(-1,1)) EntryButton(if (by < 0) "前移" else "后移", {
                    reorder(progress.swap(index,index+by)); selected = index+by
                },enabled=index+by in 0 until progress.count)
            }
            EntryChoiceInput("前置子任务",subtask.depends?.toString().orEmpty(),
                (0 until minOf(progress.count,1000)).filter { progress.canDepend(index,it) }.map {
                    FieldChoice(it.toString(),"${it+1} · "+progress.marked[it]?.name.orEmpty())
                }, { onChange(index,subtask.copy(depends=it.toIntOrNull())) })
        }
        if (subtask.status == SubtaskStatus.WAITING) {
            EntryTextInput("等待条件", subtask.condition, { onChange(index, subtask.copy(condition = it)) })
            EntryDateInput("到时提醒检查条件",subtask.remind?.toString().orEmpty(),{ onChange(index,subtask.copy(remind=it.toLongOrNull())) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (subtask.status == SubtaskStatus.STOPPED) {
                EntryButton("恢复子任务", { onChange(index, subtask.reset()) })
            } else {
                val waiting = subtask.status == SubtaskStatus.WAITING
                EntryButton(if (waiting) "取消等待" else "设为等待", {
                    onChange(index, subtask.reset().copy(status = if (waiting) SubtaskStatus.OPEN else SubtaskStatus.WAITING))
                })
                EntryButton("停止子任务", { onChange(index, subtask.reset().copy(status = SubtaskStatus.STOPPED)) }, color = EntryDanger)
            }
        }
    }
}

private val scheduleFormat = DateTimeFormatter.ofPattern("uuuuMMddHHmm", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

internal fun scheduleDigits(time: Long?): String = time?.let {
    scheduleFormat.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
}.orEmpty()

internal fun parseScheduleTime(text: String, date: LocalDate?): Long? = runCatching {
    val digits = if (text.length == 4 && date != null) date.format(DateTimeFormatter.BASIC_ISO_DATE) + text else text
    val local = LocalDateTime.parse(digits, scheduleFormat)
    require(local.year in 1..9999)
    val time = local.atZone(ZoneId.systemDefault())
    require(time.toLocalDateTime() == local)
    time.toInstant().toEpochMilli()
}.getOrNull()

@Composable
private fun ScheduleFields(label:String,raw:String,day:LocalDate,change:(String)->Unit) {
    val fields=splitTimeFields(raw)
    val defaults=timeDefaults(day)
    EntryText(label,14,bold=true)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        timeLabels.forEachIndexed { i,unit ->
            var focused by remember { mutableStateOf(false) }
            val shape=RoundedCornerShape(9.dp)
            val style=TextStyle(color=EntryInk,fontSize=16.sp,textAlign=TextAlign.Center)
            Column(Modifier.weight(if(i==0) 1.55f else 1f),horizontalAlignment=Alignment.CenterHorizontally) {
                EntryText(unit,12,EntryMuted,modifier=Modifier.padding(bottom=3.dp))
                BasicTextField(fields[i],{ text ->
                    if(text.length<=defaults[i].length && text.all { it in '0'..'9' }) {
                        val next=fields.toMutableList().apply { set(i,text) }
                        change(if(next.all { it.isEmpty() }) "" else next.joinToString("|"))
                    }
                },Modifier.fillMaxWidth().onFocusChanged { focused=it.isFocused }
                    .semantics { contentDescription="$label $unit，默认 ${defaults[i]}" },
                    textStyle=style,singleLine=true,cursorBrush=SolidColor(EntryAccent),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number,
                        imeAction=if(i==4) ImeAction.Done else ImeAction.Next),
                    decorationBox={ inner ->
                        Box(Modifier.fillMaxWidth().heightIn(min=48.dp).background(Paper,shape)
                            .border(1.dp,if(focused) EntryAccent else EntryLine,shape),contentAlignment=Alignment.Center) {
                            if(fields[i].isEmpty()) EntryText(defaults[i],16,if(darkUI) Color(0xffa5a5a5) else Color(0xff808080))
                            inner()
                        }
                    })
            }
        }
    }
}

private fun parseDraft(text:String,date:LocalDate?):Long? {
    if('|' !in text) return parseScheduleTime(text,date)
    val digits=resolveTimeFields(splitTimeFields(text),timeDefaults(date ?: LocalDate.now())) ?: return null
    return parseScheduleTime(digits,null)
}

internal fun ScheduleSlot.withTimes(drafts: Map<String,String>, date: LocalDate?): ScheduleSlot {
    val a = drafts["$id/start"]
    val b = drafts["$id/end"]
    val from = if (a == null) start else parseDraft(a,date)
    val until = if (b == null) end else parseDraft(b,from?.localDate() ?: date)
    return copy(start=from,end=until)
}

internal fun ScheduleSlot.invalidInput(drafts: Map<String,String>) =
    (start == null && !drafts["$id/start"].isNullOrEmpty()) ||
    (end == null && !drafts["$id/end"].isNullOrEmpty())

@Composable
internal fun ScheduleEditor(slots: List<ScheduleSlot>, saved: Set<UUID>, drafts: Map<String,String>,
    date: LocalDate?, edit: (String,String)->Unit, onChange: (List<ScheduleSlot>) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((index, slot) in slots.withIndex()) {
            androidx.compose.runtime.key(slot.id) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    EntryText("时间段 ${index + 1}", bold = true)
                    EntryButton("移除", { onChange(slots.filterNot { it.id == slot.id }) })
                }
                val startKey = "${slot.id}/start"
                val endKey = "${slot.id}/end"
                val startText = drafts[startKey] ?: scheduleDigits(slot.start)
                val endText = drafts[endKey] ?: scheduleDigits(slot.end)
                val day=date ?: LocalDate.now()
                ScheduleFields("开始时间",startText,day) { edit(startKey,it) }
                ScheduleFields("结束时间（选填）",endText,slot.start?.localDate() ?: day) { edit(endKey,it) }
                if(endText.isNotEmpty()) EntryButton("清除结束时间",{edit(endKey,"")})
                EntryText("空格使用灰色默认值。结束时间整行留空时，仅记录开始时间。",13,EntryMuted)
                if (slot.invalidInput(drafts)) EntryText("年份须为 4 位，请检查日期和时分。",13,EntryDanger)
                else if (slot.start!=null && slot.end!=null && slot.end<=slot.start)
                    EntryText("结束时间须晚于开始时间",13,EntryDanger)
                if (slot.id in saved) EntryChoiceInput("时段结果",slot.result,listOf("完成","中断","跳过").map { FieldChoice(it,it) }, { value ->
                    onChange(slots.map { if (it.id == slot.id) it.copy(result=value) else it })
                })
                if (slot.id in saved && slot.result.isNotBlank()) EntryTextInput("结果或调整原因",slot.note,{ value ->
                    onChange(slots.map { if (it.id == slot.id) it.copy(note=value) else it })
                })
            }
        }
        EntryButton("添加日程时间段", { onChange(slots + ScheduleSlot()) })
    }
}
