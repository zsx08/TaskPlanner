package dev.local.taskplanner.entry

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import dev.local.taskplanner.sync.SyncController
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import dev.local.taskplanner.navigation.PlannerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import dev.local.taskplanner.course.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID

private data class BoardRow(
    val key: String,
    val title: String,
    val entry: PlannerEntry? = null,
    val completed: Boolean = false,
    val time: String? = null,
    val toggle: (() -> Unit)? = null,
    val editWork: (() -> Unit)? = null,
    val percent:Int?=null,
    val current:Boolean=false,
    val deadline:Long?=entry?.properties?.get(EntryField.DEADLINE)?.toLongOrNull(),
    val parts:WorkState?=null,
    val togglePart:((Int)->Unit)?=null,
) {
    constructor(entry: PlannerEntry) : this(entry.id.toString(), entry.title, entry = entry)
}


@Composable
private fun boardTime(active: List<PlannerEntry>): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val starts = remember(active) {
        active.filter { it.type == EntryType.TASK }.mapNotNull { it.earliestStart }.sorted()
    }
    var now by remember(starts) { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(lifecycle, starts) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) now = System.currentTimeMillis()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val next = starts.firstOrNull { it > now }
    LaunchedEffect(next, starts) {
        if (next != null) {
            // Wake at the next start, rechecking the wall clock after device sleep or a clock change.
            while (true) {
                val current = System.currentTimeMillis()
                if (current >= next) {
                    now = current
                    break
                }
                delay(minOf(next - current, 15_000L))
            }
        }
    }
    return now
}

