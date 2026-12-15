package dev.local.taskplanner.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

private val ImportanceLevels = listOf("高", "中", "低")
private val UrgencyLevels = ImportanceLevels.asReversed()

@Composable
internal fun ImportancePicker(importance: String, urgency: String, onChange: (String, String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val display = if (importance.isEmpty() && urgency.isEmpty()) "请选择"
    else "重要性 ${importance.ifEmpty { "未设置" }}，紧急性 ${urgency.ifEmpty { "未设置" }}"
    EntryPicker("重要紧急性", display) { open = true }
    if (!open) return

    val shape = RoundedCornerShape(8.dp)
    Dialog(onDismissRequest = { open = false }) {
        Column(
            Modifier.fillMaxWidth().background(CardPaper, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            EntryText("重要紧急性", size = 20, bold = true)
            EntryText("重要性 ↑　紧急性 →", size = 14, color = EntryMuted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.weight(1f))
                for (level in UrgencyLevels) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { EntryText(level, bold = true) }
                }
            }
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (row in ImportanceLevels) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { EntryText(row, bold = true) }
                        for (column in UrgencyLevels) {
                            val selected = row == importance && column == urgency
                            Box(
                                Modifier.weight(1f).heightIn(min = 48.dp)
                                    .background(if (selected) EntryAccent else CardPaper, shape)
                                    .border(1.dp, EntryLine, shape)
                                    .semantics { contentDescription = "重要性$row，紧急性$column" }
                                    .selectable(selected = selected, role = Role.RadioButton, onClick = {
                                        onChange(row, column)
                                        open = false
                                    }),
                                contentAlignment = Alignment.Center,
                            ) { EntryText(if (selected) "●" else "○", color = if (selected) OnAccent else EntryMuted) }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (importance.isNotEmpty() || urgency.isNotEmpty()) {
                    EntryButton("清除", {
                        onChange("", "")
                        open = false
                    }, Modifier.padding(end = 8.dp))
                }
                EntryButton("关闭", { open = false })
            }
        }
    }
}
