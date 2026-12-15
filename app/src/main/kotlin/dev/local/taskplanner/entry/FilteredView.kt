package dev.local.taskplanner.entry

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import org.json.JSONObject
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val FilterChoices = EntryFilter.entries.map { FieldChoice(it.name, it.label) }

internal fun PlannerEntry.matchCriteria(query: String, criteria: Map<String,String>, day: PlannerDay,
                                       options: List<ManagedOption>): Boolean {
    val content = listOf(title, description, type.label) + (properties-EntryField.NATURE).map { (field, value) ->
        if (field.managed == null) value else options.firstOrNull { it.id == value }?.label.orEmpty()
    }
    return query.trim().split(Regex("\\s+")).all { word -> content.any { it.contains(word, true) } } &&
        criteria.all { (key, value) -> when (key) {
            "状态" -> when (value) {
                "待完成" -> !isArchived && !inInbox && type.hasProgress && hasUnfinishedWork(day)
                "已完成" -> success || !isArchived && type.hasProgress && progress(day).finished
                "等待" -> type.hasProgress && isWaiting(day)
                "归档" -> isArchived
                else -> inInbox
            }
            "分类" -> type.name == value
            "轻量" -> properties[EntryField.ENERGY] in setOf("极低","低")
            else -> properties[EntryField.valueOf(key)] == value
        } }
}