@Composable
internal fun PlannerBoard(
    sync: SyncController,
    planner: PlannerState,
    entries: List<PlannerEntry>,
    day: PlannerDay,
    busy: Boolean,
    error: String?,
    timetable: Timetable?,
    onCourse: (String) -> Unit,
    onDecision: (PlannerEntry) -> Unit,
    onAdd: () -> Unit,
    onOpen: (PlannerEntry) -> Unit,
    onSubtask: (UUID, Int, Boolean) -> Unit,
) {
    val active = remember(entries) { entries.available().filter { !it.inInbox && !it.isArchived } }
    val index = remember(active) { EntryIndex(active) }
    val schedule = remember(active, day, timetable) { scheduleFor(day.start.localDate(), active, timetable) }
    val scheduledToday = remember(schedule) { schedule.mapNotNullTo(hashSetOf()) { it.entry?.id } }
    val conflicts = remember(schedule) { schedule.conflictKeys() }
    fun courseRow(key: String, title: String, time: String? = null) = BoardRow(
        key, title, time = time, completed = timetable?.completed?.contains(key) == true, toggle = { onCourse(key) },
    )
    var editing by remember { mutableStateOf<AssignedWork?>(null) }
    val assignments=remember(day,timetable){ timetable?.assignmentsOn(day.start.localDate()).orEmpty() }
    fun workRow(w:AssignedWork):BoardRow {
        val table=requireNotNull(timetable)
        val state=WorkState.decode(table.work[w.key])
        val count=if(state.parts.isEmpty()) "" else "  ${state.checked.size}/${state.parts.size}"
        val due=when {
            w.deadline==null || w.key in table.completed -> ""
            w.deadline<System.currentTimeMillis() -> " · 已逾期"
            day.contains(w.deadline) -> " · 今日截止"
            else -> ""
        }
        return courseRow(w.key,table.workLabel(w)+count+due).copy(editWork={editing=w},deadline=w.deadline,parts=state,togglePart={ index ->
            val checked=if(index in state.checked) state.checked-index else state.checked+index
            var next=table.copy(work=table.work+(w.key to state.copy(checked=checked).encode()))
            if((checked.size==state.parts.size)!=(w.key in table.completed)) {
                next=table.toggle(w.key,day.start.localDate()).copy(work=next.work)
            }
            planner.saveTimetable(next)
        })
    }
    val courseTasks=assignments.filterNot { it.isReview }.map(::workRow)
    val reviews=assignments.filter { it.isReview }.map(::workRow)
    editing?.let { item -> if(timetable!=null) WorkDialog(item,timetable,planner) { editing=null } }
    val now=wallMinute()
    var editingLesson by remember(day) { mutableStateOf<String?>(null) }
    if (timetable != null) schedule.find { it.key == editingLesson }?.lesson?.let { lesson ->
        EditLesson(lesson,timetable,busy,error,{ editingLesson=null },{ planner.saveTimetable(it) }) { next ->
            planner.saveTimetable(next) { editingLesson=null }
        }
    }
    val scheduledRows = schedule.map { item ->
        val time = if (item.key in conflicts) "冲突 · ${item.time}" else item.time
        val model=if (item.entry == null) courseRow(item.key,item.label,time).copy(editWork={ editingLesson=item.key })
            else BoardRow(item.key,item.label,entry=item.entry,time=time)
        model.copy(current=now>=item.start && now<item.end)
    }
    val daily = remember(active,day) {
        active.filter { it.isDaily && Routine(it.properties).due(day.start.localDate()) }.map {
            if(it.properties[EntryField.INTEREST]=="是") BoardRow(it).copy(title="兴趣 · "+it.title) else BoardRow(it)
        }
    }
    val projects = remember(active,entries,day) {
        val all = EntryIndex(entries)
        active.boardProjects(index).map { project ->
            BoardRow(project).copy(percent=if(project.fromHeart) null else all.percent(project,day))
        }
    }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    val openBoardItem:(PlannerEntry)->Unit = { item ->
        if(item.type==EntryType.PROJECT && !item.fromHeart) detailId=item.id.toString()
        else onOpen(item)
    }
    val detail=detailId?.let { index.byId[it] }?.takeIf { it.type==EntryType.PROJECT }
    if(detail!=null && !detail.fromHeart) {
        ProjectChecklist(detail,entries,planner,onOpen,{ detailId=it.id.toString() },{ detailId=null })
    } else if(detailId!=null) {
        LaunchedEffect(detailId) { detailId=null }
    }
    val taskTime=boardTime(active)
    val (today, other) = remember(index,day,scheduledToday,taskTime) {
        boardTasks(active,day,scheduledToday,taskTime,index)
    }

    val layout = LocalPlannerLayout.current
    val date = day.start.localDate()
    val gap = layout.gap
    val landscape = layout.wide
    val columns = if (landscape) .36f else .5f
    fun taskRow(item:PlannerEntry):BoardRow {
        val parent=index.byId[item.properties[EntryField.PROJECT]]
        if(parent!=null && item.type==EntryType.TASK) return BoardRow(item).copy(title="${parent.title}：${item.title}")
        val ref=item.properties[EntryField.COURSE] ?: return BoardRow(item)
        val course=timetable?.courses?.find { it.owns(ref) } ?: return BoardRow(item)
        return BoardRow(item).copy(title="${course.shortName}：${item.title}")
    }
    val taskRows = remember(index,today,other,timetable?.courses) { (today+other).map(::taskRow) }
    val otherRows = if (courseTasks.isEmpty()) taskRows else taskRows + courseTasks
    val prefs=LocalContext.current.getSharedPreferences("board",0)
    val orientation=if(layout.width>layout.height)"横屏" else "竖屏"
    val order=prefs.getString(orientation,null)?.boardOrder()?.filter { it in boardSections || it in timetable?.extras.orEmpty() }
        ?.takeIf { it.isNotEmpty() } ?: if(!layout.tablet) boardSections else emptyList()
    var tools by remember { mutableStateOf("") }
    if(tools.isNotBlank()) PlannerTools(planner,tools){tools=""}

    val cards=linkedMapOf("日程" to scheduledRows,"复习" to reviews,
        "每日任务" to daily,"项目" to projects,"其他任务" to otherRows)
    val decisions=remember(active) { active.filter { it.returned && !it.boardHidden }.map { BoardRow(it) } }
    if(decisions.isNotEmpty()) cards["待决策"]=decisions
    for(label in order) if(label !in cards) timetable?.extras?.get(label)?.let { spec ->
        val projectRows=projects.associateBy { it.entry?.id }
        cards[label]=filterEntries(entries,planner.options,System.currentTimeMillis(),spec).mapNotNull {
            when(it.type) {
                EntryType.PROJECT -> projectRows[it.id]
                EntryType.GOAL -> null
                else -> taskRow(it)
            }
        }
    }
    var manual by remember(date) {
        mutableStateOf(if(prefs.getString("sortDay","")==date.toString())
            org.json.JSONObject(prefs.getString("sortRows","{}") ?: "{}") else org.json.JSONObject())
    }
    val arranged = linkedMapOf<String,List<BoardRow>>()
    for ((label,list) in cards) androidx.compose.runtime.key(label) {
        arranged[label] = remember(list,manual) {
            val ids=manual.optJSONArray(label)
            val keys=if(ids==null) emptyList() else List(ids.length()){ids.getString(it)}
            val mode=manual.optString(label)
            when {
                label=="日程" -> list
                mode=="紧急度" || mode=="兴趣" -> list.sortedWith(compareBy(boardComparator(mode=="兴趣")) {
                    BoardPriority(it.entry,it.deadline)
                })
                else -> orderBoardRows(list,keys)
            }
        }
    }
    val decisionsOrdered=arranged["待决策"].orEmpty().mapNotNull { it.entry }
    var sortOpen by remember(date) { mutableStateOf(false) }
    fun persist(next:org.json.JSONObject) {
        manual=next
        prefs.edit().putString("sortDay",date.toString()).putString("sortRows",next.toString()).apply()
    }
    fun reorder(label:String):((List<String>)->Unit)? = if(label=="日程" || busy) null else { keys ->
        persist(org.json.JSONObject(manual.toString()).put(label,org.json.JSONArray(keys)))
    }
    if(sortOpen) SortBoard(arranged.keys.filter { it!="日程" && (order.isEmpty() || it in order || it=="待决策") },
        {sortOpen=false}) { labels,mode ->
        val next=org.json.JSONObject(manual.toString())
        for(label in labels) if(mode=="默认") next.remove(label) else next.put(label,mode)
        persist(next)
    }
    fun displayed(label:String)=arranged[label].orEmpty()

    val savedKeys=remember(timetable,date){ timetable?.planKeys(date).orEmpty() }
    var planning by androidx.compose.runtime.key(day.key) { rememberSaveable { mutableStateOf(false) } }
    val choices = if (!planning && savedKeys.isEmpty()) emptyList() else buildList {
        val planProjects=(displayed("项目").mapNotNull { it.entry } + active.filter { it.type==EntryType.PROJECT }).distinctBy { it.id }
        val projectSteps=projectPlanTasks(planProjects,active,day,taskTime,index).map(::taskRow)
        fun collect(label:String,rows:List<BoardRow>) {
            for(row in rows) {
                val state=row.entry?.todayProgress(day)
                if(row.completed || state?.stopped==true || state?.partial==true) continue
                if(state?.finished==true && !(row.entry?.fromHeart==true && row.key in savedKeys)) continue
                add(PlanChoice(label,row))
            }
        }
        collect("每日任务",displayed("每日任务"))
        collect("项目子任务",projectSteps)
        collect("任务",displayed("其他任务"))
        collect("复习",displayed("复习"))
    }.distinctBy { it.row.key }
    val byKey=choices.associateBy { it.row.key }
    val planned=savedKeys.mapNotNull { byKey[it]?.row }
    if(planning) DailyPlanDialog(date,choices,savedKeys,busy || timetable==null,error,{ planning=false }) { keys ->
        planner.extra("dailyPlan/$date",if(keys.isEmpty()) null else org.json.JSONArray(keys).toString()) { planning=false }
    }

    @Composable
    fun planSection(modifier:Modifier) {
        Column(modifier.fillMaxWidth().clickable(onClickLabel="安排今日顺序") { planning=true }) {
            Row(Modifier.fillMaxWidth().heightIn(min=42.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                TintedIcon(Mark.Layers,Wash.JOURNAL.ink,30.dp)
                EntryText("规划",17,bold=true,modifier=Modifier.weight(1f))
                EntryText(if(planned.isEmpty()) "去安排 ›" else "调整 · ${planned.size} ›",13,Wash.JOURNAL.ink,true)
            }
            if(planned.isEmpty()) EntryText(if(choices.isEmpty()) "暂无待办" else "点此安排今天的顺序",13,EntryMuted)
            else {
                val numbered=planned.mapIndexed { i,row -> row.copy(title="${i+1}. ${row.title}",editWork={planning=true}) }
                androidx.compose.runtime.key(date,numbered.map { it.key }) {
                    BoardList(numbered,Modifier.weight(1f),{it.key},null) { row,width ->
                        BoardItem(row,day,busy,{planning=true},onSubtask,width)
                    }
                }
            }
        }
    }

    @Composable
    fun section(label: String, modifier: Modifier, bottom: Int = 0) {
        androidx.compose.runtime.key(label,date) {
            BoardSection(label, displayed(label), day, busy, openBoardItem, onSubtask, modifier, bottom,reorder(label))
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            MorningHeader("今天", "${date.monthValue}月${date.dayOfMonth}日  ${weekdays[date.dayOfWeek.value - 1]}") {
                EntryButton("排序",{sortOpen=true})
                EntryButton("推荐",{tools="行动推荐"})
                Box(Modifier.size(46.dp).pressable { sync.page=true }.background(CardPaper.copy(alpha = .96f), CircleShape)
                    .semantics { contentDescription = "数据与同步，${sync.status}" }, contentAlignment = Alignment.Center) {
                    Glyph(if (sync.busy) Mark.Repeat else Mark.Cloud, 23.dp,
                        if (sync.failed || sync.preview != null) EntryDanger else if (sync.account == null) EntryMuted else EntryAccent)
                }
            }
            if (error != null) EntryText(error, 13, EntryDanger, modifier = Modifier.padding(horizontal = layout.gutter))
            if(order.isNotEmpty()) {
                val density=LocalDensity.current.density
                LazyColumn(Modifier.weight(1f).padding(horizontal=layout.gutter),verticalArrangement=Arrangement.spacedBy(gap),
                    contentPadding=PaddingValues(bottom=76.dp)) {
                    if(active.any {it.returned}) item { androidx.compose.runtime.key(date) { DecisionPanel(decisionsOrdered,onDecision,Modifier.height(140.dp),reorder("待决策"),onOpen) } }
                    val groups=order.chunked(if(landscape) 3 else if(layout.tablet) 2 else 1)
                    items(groups) { group->
                        Row(horizontalArrangement=Arrangement.spacedBy(gap)){
                            for(label in group) {
                                val id=orientation+label
                                var h by remember(id){mutableStateOf(prefs.getFloat(id,if(layout.tablet) 280f else 195f))}
                                var folded by remember(id){mutableStateOf(prefs.getBoolean(id+"fold",false))}
                                val rows=displayed(label)
                                val height by animateDpAsState(if(folded) 64.dp else h.dp,
                                    tween(if(folded || h==prefs.getFloat(id,if(layout.tablet) 280f else 195f)) duration(200) else 0),label="panel")
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(gap)) {
                                BoardPanel(Modifier.fillMaxWidth().height(height),sectionWash(label)) {
                                    BoardTitle(label,rows,folded) {
                                        folded=!folded
                                        prefs.edit().putBoolean(id+"fold",folded).apply()
                                    }
                                    if(!folded) {
                                        androidx.compose.runtime.key(label,date) {
                                            if(rows.isEmpty()) EntryText("暂无条目",13,EntryMuted,modifier=Modifier.weight(1f))
                                            else BoardList(rows,Modifier.weight(1f),{it.key},reorder(label),open=onOpen) { row,width ->
                                                BoardItem(row,day,busy,openBoardItem,onSubtask,width)
                                            }
                                        }
                                        Box(Modifier.fillMaxWidth().height(20.dp).pointerInput(id){
                                            detectVerticalDragGestures(onDragEnd={prefs.edit().putFloat(id,h).apply()}) { c,dy->
                                                c.consume();h=(h+dy/density).coerceIn(135f,720f)
                                            }
                                        },contentAlignment=Alignment.Center){Box(Modifier.size(40.dp,3.dp).background(EntryLine))}
                                    }
                                }
                                if(label=="复习") BoardPanel(Modifier.fillMaxWidth(),Wash.JOURNAL) {
                                    planSection(Modifier.height(if(planned.isEmpty()) 82.dp else 190.dp))
                                }
                                }
                            }
                        }
                    }
                    if("复习" !in order) item {
                        BoardPanel(Modifier.fillMaxWidth(),Wash.JOURNAL) { planSection(Modifier.height(180.dp)) }
                    }
                }
            } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // Small split-screen windows can scroll the board without collapsing its nested lists.
                val height = maxOf(maxHeight, if(decisionsOrdered.isNotEmpty()) 740.dp else 530.dp)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).height(height)
                    .padding(horizontal = layout.gutter).padding(bottom = gap),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        BoardPanel(Modifier.weight(columns),Wash.PLAN) {
                            section("日程", Modifier.weight(1f))
                        }
                        if (landscape) {
                            BoardPanel(Modifier.weight(.32f),Wash.DAILY) {
                                section("每日任务", Modifier.weight(1f))
                            }
                            BoardPanel(Modifier.weight(.32f),Wash.PROJECT) {
                                section("项目", Modifier.weight(1f))
                            }
                        } else BoardPanel(Modifier.weight(.5f),Wash.DAILY) {
                            section("每日任务", Modifier.weight(1f))
                            BoardDivider()
                            section("项目", Modifier.weight(1f))
                        }
                    }
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        BoardPanel(Modifier.weight(columns),Wash.STUDY) {
                            section("复习", Modifier.weight(1f))
                            BoardDivider()
                            planSection(Modifier.weight(1f))
                            androidx.compose.runtime.key(date) {
                                DecisionPanel(decisionsOrdered, onDecision, Modifier.weight(1f),reorder("待决策"),onOpen)
                            }
                        }
                        BoardPanel(Modifier.weight(if(landscape) .64f else .5f),Wash.OTHER) {
                            section("其他任务", Modifier.weight(1f), 56)
                        }
                    }
                }
            }
        }
        ViewAddButton(Modifier.align(Alignment.BottomEnd).padding(end = layout.gutter + 4.dp, bottom = 12.dp), onAdd)
    }
}


