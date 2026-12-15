package dev.local.taskplanner.entry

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
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.navigation.PlannerState
import java.util.Calendar

@Composable
internal fun IdeaDecision(idea: PlannerEntry, planner: PlannerState) {
    val context = LocalContext.current
    val fields = idea.properties
    val enabled = !planner.busy
    var planning by rememberSaveable { mutableStateOf(false) }
    fun close() { planner.decisionId = null }
    BackHandler { if (enabled) close() }
    if (planning) {
        PlanDialog(idea, { planning = false }) { time ->
            planning = false
            planner.changeIdea(idea.moveTo(IdeaStage.PLAN, time))
        }
    }
    Column(Modifier.fillMaxSize().background(CardPaper).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            EntryButton("返回", ::close, enabled = enabled)
            EntryText("构想决策", size = 20, bold = true)
            EntryButton("编辑", { planner.openLibraryEditor(idea) }, enabled = enabled)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EntryText(idea.title, size = 22, bold = true)
            val area = planner.options.firstOrNull { it.id == fields[AREA] }?.label
            val willingness = fields[WILLINGNESS]?.let { "执行意愿$it" }
            EntryText(listOfNotNull(idea.stage.label, area, willingness).joinToString(" · "), color = EntryMuted)
            if (idea.stage == IdeaStage.PLAN) EntryText("${idea.planTime?.ideaTime()} 回到候选", color = EntryAccent)
            if (idea.returned) {
                EntryText("计划到期 · 已回到候选", color = EntryDanger, bold = true)
                EntryButton("知道了，保留候选", { planner.changeIdea(idea.moveTo(IdeaStage.CANDIDATE)) }, enabled = enabled)
            }
            if (idea.description.isNotBlank()) EntryText(idea.description)
            EntryLinks(idea, planner.entries.orEmpty())
            for (field in listOf(IDEA_REASON, VALUE, COST, FEASIBILITY, START_CONDITION)) {
                fields[field]?.let {
                    EntryText(field.label, 14, bold = true, color = EntryMuted)
                    EntryText(it)
                }
            }
            if (fields.containsKey(START_CONDITION)) {
                val ready = fields[READY] == "是"
                EntryButton(if (ready) "✓ 启动条件已满足" else "标记启动条件已满足", {
                    val updated = fields + (READY to if (ready) "否" else "是")
                    planner.changeIdea(idea.copy(properties = updated), close = false)
                }, enabled = enabled)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val next = if (idea.stage == IdeaStage.CANDIDATE) IdeaStage.IDEA else IdeaStage.CANDIDATE
                EntryButton("转为${next.label}", { planner.changeIdea(idea.moveTo(next)) },
                    Modifier.weight(1f), enabled = enabled)
                EntryButton(if (idea.stage == IdeaStage.PLAN) "调整计划" else "设为计划",
                    { planning = true }, Modifier.weight(1f), enabled = enabled)
            }
            if (idea.stage == IdeaStage.PLAN) {
                EntryButton("退回想法", { planner.changeIdea(idea.moveTo(IdeaStage.IDEA)) },
                    Modifier.fillMaxWidth(), enabled = enabled)
            }
            EntryButton("取消并归档", {
                AlertDialog.Builder(context).setTitle("取消并归档？").setMessage(idea.title)
                    .setNegativeButton("返回", null)
                    .setPositiveButton("确认归档") { _, _ -> planner.changeIdea(idea.archiveAs("已取消")) }.show()
            }, Modifier.fillMaxWidth(), color = EntryDanger, enabled = enabled)
        }
        planner.error?.let { EntryText(it, color = EntryDanger) }
        EntryButton("直接转化", {
            val targets = listOf(EntryType.GOAL, EntryType.PROJECT, EntryType.TASK, EntryType.ROUTINE, EntryType.EVENT)
            AlertDialog.Builder(context).setTitle("转化为")
                .setItems(targets.map { it.label }.toTypedArray()) { _, index -> planner.convert(idea, targets[index]) }
                .setNegativeButton("取消", null).show()
        }, Modifier.fillMaxWidth().padding(vertical = 12.dp), filled = true, enabled = enabled)
    }
}

@Composable
private fun PlanDialog(idea: PlannerEntry, close: () -> Unit, confirm: (Long) -> Unit) {
    var value by rememberSaveable { mutableStateOf(idea.planTime?.toString().orEmpty()) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().background(CardPaper).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EntryText("计划到时回到候选并提醒", size = 18, bold = true)
            EntryDateInput("计划提醒时间", value, { value = it })
            val shortcuts = listOf("明天" to 1, "一周后" to 7, "两周后" to 14, "一个月后" to 1, "三个月后" to 3)
            for (pair in shortcuts.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, amount) in pair) {
                        EntryButton(label, {
                            val date = Calendar.getInstance().apply {
                                add(if ("月" in label) Calendar.MONTH else Calendar.DATE, amount)
                                set(Calendar.SECOND, 0)
                                set(Calendar.MILLISECOND, 0)
                            }
                            value = date.timeInMillis.toString()
                            invalid = false
                        }, Modifier.weight(1f))
                    }
                }
            }
            if (invalid) EntryText("请选择未来的时间", color = EntryDanger)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EntryButton("取消", close, Modifier.weight(1f))
                EntryButton("确定", {
                    val time = value.toLongOrNull()
                    if (time == null || time <= System.currentTimeMillis()) invalid = true else confirm(time)
                }, Modifier.weight(1f), filled = true)
            }
        }
    }
}