@Composable
internal fun FilteredView(
    planner:dev.local.taskplanner.navigation.PlannerState,
    entries: List<PlannerEntry>,
    options: List<ManagedOption>,
    onOpen: (PlannerEntry) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf(EntryFilter.ALL_TASKS) }
    var query by rememberSaveable { mutableStateOf("") }
    var extra by rememberSaveable { mutableStateOf<Map<String,String>>(emptyMap()) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var optionId by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    val table=planner.timetable
    val saved=table?.extras.orEmpty().filterKeys { it.startsWith("filter/") }
    val spec=filterSpec(filter,query,optionId,extra)
    val courseResults=remember(table,filter,query,extra,planner.day){
        if(table==null || filter!=EntryFilter.GLOBAL || query.isBlank() || extra.keys.any { !it.startsWith("_") }) emptyList()
        else (table.courses.map { it.name+" · "+it.location+" "+it.details+" "+it.resources } +
            table.assignmentsOn(planner.day.start.localDate()).map { it.date.toString()+" · "+it.title+" "+dev.local.taskplanner.course.WorkState.decode(table.work[it.key]).title })
            .filter { line->query.trim().split(' ').all { line.contains(it,true) } }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    val matches = remember(entries, options, spec, now) {
        filterEntries(entries,options,now,spec)
    }
    val field = filter.field

    val layout = LocalPlannerLayout.current
    if (expanded) Dialog(onDismissRequest = { expanded = false }) {
        Column(Modifier.background(CardPaper).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            fun update(key:String,value:String) { extra=HashMap(extra).apply { if(value.isEmpty())remove(key) else put(key,value) } }
            val any=extra["_any"]=="1"
            EntryButton(if(any)"满足任一条件" else "满足全部条件",{update("_any",if(any) "" else "1")})
            EntryChoiceInput("排序",extra["_order"].orEmpty(),listOf("名称","截止","优先级","手动").map { FieldChoice(it,it) },{update("_order",it)})
            @Composable fun criterion(key: String, label: String, choices: List<FieldChoice>) {
                FilterOptions(key,label,choices,extra,::update)
            }
            criterion("分类", "分类", EntryType.entries.map { FieldChoice(it.name,it.label) })
            criterion("状态", "状态", listOf("待完成","已完成","等待","归档","收集箱").map { FieldChoice(it,it) })
            for (f in listOf(EntryField.AREA,EntryField.IMPORTANCE,EntryField.URGENCY,EntryField.ENERGY,EntryField.PRIORITY)) {
                val choices = when {
                    f.managed != null -> options.filter { it.kind == f.managed }.map { FieldChoice(it.id,it.label) }
                    f.choices.isEmpty() -> listOf("高","中","低").map { FieldChoice(it,it) }
                    else -> f.choices
                }
                criterion(f.name, if (f == EntryField.IMPORTANCE) "重要性" else f.label, choices)
            }
            criterion("轻量","低精力范围",listOf(FieldChoice("是","极低或低")))
            EntryTextInput("固定筛选名称",name,{name=it})
            EntryButton("保存并置顶",{planner.extra("filter/"+name.trim(),spec){expanded=false}},enabled=name.isNotBlank()&&!planner.busy)
            if("filter/"+name.trim() in saved) EntryButton("删除已存筛选",{planner.extra("filter/"+name.trim(),null){expanded=false}},color=EntryDanger)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EntryButton("清除组合", { extra = hashMapOf() })
                EntryButton("查看 ${matches.size} 条", { expanded = false }, filled = true)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (!layout.short) MorningHeader("筛选视图", "${filter.label} · ${matches.size} 条")
        if(saved.isNotEmpty()) LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
            items(saved.keys.toList()) { k->EntryButton(k.substringAfter('/'),{
                val s=readFilterSpec(saved.getValue(k))
                name=k.substringAfter('/')
                filter=EntryFilter.valueOf(s.getString("filter"))
                query=s.getString("query")
                optionId=s.getString("option")
                val x=s.getJSONObject("extra")
                extra=HashMap(x.keys().asSequence().associateWith { x.getString(it) })
            }) }
        }
        Column(
            Modifier.fillMaxWidth().heightIn(max = if (layout.short) 130.dp else 320.dp).padding(horizontal = layout.gutter, vertical = 8.dp).paperCard().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    EntryTextInput("搜索 · 空格分隔关键词", query, { query = it })
                }
                EntryButton("全局", { filter = EntryFilter.GLOBAL; extra = hashMapOf() })
                EntryButton("组合 ${extra.size}", { expanded = true })
            }
            EntryChoiceInput("筛选条件", filter.name, FilterChoices, { filter = EntryFilter.valueOf(it);optionId="" }, optional = false)
            if (field != null) {
                val choices = remember(field, options, entries) {
                    val usedIds = entries.asSequence().filter { !it.inInbox && !it.isArchived }
                        .mapNotNull { it.properties[field] }.toSet()
                    options.filter { it.kind == field.managed && (it.active || it.id in usedIds) }
                        .map { FieldChoice(it.id, it.label) }
                }
                EntryChoiceInput(
                    field.label, optionId, choices, { optionId = it },
                    optional = false, emptyLabel = "暂无${field.label}选项",
                )
            }
            val summary = when {
                field != null && optionId.isEmpty() -> "请选择${field.label}"
                matches.isEmpty() && filter == EntryFilter.SHORT_TASKS -> "可在任务高级选项勾选「适合碎片时间」"
                matches.isEmpty() -> "暂无符合条件的条目"
                else -> "共 ${matches.size} 条"
            }
            if (courseResults.isEmpty() && (matches.isEmpty() || layout.short)) EntryText(summary, size = 14, color = EntryMuted)
        }

        key(filter, optionId) {
            LazyVerticalGrid(GridCells.Fixed(layout.gridColumns), Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = layout.gutter, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(layout.gap), verticalArrangement = Arrangement.spacedBy(layout.gap)) {
                items(courseResults) { EntryText(it,14,EntryAccent,modifier=Modifier.paperCard().padding(14.dp)) }
                items(matches, key = { it.id.toString() }) { entry ->
                    Row(
                        Modifier.fillMaxWidth().paperCard(entry.tone.ink).clickable(role = Role.Button) { onOpen(entry) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconTile(entry.type.mark,entry.tone.ink)
                        Column(Modifier.weight(1f)) {
                            EntryText(entry.title, bold = true)
                            EntryText(entry.type.label + when {
                                entry.inInbox -> " · 收集箱"
                                entry.isArchived -> " · 已归档"
                                else -> ""
                            }, size = 14, color = EntryMuted)
                        }
                        Glyph(Mark.Next, 18.dp, EntryMuted)
                    }
                }
            }
        }
    }
}