private data class PlanChoice(val group:String,val row:BoardRow)

@Composable
private fun DailyPlanDialog(date:java.time.LocalDate,choices:List<PlanChoice>,saved:List<String>,
    busy:Boolean,error:String?,close:()->Unit,save:(List<String>)->Unit) {
    val available=choices.associateBy { it.row.key }
    var draft by rememberSaveable(date,saved) { mutableStateOf<List<String>>(saved) }
    val ordered=draft.mapNotNull { available[it] }
    val positions=ordered.mapIndexed { index,item -> item.row.key to index+1 }.toMap()
    var arranging by rememberSaveable(date) { mutableStateOf(ordered.isNotEmpty()) }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.padding(12.dp).widthIn(max=680.dp).fillMaxWidth().fillMaxHeight(.94f)
            .background(CardPaper,CardShape).padding(14.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
            EntryText("今日规划 · ${date.monthValue}月${date.dayOfMonth}日",19,bold=true)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                EntryButton("选择事项",{ arranging=false },Modifier.weight(1f),filled=!arranging)
                EntryButton("调整顺序 · ${ordered.size}",{ arranging=true },Modifier.weight(1f),filled=arranging)
            }
            EntryText(if(arranging) "长按拖动调整顺序。移出规划会保留原事项。"
                else "按想做的顺序点选，再点取消。明天重新安排。",13,EntryMuted)
            if(arranging) {
                if(ordered.isEmpty()) Box(Modifier.weight(1f)) { EmptyMessage("请先选择事项") }
                else BoardList(ordered,Modifier.weight(1f),{ it.row.key },{ draft=it }) { item,width ->
                    val id=item.row.key
                    Row(Modifier.fillMaxWidth().padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        EntryText(positions[id].toString(),17,EntryAccent,true)
                        Column(Modifier.weight(1f)) {
                            EntryText(item.group,12,EntryMuted)
                            EntryText(item.row.title,15,bold=true)
                        }
                        EntryButton("移出",{draft=draft-id},Modifier.onSizeChanged {width(it.width)},compact=true)
                    }
                }
            } else LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                if(choices.isEmpty()) item { EmptyMessage("暂无可安排的事项") }
                for((label,group) in choices.groupBy { it.group }) {
                    item { EntryText(label,14,EntryAccent,true,Modifier.padding(vertical=8.dp)) }
                    items(group,key={ it.row.key }) { item ->
                        val id=item.row.key
                        val rank=positions[id]
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                            .background(if(rank!=null) wash(EntryAccent,.10f) else Color.Transparent,CardShape)
                            .clickable { draft=if(rank==null) draft+id else draft-id }
                            .padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                            EntryText(rank?.toString() ?: "＋",16,EntryAccent,true,Modifier.width(38.dp))
                            EntryText(item.row.title,15,modifier=Modifier.weight(1f))
                        }
                    }
                }
            }
            error?.let { EntryText(it,13,EntryDanger) }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                EntryButton("取消",close,Modifier.weight(1f),enabled=!busy)
                EntryButton("保存规划",{save(ordered.map { it.row.key })},Modifier.weight(1f),filled=true,enabled=!busy)
            }
        }
    }
}

