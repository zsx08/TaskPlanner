package dev.local.taskplanner.entry

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.navigation.*
import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.sync.*
import dev.local.taskplanner.course.*
import java.time.*
import java.util.UUID

internal fun PlannerEntry.onHold(entries:List<PlannerEntry>):Boolean = properties[PROJECT_HOLD]=="是" ||
    (properties[PROJECT]!=null && entries.any { it.id.toString()==properties[PROJECT] && it.properties[PROJECT_HOLD]=="是" && !it.isArchived })

@Composable internal fun TemporaryReturn(value:String,modifier:Modifier,enabled:Boolean,change:(String)->Unit) {
    fun later(days:Int)=ZonedDateTime.now().plusDays(days.toLong()).withSecond(0).withNano(0).toInstant().toEpochMilli().toString()
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    EntryButton("暂回想法库",{draft=value.ifEmpty { later(1) }},modifier,filled=value.isNotEmpty(),enabled=enabled,compact=true)
    if(draft==null) return
    Dialog(onDismissRequest={draft=null}) {
        Column(Modifier.background(CardPaper,CardShape).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            EntryText("暂回想法库",18,bold=true)
            EntryText("保存条目后暂时隐藏本条及下属。到时自动恢复，也可在想法库提前恢复。",13,EntryMuted)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(n in listOf(1,3,7)) EntryButton("${n}天后",{draft=later(n)})
            }
            EntryDateInput("返回时间",draft.orEmpty(),{draft=it})
            val valid=(draft?.toLongOrNull() ?: 0)>System.currentTimeMillis()
            if(!valid) EntryText("请选择未来的返回时间",13,EntryDanger)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                EntryButton("返回",{draft=null})
                if(value.isNotEmpty()) EntryButton("取消暂回",{change("");draft=null})
                EntryButton("确定",{change(draft.orEmpty());draft=null},filled=true,enabled=valid)
            }
        }
    }
}

@Composable internal fun ProjectSequence(children:List<PlannerEntry>,value:String,change:(String)->Unit) {
    val byId=children.associateBy { it.id.toString() }
    val ids=value.split(',').distinct().filter { it in byId }
    var open by rememberSaveable { mutableStateOf(false) }
    EntryButton("顺承项目 · ${ids.size}   "+if(open)"收起" else "设置",{open=!open})
    if(!open) return
    EntryText("依次加入项目，前项完成归档后才显示下一项。未加入的项目可并行。",13,EntryMuted)
    fun save(next:List<String>)=change(next.joinToString(","))
    for((i,id) in ids.withIndex()) {
        val item=byId.getValue(id)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            EntryText("${i+1}. "+item.title+when { item.success -> " ✓"; item.isArchived -> " · 已终止"; else -> "" },14,modifier=Modifier.weight(1f))
            for(step in listOf(-1,1)) EntryButton(if(step<0)"↑" else "↓",{
                save(ids.toMutableList().apply { add(i+step,removeAt(i)) })
            },enabled=i+step in ids.indices)
            EntryButton("移出",{save(ids-id)})
        }
    }
    val rest=children.filter { !it.isArchived && it.id.toString() !in ids }
    if(rest.isNotEmpty()) EntryChoiceInput("加入下一项","",rest.map { FieldChoice(it.id.toString(),it.title) },
        {save(ids+it)},optional=false)
    if(children.isEmpty()) EntryText("先在目标下添加项目，再来设置顺序。",13,EntryMuted)
    if(ids.isNotEmpty()) EntryButton("全部改为并行",{change("")})
}

@Composable internal fun Milestones(value:String,set:(String)->Unit) {
    val lines=value.lines()
    lines.forEachIndexed { i,line->
        if(line.isNotBlank()) {
            val done=line.startsWith("✓ ")
            EntryButton(if(done) line else "□ $line",{
                set(lines.mapIndexed { j,s-> if(j!=i) s else if(done) s.removePrefix("✓ ") else "✓ $s" }.joinToString("\n"))
            },filled=done)
        }
    }
}

internal val PlannerEntry.groupWeight get() = properties[WEIGHT]?.toDoubleOrNull()?.takeIf { it.isFinite() && it>0 } ?: 1.0

internal fun PlannerEntry.groupPercent(all:List<PlannerEntry>,day:PlannerDay):Int =
    percentFromChildren(directChildren(all),day)

