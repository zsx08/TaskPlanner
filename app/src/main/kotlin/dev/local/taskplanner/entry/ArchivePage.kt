package dev.local.taskplanner.entry

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ArchivePage(entries: List<PlannerEntry>, edit: (PlannerEntry) -> Unit) {
    var group by rememberSaveable { mutableStateOf("全部") }
    var query by rememberSaveable { mutableStateOf("") }
    val matches = entries.filter { it.isArchived && (group == "全部" || it.archiveGroup == group) }
        .filter {
            val stamp = it.properties[EntryField.ARCHIVED_AT]?.toLongOrNull()
            listOf(it.title, it.description, it.properties[EntryField.ARCHIVE_REASON].orEmpty(),
                stamp?.ideaTime().orEmpty(), stamp?.localDate().toString()).any { s -> s.contains(query.trim(), true) }
        }.sortedByDescending { it.properties[EntryField.ARCHIVED_AT]?.toLongOrNull() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) {
                EntryChoiceInput("归档原因", group, listOf("全部","完成","部分完成","失败","放弃","转化","其他").map { FieldChoice(it,it) },
                    { group = it }, optional = false)
            }
            Box(Modifier.weight(1.5f)) { EntryTextInput("名称或日期 · 年-月-日", query, { query = it }) }
        }
        Box(Modifier.weight(1f)) { EntryList("归档库", matches, onEdit = edit) }
    }
}