internal fun <T> rankBoard(items:List<T>, order:List<String>, key:(T)->String, will:(T)->Int):List<T> {
    val rank=order.withIndex().associate { it.value to it.index }
    return items.sortedWith(compareBy<T> { rank[key(it)] ?: Int.MAX_VALUE }.thenByDescending { will(it) })
}

private fun orderBoardRows(rows:List<BoardRow>,keys:List<String>):List<BoardRow> {
    return rankBoard(rows,keys,{it.key},{it.entry?.willRank ?: 0})
}

internal data class BoardPriority(val entry:PlannerEntry?,val deadline:Long?=entry?.properties?.get(EntryField.DEADLINE)?.toLongOrNull()) {
    val urgency get()=when(entry?.properties?.get(EntryField.URGENCY)) {
        "高" -> 3
        "中" -> 2
        "低" -> 1
        else -> 0
    }
    val interest get()=if(entry?.properties?.get(EntryField.INTEREST)=="是") 4 else entry?.willRank ?: 0
}

internal fun boardComparator(interest:Boolean):Comparator<BoardPriority> =
    if(interest) compareByDescending { it.interest }
    else compareByDescending<BoardPriority> { it.urgency }.thenBy { it.deadline ?: Long.MAX_VALUE }

@Composable private fun SortBoard(labels:List<String>,close:()->Unit,save:(List<String>,String)->Unit) {
    var label by remember { mutableStateOf("全部区域") }
    androidx.compose.ui.window.Dialog(onDismissRequest=close) {
        Column(Modifier.fillMaxWidth().background(CardPaper,CardShape).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            EntryText("自动排序",18,bold=true)
            EntryChoiceInput("排序范围",label,(listOf("全部区域")+labels).map { FieldChoice(it,it.substringAfter('/')) },{label=it},optional=false)
            EntryText("紧急度从高到低，同级优先显示截止时间早的条目。兴趣优先显示兴趣事项，再按执行意愿从高到低排列。",13,EntryMuted)
            for(mode in listOf("紧急度","兴趣","默认")) {
                EntryButton(if(mode=="默认") "恢复默认顺序" else "按${mode}排序",{
                    save(if(label=="全部区域") labels else listOf(label),mode)
                    close()
                },Modifier.fillMaxWidth(),filled=mode!="默认")
            }
            EntryText("日程按时间排列。长按条目可在本区拖动，替代本区自动排序。排序设置当天有效。",13,EntryMuted)
            EntryButton("取消",close)
        }
    }
}