internal fun PlannerEntry.percentFromChildren(children:List<PlannerEntry>,day:PlannerDay):Int {
    if (type == EntryType.PROJECT) {
        if (success) return 100
        if (fromHeart) return 0
        if (children.isEmpty()) {
            val state = progress(day)
            return if(state.count==0) 0 else (100L * state.marked.values.count { it.status == SubtaskStatus.DONE } / state.count).toInt()
        }
    }
    val target=properties[TARGET]?.toDoubleOrNull() ?: 0.0
    if(type==EntryType.GOAL && target>0) return ((properties[AMOUNT]?.toDoubleOrNull() ?: 0.0)*100/target).toInt().coerceIn(0,100)
    if(children.isEmpty()) return 0
    var total=java.math.BigDecimal.ZERO
    var done=java.math.BigDecimal.ZERO
    for(child in children) {
        val weight=child.groupWeight.toBigDecimal()
        total+=weight
        if(child.achieved(day)) done+=weight
    }
    return done.movePointRight(2).divideToIntegralValue(total).toInt()
}

@Composable internal fun GroupOverview(item:PlannerEntry,all:List<PlannerEntry>) {
    val p=item.properties
    val children=item.directChildren(all)
    val percent=item.percentFromChildren(children,PlannerDay.current())
    val recent=(children+item).mapNotNull { it.properties[TOUCHED]?.toLongOrNull() }.maxOrNull()
    val last=recent?.localDate()
    val stale=last!=null && last<LocalDate.now().minusDays(14)
    EntryText(listOfNotNull(p[BEGIN],p[DEADLINE]?.toLongOrNull()?.localDate()).joinToString("  →  ")+
        "   $percent%  "+(if(item.type==EntryType.PROJECT) (if(item.fromHeart) "从心 · 手动完成" else "按直属子项目和子任务权重") else p[TARGET]?.let { "${p[AMOUNT]?:"0"}/$it ${p[UNIT].orEmpty()}" } ?: "按下属权重"),14,EntryAccent)
    GroupBar(percent,item.tone.ink,caption=false)
    if(last!=null) EntryText((if(stale) "超过两周未更新 · " else "最近更新 · ")+last,13,if(stale) Amber else EntryMuted)
    val timeline=children.flatMap { child -> child.timeBlocks().map { it.plannedStartAtEpochMillis to child.title } }.sortedBy { it.first }
    if(timeline.isNotEmpty() || p[JOURNAL]!=null) {
        var show by remember { mutableStateOf(false) }
        EntryButton("时间线与进度记录",{show=!show})
        if(show) {
            timeline.forEach { EntryText(it.first.ideaTime()+"  "+it.second,14) }
            p[JOURNAL]?.let {EntryText(it,14)}
        }
    }
}

@Composable internal fun GroupSummary(parent:PlannerEntry,planner:PlannerState) {
    var expand by remember { mutableStateOf(false) }
    val entries=planner.entries.orEmpty()
    Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=5.dp).paperCard(parent.tone.ink).animateContentSize(androidx.compose.animation.core.tween(duration())).padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        EntryText("${parent.title}   ${parent.groupPercent(entries,planner.day)}%   "+if(expand) "▴" else "详情 ▾",16,EntryAccent,true,
            Modifier.fillMaxWidth().clickable { expand=!expand }.padding(6.dp))
        if(expand) Column(Modifier.heightIn(max=208.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            GroupOverview(parent,entries)
            listOf(OUTCOME,MILESTONES,NEXT_ACTION,REFERENCES,PROJECT_LOG).forEach { f->
                parent.properties[f]?.let { EntryText(f.label+"  "+it,14) }
            }
            EntryButton("编辑详情",{planner.openLibraryEditor(parent)})
        }
    }
}

internal fun captureTemplate(root:PlannerEntry,entries:List<PlannerEntry>):String {
    val group=listOf(root)+root.descendants(entries)
    return PlannerData(group,emptyList(),Timetable()).records().encode()
}

