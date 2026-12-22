package dev.local.taskplanner.entry

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.navigation.AppDestination
import dev.local.taskplanner.navigation.PlannerState

private const val ChildPreviewLimit = 3

@Composable
internal fun ViewAddButton(modifier: Modifier = Modifier, onAdd: () -> Unit) {
    Box(
        modifier.size(56.dp).semantics { contentDescription = "添加条目" }.pressable(onClick=onAdd)
            .shadow(8.dp,CircleShape,ambientColor=EntryAccent,spotColor=EntryAccent)
            .background(sheen(EntryAccent),CircleShape).border(1.dp,Color.White.copy(alpha=.4f),CircleShape),
        contentAlignment = Alignment.Center,
    ) { Glyph(Mark.Plus, 32.dp, OnAccent) }
}

@Composable
internal fun LibraryList(entries: List<PlannerEntry>, planner: PlannerState) {
    val hierarchy = remember(entries) { LibraryHierarchy(entries) }
    val tab = planner.destination
    val parent = hierarchy.group(planner.libraryParentId, tab)
    val child = if(parent?.type==EntryType.TASK) EntryType.TASK else parent?.type?.childType
    val rows = if (parent == null) hierarchy.roots(tab) else hierarchy.childrenOf(parent)
    val back: (() -> Unit)? = parent?.let { current -> { planner.showChildren(hierarchy.parentOf(current)) } }
    if (back != null) BackHandler(onBack = back)
    key(parent?.id) {
        EntryList(
            title = if (child == null) stringResource(tab.titleRes) else when(parent?.type) { EntryType.GOAL -> "子目标与项目" ; EntryType.PROJECT -> "子项目与任务" ; else -> "子任务" },
            entries = rows,
            parent = parent,
            onBack = back,
            onAdd = if (parent?.type==EntryType.TASK) null else ({ if (parent != null) planner.addChild(parent)
                else planner.addRoot(EntryType.entries.first { it.destination == tab }) }),
            onMove = { item, target -> planner.moveItems(listOf(item), target) },
            emptyMessage = when {
                parent?.type==EntryType.PROJECT -> "暂无子项目或子任务"
                child != null -> "暂无下属${child.label}"
                tab == AppDestination.Tasks -> "暂无独立任务，下属任务可在所属项目中查看。"
                tab == AppDestination.Projects -> "暂无独立项目，下属项目可在所属目标中查看。"
                else -> "暂无条目"
            },
            hierarchy = hierarchy,
            planner = planner,
            onOpen = { entry ->
                if (entry.type==EntryType.GOAL || hierarchy.childrenOf(entry).isNotEmpty()) planner.showChildren(entry)
                else planner.openLibraryEditor(entry)
            },
            onEdit = planner::openLibraryEditor,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EntryList(
    title: String,
    entries: List<PlannerEntry>,
    onAdd: (() -> Unit)? = null,
    onOpen: ((PlannerEntry) -> Unit)? = null,
    onEdit: ((PlannerEntry) -> Unit)? = null,
    parent: PlannerEntry? = null,
    onBack: (() -> Unit)? = null,
    emptyMessage: String = "暂无条目",
    hierarchy: LibraryHierarchy? = null,
    onMove: ((PlannerEntry, PlannerEntry?) -> Unit)? = null,
    planner: PlannerState? = null,
) {
    var batch by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<java.util.UUID>()) }
    val grid = rememberLazyGridState()
    fun exit() { batch = false; selected = emptySet() }
    BackHandler(enabled = batch) { exit() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val layout = LocalPlannerLayout.current
    val count = if (parent == null) "共 ${entries.size} 条" else "${parent.type.label} · ${parent.title}"
    Column(Modifier.fillMaxSize()) {
        MorningHeader(title, if (batch) "选中 ${selected.size} 条" else count, onBack) {
            if (planner != null && entries.isNotEmpty()) EntryButton(if (batch) "退出" else "多选",
                { if (batch) exit() else batch = true })
            if (onAdd != null && !batch) EntryButton(if(parent?.type==EntryType.PROJECT) "添加子项目" else "添加" + (parent?.type?.childType?.label ?: "条目"), onAdd, filled = true)
        }
        if (planner != null && batch) Actions(planner, entries, selected, { selected = it }, ::exit)
        if (planner!=null && !batch && parent!=null) {
            if (parent.type!=EntryType.TASK) GroupSummary(parent,planner)
            if (parent.type!=EntryType.GOAL) EntryButton("编辑${parent.type.label}与子任务", { planner.openLibraryEditor(parent) })
        }
        if (planner?.error != null) EntryText(planner.error.orEmpty(),13,EntryDanger)
        if (entries.isEmpty()) {
            if(look.art && !layout.short && !layout.tablet && parent==null) {
                Column(Modifier.fillMaxWidth().padding(top=24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Vignette(sectionWash(title),Modifier.size(176.dp,88.dp))
                    EntryText(emptyMessage,14,EntryMuted,modifier=Modifier.padding(16.dp))
                }
            } else EmptyMessage(emptyMessage)
        } else {
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Fixed(layout.gridColumns),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = layout.gutter, end = layout.gutter, bottom = 20.dp, top = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(layout.gap),
                verticalArrangement = Arrangement.spacedBy(layout.gap),
            ) {
                items(entries, key = { it.id.toString() }) { entry ->
                    val click = when {
                        batch -> Modifier.clickable { selected = if (entry.id in selected) selected - entry.id else selected + entry.id }
                        onEdit != null -> Modifier.combinedClickable(
                            onClick = { (onOpen ?: onEdit)(entry) },
                            onLongClickLabel = "编辑条目", onLongClick = { onEdit(entry) },
                        )
                        onOpen != null -> Modifier.clickable(role = Role.Button) { onOpen(entry) }
                        else -> Modifier
                    }
                    val children = hierarchy?.childrenOf(entry).orEmpty()
                    val child = entry.type.childType.takeIf { hierarchy != null }
                    val preview = children.take(ChildPreviewLimit)
                    val tint = entry.tone.ink
                    val hasGrip = !batch && planner != null && entries.size > 1
                    Column(Modifier.fillMaxWidth().paperCard(tint).then(if (hasGrip) Modifier else click).padding(horizontal = 15.dp)) {
                        Row(Modifier.fillMaxWidth().padding(vertical = if(look.compact) 7.dp else 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (batch) EntryText(if (entry.id in selected) "☑" else "☐",22,EntryAccent)
                            else if (planner != null && entries.size > 1) SortGrip(entry,grid,entries,planner)
                            else IconTile(if (entry.isArchived) Mark.Archive else entry.type.mark, tint)
                            Column(Modifier.weight(1f).then(if (hasGrip) click else Modifier).heightIn(min = 44.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                                EntryText(entry.title, size = if (child != null) 18 else 16, bold = true)
                                entry.properties[EntryField.COURSE]?.let { ref ->
                                    planner?.timetable?.courses?.find { it.owns(ref) }?.let { course ->
                                        EntryText("课程 · ${course.name}",13,Sky)
                                    }
                                }
                                when {
                                    child != null -> {
                                        val descendants = hierarchy!!.index.children(entry)
                                        val day = planner?.day ?: PlannerDay.current()
                                        EntryText(entry.statusFromChildren(descendants,day), 14, EntryMuted)
                                        GroupBar(entry.percentFromChildren(descendants,day),tint)
                                    }
                                    entry.inInbox -> EntryText(entry.type.label, 13, tint)
                                    entry.isArchived -> EntryText(listOfNotNull(entry.properties[EntryField.ARCHIVE_REASON],
                                        entry.properties[EntryField.ARCHIVED_AT]?.toLongOrNull()?.ideaTime()).joinToString(" · "), 13, EntryMuted)
                                    entry.type == EntryType.ROUTINE -> entry.properties[EntryField.REPEAT_RULE]?.let {
                                        val routine = Routine(entry.properties)
                                        EntryText("$it · " + if (routine.paused) "已暂停" else if(routine.interest) "兴趣 · 自由打卡" else "连续 ${routine.streak(java.time.LocalDate.now())} 天", 13, Sky)
                                    }
                                }
                                if (!entry.inInbox && !entry.isArchived) {
                                    val priority = entry.properties[EntryField.PRIORITY]
                                    val important = entry.properties[EntryField.IMPORTANCE] == "高"
                                    val urgent = entry.properties[EntryField.URGENCY] == "高"
                                    val due = entry.properties[EntryField.DEADLINE]?.toLongOrNull()
                                    val detail = listOfNotNull(priority, if (important) "重要" else null,
                                        if (urgent) "紧急" else null, due?.let { "${it.ideaTime()} 截止" })
                                    if (detail.isNotEmpty()) EntryText(detail.joinToString("  ·  "), 13,
                                        if (urgent || (due != null && due < System.currentTimeMillis())) EntryDanger else EntryMuted)
                                }
                                if (!entry.inInbox && entry.description.isNotBlank()) EntryText(entry.description, 14, EntryMuted)
                            }
                            if (!batch && onMove != null && hierarchy != null && entry.type == EntryType.PROJECT) {
                                EntryButton("移动", {
                                    val targets = hierarchy.all.filter { !it.inInbox && !it.isArchived && it.type.childType == entry.type }
                                    val names = listOf("移出上级，独立显示") + targets.map { p ->
                                        listOfNotNull(hierarchy.parentOf(p)?.title, p.title).joinToString(" / ")
                                    }
                                    android.app.AlertDialog.Builder(context).setTitle("移动「${entry.title}」")
                                        .setItems(names.toTypedArray()) { _, i -> onMove(entry, targets.getOrNull(i-1)) }
                                        .setNegativeButton("取消", null).show()
                                })
                            } else if (children.size > ChildPreviewLimit) EntryText("查看全部", 13, EntryAccent, bold = true,
                                modifier = if (hasGrip) click else Modifier)
                            Box(if (hasGrip) click else Modifier) { Glyph(Mark.Next, 18.dp, EntryMuted) }
                        }
                        if (!batch && hierarchy!=null && planner!=null && entry.type==EntryType.PROJECT) {
                            EntryButton(if(entry.boardHidden) "在视图显示" else "在视图隐藏", {
                                val fields=if(entry.boardHidden) entry.properties-EntryField.HIDE_BOARD
                                    else entry.properties+(EntryField.HIDE_BOARD to "是")
                                planner.batch(listOf(entry.copy(properties=fields)))
                            },enabled=!planner.busy,compact=true)
                        }
                        if (!batch && onOpen != null && onEdit != null) for (item in preview) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(
                                onClick = { onOpen(item) }, onLongClickLabel = "编辑${item.type.label}", onLongClick = { onEdit(item) },
                            ).padding(start = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                                Glyph(item.type.mark, 19.dp,item.tone.ink)
                                EntryText(item.title, 15, modifier = Modifier.weight(1f))
                                if (item.type == EntryType.TASK) {
                                    val progress = remember(item) { EntryProgress.decode(item.properties[EntryField.SUBTASK_PROGRESS]) }
                                    val done = progress.marked.values.count { it.status == SubtaskStatus.DONE }
                                    EntryText("$done/${progress.count}", 13, if (done == progress.count) EntryAccent else EntryMuted)
                                }
                                Glyph(Mark.Next, 16.dp, EntryMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}