internal fun movedBoardKeys(keys:List<String>,from:Int,to:Int):List<String> {
    if(from !in keys.indices || to !in keys.indices || from==to) return keys
    return keys.toMutableList().apply { add(to,removeAt(from)) }
}

@Composable
internal fun <T> BoardList(rows:List<T>,modifier:Modifier,key:(T)->String,
    reorder:((List<String>)->Unit)?,bottom:Int=0,
    open:((PlannerEntry)->Unit)?=null,
    content:@Composable (T,(Int)->Unit)->Unit) {
    val keys=rows.map(key)
    val state=androidx.compose.foundation.lazy.rememberLazyListState()
    val save by androidx.compose.runtime.rememberUpdatedState(reorder)
    val latestRows by androidx.compose.runtime.rememberUpdatedState(rows)
    val latestOpen by androidx.compose.runtime.rememberUpdatedState(open)
    var moving by remember(keys) { mutableStateOf(false) }
    val widths=remember{ mutableMapOf<String,Int>() }
    val haptic=androidx.compose.ui.platform.LocalHapticFeedback.current
    var source by remember(keys){ mutableStateOf(-1) }
    var y by remember { mutableStateOf(0f) }
    var grab by remember { mutableStateOf(0f) }
    fun target()=state.layoutInfo.visibleItemsInfo.minByOrNull {
        kotlin.math.abs(it.offset+it.size/2f-y)
    }?.index ?: source
    val edge=with(LocalDensity.current){32.dp.toPx()}
    val inset=with(LocalDensity.current){bottom.dp.toPx()}
    LaunchedEffect(source,keys,moving) {
        if(source<0 || !moving) return@LaunchedEffect
        while(true) {
            val end=state.layoutInfo.viewportEndOffset-inset
            val zone=minOf(edge,end/3f)
            val dy=when {
                y<zone -> -edge/4
                y>end-zone -> edge/4
                else -> 0f
            }
            if(dy!=0f) state.scrollBy(dy)
            delay(16)
        }
    }
    val gesture=if(reorder==null || (rows.size<2 && (rows.firstOrNull() as? BoardRow)?.entry?.fromHeart!=true)) Modifier else Modifier.pointerInput(keys) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false)
            val hit=state.layoutInfo.visibleItemsInfo.firstOrNull {
                down.position.y>=it.offset && down.position.y<it.offset+it.size
            } ?: return@awaitEachGesture
            if(down.position.x>=size.width-(widths[hit.key.toString()] ?: 0)) return@awaitEachGesture
            val press=awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            moving=false
            source=hit.index
            grab=down.position.y-hit.offset
            y=press.position.y
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            try {
                while(true) {
                    val event=awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    val change=event.changes.singleOrNull() ?: break
                    if(change.id!=down.id || change.isConsumed) break
                    if((change.position-down.position).getDistance()>viewConfiguration.touchSlop) moving=true
                    y=change.position.y
                    change.consume()
                    if(!change.pressed) {
                        val to=target()
                        val entry=(latestRows.getOrNull(source) as? BoardRow)?.entry
                        if(!moving && entry?.fromHeart==true) latestOpen?.invoke(entry)
                        else if(moving && source!=to) save?.invoke(movedBoardKeys(keys,source,to))
                        break
                    }
                }
            } finally { source=-1 }
        }
    }
    Box(modifier.fillMaxWidth().clipToBounds()) {
        val to=if(source>=0) target() else -1
        LazyColumn(Modifier.fillMaxSize().then(gesture),state=state,contentPadding=PaddingValues(bottom=bottom.dp)) {
            items(rows,key=key) { row ->
                val id=key(row)
                val marker=EntryAccent
                Box(Modifier.fillMaxWidth().graphicsLayer { alpha=if(keys.getOrNull(source)==id) .24f else 1f }
                    .drawBehind {
                        if(to!=source && keys.getOrNull(to)==id) {
                            val line=if(to>source) size.height-1.dp.toPx() else 1.dp.toPx()
                            drawLine(marker,Offset(0f,line),Offset(size.width,line),2.dp.toPx())
                        }
                    }) { content(row) { widths[id]=it } }
            }
        }
        if(source in rows.indices) Box(Modifier.fillMaxWidth().graphicsLayer { translationY=y-grab }
            .background(CardPaper,CardShape).border(1.dp,EntryAccent,CardShape).clearAndSetSemantics {}) {
            content(rows[source]) {}
        }
    }
}

