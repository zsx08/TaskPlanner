package dev.local.taskplanner.entry

import android.app.AlertDialog
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.navigation.PlannerState
import java.util.UUID

internal fun PlannerEntry.duplicate(): PlannerEntry {
    val fields = properties.toMutableMap()
    if(type==EntryType.TASK) fields.remove(EntryField.PROJECT)
    for (field in listOf(EntryField.ARCHIVE_REASON, EntryField.ARCHIVED_AT, EntryField.HISTORY_LOG, EntryField.EXECUTION,
        EntryField.ROUTINE_LOG, EntryField.HEART_LOG, EntryField.SOURCE_ID, EntryField.RESULT_ID, EntryField.PLAN_DUE, EntryField.RETURN_AT, EntryField.SEQUENCE, EntryField.ORDER))
        fields.remove(field)
    fields[EntryField.SUBTASK_PROGRESS]?.let { fields[EntryField.SUBTASK_PROGRESS] = EntryProgress.decode(it).reset().encode() }
    fields[EntryField.TIME_BLOCKS]?.let {
        fields[EntryField.TIME_BLOCKS] = readSchedule(it).map { block -> block.copy(id = UUID.randomUUID(),result="",note="") }.encodeSchedule()
    }
    return copy(id = UUID.randomUUID(), title = "$title · 副本", properties = fields)
}

internal fun List<PlannerEntry>.ordered() = sortedBy { it.properties[EntryField.ORDER]?.toIntOrNull() ?: Int.MAX_VALUE }

@Composable
internal fun Actions(planner: PlannerState, list: List<PlannerEntry>, selected: Set<UUID>,
                     choose: (Set<UUID>) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val current = list.filter { it.id in selected }
    val allowed = current.isNotEmpty() && !planner.busy
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EntryButton(if (selected.size == list.size) "清空" else "全选", {
            choose(if (selected.size == list.size) emptySet() else list.map { it.id }.toSet())
        })
        EntryButton("复制", {
            planner.batch(current.flatMap { item ->
                if (item.type==EntryType.TASK || item.type==EntryType.PROJECT)
                    instantiate(captureTemplate(item,planner.entries.orEmpty()),item.title+" · 副本",copyDetails=true)
                else listOf(item.duplicate())
            })
            close()
        }, enabled = allowed)
        if (current.all { it.type==EntryType.PROJECT && !it.inInbox } && current.isNotEmpty()) {
            EntryButton("移动", {
                val targets = planner.entries.orEmpty().filter { !it.isArchived && !it.inInbox && it.type.childType == current.first().type }
                AlertDialog.Builder(context).setTitle("移动 ${current.size} 条")
                    .setItems((listOf("独立显示") + targets.map { it.title }).toTypedArray()) { _, i ->
                        planner.moveItems(current,targets.getOrNull(i-1));close()
                    }.show()
            },enabled = allowed)
        }
        for (field in listOf(EntryField.AREA,EntryField.ENERGY,EntryField.PRIORITY)) {
            if (current.isEmpty() || current.any { field !in it.type.fields() }) continue
            EntryButton(field.label,{
                val choices = listOf(FieldChoice("","取消设置")) + if (field.managed == null) field.choices
                    else planner.options.filter { it.active && it.kind == field.managed }.map { FieldChoice(it.id,it.label) }
                AlertDialog.Builder(context).setTitle("统一修改${field.label}")
                    .setItems(choices.map { it.label }.toTypedArray()) { _, i ->
                        planner.batch(current.map {
                            val fields=if (i==0) it.properties-field else it.properties+(field to choices[i].value)
                            it.copy(properties=if(field==EntryField.AREA && it.type==EntryType.PROJECT && EntryField.GOAL in fields)
                                fields+(EntryField.AREA_MODE to "manual") else fields)
                        })
                        close()
                    }.show()
            },enabled = allowed)
        }
        EntryButton("删除", {
            val deletion = EntryDeletion(planner.entries.orEmpty(), current)
            val message = buildString {
                if (deletion.extraCount > 0) append("除选中条目外，还将删除 ${deletion.extraCount} 条子任务及其日程。\n")
                if (current.any { it.type == EntryType.PROJECT || it.type == EntryType.GOAL })
                    append("删除目标或项目时，未选中的下属条目保留。\n")
                append("此操作无法撤销。\n")
                append(current.take(6).joinToString("\n") { it.title })
            }
            AlertDialog.Builder(context).setTitle("永久删除 ${deletion.rows.size} 条？")
                .setMessage(message)
                .setNegativeButton("取消",null).setPositiveButton("删除") { _,_ ->
                    planner.delete(deletion); close()
                }.show()
        }, color = EntryDanger, enabled = allowed)
    }
}

@Composable
internal fun SortGrip(entry: PlannerEntry, grid: LazyGridState, list: List<PlannerEntry>, planner: PlannerState) {
    var target by remember { mutableIntStateOf(-1) }
    val index = list.indexOf(entry)
    EntryText(if (target < 0) "≡" else "→${target+1}", 20, EntryAccent,true,
        Modifier.width(44.dp).semantics { contentDescription = "长按拖动排序 ${entry.title}" }
            .pointerInput(list,entry) {
                var x = 0f
                var y = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.let {
                            x = it.offset.x + it.size.width / 2f
                            y = it.offset.y + it.size.height / 2f
                            target = index
                        }
                    },
                    onDragEnd = {
                        val to = target
                        target = -1
                        if (to in list.indices && index != to) {
                            val reordered = list.toMutableList()
                            reordered.add(to, reordered.removeAt(index))
                            planner.batch(reordered.mapIndexed { i, row -> row.copy(properties = row.properties +
                                (EntryField.ORDER to i.toString())) })
                        }
                    },
                    onDragCancel = { target = -1 },
                    onDrag = { change, delta ->
                        change.consume()
                        x += delta.x; y += delta.y
                        target = grid.layoutInfo.visibleItemsInfo.minByOrNull {
                            val dx = it.offset.x + it.size.width / 2f - x
                            val dy = it.offset.y + it.size.height / 2f - y
                            dx*dx + dy*dy
                        }?.index ?: index
                    })
            }.padding(horizontal = 7.dp, vertical = 10.dp))
}