internal fun instantiate(raw:String,title:String,copyDetails:Boolean=false):List<PlannerEntry> {
    val old=raw.decodeRecords().toData().entries
    val ids=old.associate { it.id.toString() to UUID.randomUUID() }
    return old.map { e->
        val parent=e.ownerField
        val link=ids[e.properties[parent]]
        val p=e.duplicate().properties.toMutableMap()
        p[SUBTASK_PROGRESS]?.let { rawProgress ->
            val state=EntryProgress.decode(rawProgress)
            p[SUBTASK_PROGRESS]=state.copy(marked=state.marked.mapValues { (_,part) ->
                part.copy(taskId=part.taskId?.let { ids[it]?.toString() ?: "new" })
            }).encode()
        }
        if(!copyDetails) p.keys.removeAll(listOf(PROJECT,GOAL,SUPER_PROJECT,SUPER_GOAL,JOURNAL,TOUCHED,AMOUNT,PLAN_DATE,EARLIEST_START,DEADLINE,BEGIN,TIME_BLOCKS,CUSTOM_ALERT,PROJECT_LOG))
        e.properties[SEQUENCE]?.split(',')?.mapNotNull { ids[it] }?.takeIf { it.size>1 }?.let { p[SEQUENCE]=it.joinToString(",") }
        if(link!=null && parent!=null) p[parent]=link.toString()
        ids[e.properties[GOAL]]?.let { p[GOAL]=it.toString() }
        if(!copyDetails) p[MILESTONES]?.let { p[MILESTONES]=it.lines().joinToString("\n"){ l->l.removePrefix("✓ ") } }
        p[TOUCHED]=System.currentTimeMillis().toString()
        e.copy(id=ids.getValue(e.id.toString()),title=if(link==null) title else e.title,properties=p)
    }
}

@Composable internal fun Templates(planner:PlannerState) {
    val all=planner.entries.orEmpty()
    val extras=planner.timetable?.extras.orEmpty()
    var source by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val root=all.find { it.id.toString()==source }
    val candidates=all.filter { !it.isArchived && !it.inInbox && it.type.destination in libraries }
    EntryChoiceInput("选择已有任务、项目或目标",source,candidates.map { FieldChoice(it.id.toString(),it.type.label+" · "+it.title) },
        {source=it;name=all.find { e-> e.id.toString()==it }?.title.orEmpty()})
    EntryTextInput("模板名 / 新条目名",name,{name=it})
    EntryButton("存为模板（包含下属）",{
        if(root!=null) planner.extra("template/"+name.trim(),captureTemplate(root,all)){ message="已保存 $name" }
    },enabled=root!=null && name.isNotBlank() && "template/"+name.trim() !in extras)
    EntryText("套用时重置日期、日程和进度，保留子任务名称与依赖。",13,EntryMuted)
    for((k,v) in extras.filterKeys { it.startsWith("template/") }) {
        val label=k.substringAfter('/')
        Row(verticalAlignment=Alignment.CenterVertically) {
            EntryText(label,15,modifier=Modifier.weight(1f))
            EntryButton("套用",{
                val list=instantiate(v,name.ifBlank { label })
                planner.batch(list)
                message="已提交 ${list.size} 个条目，可在事项库查看"
            },enabled=!planner.busy)
            EntryButton("移除",{planner.extra(k,null)},color=EntryDanger)
        }
    }
    EntryText(message,13,EntryAccent)
}

internal fun recommendations(entries:List<PlannerEntry>,now:Long,energy:String,context:String,quick:Boolean):List<PlannerEntry> {
    val day=PlannerDay.current(now)
    return EntryFilter.NEXT_ACTIONS.applyTo(entries,"",now).filter { e->
        val p=e.properties
        (energy.isEmpty() || p[ENERGY]==energy) && (context.isBlank() || p[CONTEXT].orEmpty().contains(context,true)) &&
            (!quick || p[QUICK]=="是")
    }.sortedByDescending { e->
        val p=e.properties
        fun level(f:EntryField)=when(p[f]) { "高"->3;"中"->2;"低"->1;else->0 }
        level(IMPORTANCE)*4+level(URGENCY)*3+(if(p[PROJECT]!=null) 2 else 0)+
            (if(p[PLAN_DATE]==now.localDate().toString() || p[DEADLINE]?.toLongOrNull()?.let(day::contains)==true) 8 else 0)+
            (if(e.timeBlocks().any { now in it.plannedStartAtEpochMillis until it.endOrStart }) 18 else 0)
    }
}

@Composable internal fun Suggestions(planner:PlannerState,close:()->Unit) {
    var energy by rememberSaveable { mutableStateOf("") }
    var context by rememberSaveable { mutableStateOf("") }
    var quick by rememberSaveable { mutableStateOf(false) }
    EntryChoiceInput("精力需求",energy,ENERGY.choices,{energy=it})
    EntryTextInput("情境",context,{context=it})
    EntryButton("只看适合碎片时间的事项",{quick=!quick},filled=quick)
    val list=recommendations(planner.entries.orEmpty(),System.currentTimeMillis(),energy,context,quick)
    EntryText("当前可做 · ${list.size} 项",14,EntryAccent)
    for(e in list.take(12)) EntryButton(e.title+"  "+e.properties[NEXT_ACTION].orEmpty(),{close();planner.openLibraryEditor(e)})
}