@Composable
private fun BoardPanel(modifier: Modifier, tone:Wash, content: @Composable ColumnScope.() -> Unit) {
    val pad=if(look.compact) 9.dp else if(LocalPlannerLayout.current.tablet) 15.dp else 12.dp
    Column(modifier.paperCard(tone.ink).padding(horizontal=pad).padding(top=5.dp,bottom=4.dp),content=content)
}

@Composable
private fun BoardTitle(label:String,rows:List<BoardRow>,folded:Boolean?=null,toggle:()->Unit={}) {
    val tone=sectionWash(label)
    val title=label.substringAfter('/')
    val tablet=LocalPlannerLayout.current.tablet
    val compact=look.compact
    val h=when { folded==true -> 54.dp; compact -> 43.dp; tablet -> 62.dp; else -> 50.dp }
    Row(Modifier.fillMaxWidth().height(h).then(if(folded!=null) Modifier.clickable(onClick=toggle) else Modifier),
        horizontalArrangement=Arrangement.spacedBy(if(tablet) 8.dp else 6.dp),verticalAlignment=Alignment.CenterVertically) {
        TintedIcon(tone.mark,tone.ink,if(compact) 31.dp else if(tablet) 40.dp else 33.dp)
        androidx.compose.foundation.text.BasicText(title,Modifier.widthIn(max=if(tablet) 156.dp else 122.dp),
            style=androidx.compose.ui.text.TextStyle(color=EntryInk,fontSize=if(tablet) 19.sp else 17.sp,
                fontWeight=androidx.compose.ui.text.font.FontWeight.Bold),maxLines=1,
            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        EntryText(rows.size.toString(),13,tone.ink,true,
            Modifier.background(wash(tone.ink,.15f),CircleShape).padding(horizontal=9.dp,vertical=2.dp))
        Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.CenterEnd) {
            Vignette(tone,Modifier.widthIn(max=if(tablet) 146.dp else 104.dp).fillMaxSize())
        }
        if(folded!=null) {
            val angle by animateFloatAsState(if(folded) 0f else 90f,tween(duration()),label="fold")
            Box(Modifier.graphicsLayer { rotationZ=angle }) { Glyph(Mark.Next,16.dp,EntryMuted) }
        }
    }
}

@Composable
private fun BoardDivider() {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(EntryLine))
}

@Composable
private fun BoardSection(
    label: String,
    rows: List<BoardRow>,
    day: PlannerDay,
    busy: Boolean,
    onOpen: (PlannerEntry) -> Unit,
    onSubtask: (UUID, Int, Boolean) -> Unit,
    modifier: Modifier,
    bottomPadding: Int,
    reorder:((List<String>)->Unit)?,
) {
    val tablet = LocalPlannerLayout.current.tablet
    Column(modifier.fillMaxWidth()) {
        BoardTitle(label,rows)
        if (rows.isEmpty()) {
            EntryText("暂无$label", size = if (tablet) 14 else 12, color = EntryMuted,
                modifier = Modifier.padding(top = 5.dp, start = 2.dp))
        } else {
            BoardList(rows,Modifier.weight(1f),{it.key},reorder,bottomPadding,open=onOpen) { row,width ->
                BoardItem(row, day, busy, onOpen, onSubtask,width)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BoardItem(
    row: BoardRow, day: PlannerDay, busy: Boolean, onOpen: (PlannerEntry) -> Unit,
    onSubtask: (UUID, Int, Boolean) -> Unit,
    width:(Int)->Unit,
) {
    val tablet = LocalPlannerLayout.current.tablet
    val entry = row.entry
    val progress = remember(entry, day) { entry?.takeIf {
        it.type.hasProgress && (it.type!=EntryType.PROJECT || it.fromHeart) && !it.isArchived && !it.inInbox
    }?.todayProgress(day) }
    val height = if (look.compact) 37.dp else if (tablet) 48.dp else 42.dp
    val timeTint=when {
        row.time?.startsWith("冲突")==true -> EntryDanger
        row.current -> EntryAccent
        row.percent!=null -> Amber
        else -> Wash.PLAN.ink
    }
    val action=Modifier.clickable(enabled=!busy,onClickLabel=if(row.percent!=null) "查看项目进度" else "编辑条目") {
        if(entry!=null) onOpen(entry) else row.editWork?.invoke()
    }
    val divider=EntryLine.copy(alpha=.65f)
    BoxWithConstraints(Modifier.fillMaxWidth().drawBehind {
        if(row.time==null) drawLine(divider,Offset(0f,size.height),Offset(size.width,size.height),.65.dp.toPx())
    }) {
        val boxSpace = minOf((if (tablet) 42.dp else 32.dp) * (progress?.count ?: row.parts?.parts?.size?.coerceAtLeast(1) ?: 1), maxWidth * .47f)
        Row(Modifier.fillMaxWidth().heightIn(min = height)
            .background(if(row.current) wash(timeTint,.12f) else Color.Transparent,RoundedCornerShape(10.dp)).then(action), verticalAlignment = Alignment.CenterVertically) {
            if (row.time != null) {
                Canvas(Modifier.width(if (tablet) 18.dp else 13.dp).height(if (tablet) 60.dp else 54.dp)) {
                    val x = 4.dp.toPx()
                    drawLine(EntryLine, Offset(x, 0f), Offset(x, size.height), 1.4.dp.toPx())
                    drawCircle(timeTint, (if(row.current) 5.dp else 3.dp).toPx(), Offset(x, 14.dp.toPx()))
                }
            }
            Column(Modifier.weight(1f).padding(vertical = 4.dp, horizontal = 1.dp)) {
                if (row.time != null) EntryText((if(row.current) "当前 · " else "")+row.time, size = if (tablet) 14 else 12, color = timeTint,bold=row.current)
                EntryText(row.title, size = if (tablet) 16 else 14, bold = row.time != null)
                row.percent?.let { GroupBar(it) }
            }
            if (entry==null && row.parts!=null && row.parts.parts.isNotEmpty()) {
                LazyRow(Modifier.width(boxSpace).onSizeChanged { width(it.width) }) {
                    items(row.parts.parts.size) { i ->
                        val status=if(i in row.parts.checked) SubtaskStatus.DONE else SubtaskStatus.OPEN
                        SubtaskBox(row.title,i,SubtaskProgress(status,name=row.parts.parts[i]),busy,false) { row.togglePart?.invoke(i) }
                    }
                }
            } else if (entry == null) {
                val status = if (row.completed) SubtaskStatus.DONE else SubtaskStatus.OPEN
                Box(Modifier.onSizeChanged { width(it.width) }) {
                    SubtaskBox(row.title, 0, SubtaskProgress(status), busy, allowWaiting = false) { row.toggle?.invoke() }
                }
            } else if (progress != null && entry.fromHeart) {
                Box(Modifier.onSizeChanged { width(it.width) }) {
                    SubtaskBox(row.title,0,progress.marked[0] ?: SubtaskProgress(),busy,false) {
                        onSubtask(entry.id,0,false)
                    }
                }
            } else if (progress!=null) {
                LazyRow(Modifier.width(boxSpace).onSizeChanged { width(it.width) }) {
                    items(progress.count) { index ->
                        SubtaskBox(row.title, index, progress.marked[index] ?: SubtaskProgress(), busy,allowWaiting=!entry.fromHeart) { waiting ->
                            onSubtask(entry.id, index, waiting)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SubtaskBox(
    title: String, index: Int, state: SubtaskProgress, busy: Boolean,
    allowWaiting: Boolean = true, onChange: (Boolean) -> Unit,
) {
    val status = state.status
    val fill by animateColorAsState(when (status) {
        SubtaskStatus.OPEN -> CardPaper
        SubtaskStatus.DONE -> Palette.JADE.ink
        SubtaskStatus.WAITING -> if(darkUI) Color(0xFF60421D) else Color(0xFFFFE5A3)
        SubtaskStatus.STOPPED -> if(darkUI) Color(0xFF5E2A30) else Color(0xFFF9E1E3)
    }, tween(duration(150)), label = "subtask")
    val bounce=remember { Animatable(1f) }
    val previous=remember { mutableStateOf(status) }
    LaunchedEffect(status,look.motion) {
        if(previous.value!=status && look.motion) {
            previous.value=status
            bounce.snapTo(.82f)
            bounce.animateTo(1f,keyframes { durationMillis=210; 1.11f at 112 })
        } else {
            previous.value=status
            bounce.snapTo(1f)
        }
    }
    val ink = when (status) {
        SubtaskStatus.OPEN -> Color(0xFF82958C)
        SubtaskStatus.DONE -> OnAccent
        SubtaskStatus.WAITING -> if(darkUI) Amber else Color(0xFF7A4700)
        SubtaskStatus.STOPPED -> EntryDanger
    }
    val tablet = LocalPlannerLayout.current.tablet
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier.size(if (tablet) 42.dp else 32.dp, if (tablet) 46.dp else 38.dp).semantics {
            val condition = state.condition.takeIf { status == SubtaskStatus.WAITING && it.isNotBlank() }
                ?.let { "，等待条件 $it" }.orEmpty()
            contentDescription = "$title 子任务 ${index + 1} ${state.name}，${status.label}$condition"
        }.combinedClickable(
            enabled = !busy && status != SubtaskStatus.STOPPED, role = Role.Checkbox,
            onClick = { onChange(false) }, onLongClickLabel = if (allowWaiting) "设为等待" else null,
            onLongClick = if (allowWaiting) ({ onChange(true) }) else null,
        ),
        contentAlignment = Alignment.Center,
    ) {
        val finish=status==SubtaskStatus.DONE
        val paint=if(finish) sheen(fill) else Brush.verticalGradient(listOf(fill,fill))
        Box(Modifier.size(if (tablet) 23.dp else 21.dp).graphicsLayer {
            scaleX=bounce.value; scaleY=bounce.value
        }.background(paint,shape).border(1.35.dp,if(finish) fill else ink,shape),contentAlignment=Alignment.Center) {
            when(status) {
                SubtaskStatus.DONE -> Glyph(Mark.Check,17.dp,OnAccent)
                SubtaskStatus.WAITING -> Glyph(Mark.Sand,16.dp,ink)
                SubtaskStatus.STOPPED -> Glyph(Mark.Cross,17.dp,ink)
                SubtaskStatus.OPEN -> Unit
            }
        }
    }
}
