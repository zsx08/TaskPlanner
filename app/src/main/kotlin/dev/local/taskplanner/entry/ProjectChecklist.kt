package dev.local.taskplanner.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.local.taskplanner.navigation.PlannerState

@Composable
internal fun ProjectChecklist(project:PlannerEntry,all:List<PlannerEntry>,planner:PlannerState,
    edit:(PlannerEntry)->Unit,enter:(PlannerEntry)->Unit,close:()->Unit) {
    val day=planner.day
    val context=LocalContext.current
    val indexByParent = remember(all) { EntryIndex(all) }
    val children=remember(all,project){indexByParent.children(project)}
    val progress=remember(project,day){project.progress(day)}
    val slots=remember(progress){progress.marked.entries.associate { it.value.taskId to it.key }}
    val parent=all.find { it.type==EntryType.PROJECT && !it.isArchived && !it.fromHeart && it.id.toString()==project.ownerId }
    val visible=remember(children,progress,all) {
        val available=all.available().mapTo(hashSetOf()) { it.id }
        children.filter { child ->
            val index=slots[child.id.toString()]
            child.id in available && (index==null || progress.prerequisitesDone(index) || child.isArchived)
        }.sortedBy { slots[it.id.toString()] ?: -1 }
    }
    val ready=children.none { !it.isArchived && !it.achieved(day) }
    fun back() { if(parent==null) close() else enter(parent) }
    fun checkChild(child:PlannerEntry) {
        val pending=child.descendants(all).count { !it.achieved(day) }
        val changes=all.toggleChildProject(child,day)
        if(pending==0) planner.batch(changes)
        else android.app.AlertDialog.Builder(context).setTitle("完成「${child.title}」？")
            .setMessage("还有 $pending 个未完成的下属条目。确认后会一起标为完成并归档。")
            .setNegativeButton("取消",null).setPositiveButton("一并完成") { _,_ ->
                if(planner.entries==all) planner.batch(changes)
            }.show()
    }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.padding(14.dp).widthIn(max=620.dp).fillMaxWidth().fillMaxHeight(.82f)
            .background(CardPaper,CardShape).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                if(parent!=null) EntryButton("返回",::back,compact=true)
                EntryText("项目进度",18,Wash.PROJECT.ink,true,Modifier.weight(1f))
                EntryButton("关闭",close,compact=true)
            }
            EntryText(project.title,19,bold=true)
            GroupBar(project.percentFromChildren(children,day))
            EntryText(project.statusFromChildren(children,day),14,EntryMuted)
            planner.error?.let { EntryText(it,13,EntryDanger) }
            androidx.compose.runtime.key(project.id) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    if(visible.isEmpty()) item {
                        EmptyMessage(if(children.isEmpty()) "可添加子项目，或在编辑中设置子任务数" else "暂无可执行的下属条目")
                    }
                    items(visible,key={it.id.toString()}) { child ->
                        val isProject=child.type==EntryType.PROJECT
                        val index=slots[child.id.toString()]
                        val slot=index?.let { progress.marked[it] }
                        val state=when {
                            child.achieved(day) -> SubtaskProgress(SubtaskStatus.DONE)
                            child.isArchived -> SubtaskProgress(SubtaskStatus.STOPPED)
                            else -> slot ?: SubtaskProgress()
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min=62.dp).padding(vertical=6.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Glyph(if(isProject) Mark.Folder else Mark.Task,20.dp,child.tone.ink)
                            Column(Modifier.weight(1f).clickable(enabled=!planner.busy) {
                                if(isProject && !child.isArchived && !child.fromHeart) enter(child) else edit(child)
                            }) {
                                EntryText(child.title,16,bold=true)
                                val label=when {
                                    child.isArchived -> child.archiveGroup
                                    child.fromHeart -> "从心 · 勾选完成整个项目"
                                    isProject -> "子项目 · ${indexByParent.percent(child,day)}%"
                                    else -> "子任务 · ${state.status.label}"
                                }
                                EntryText("$label · 权重 ${child.groupWeight.toString().removeSuffix(".0")}",12,EntryMuted)
                            }
                            SubtaskBox(child.title,index ?: 0,state,
                                planner.busy || (!isProject && (index==null || child.isArchived)),!isProject) { waiting ->
                                if(isProject) checkChild(child)
                                else if(index!=null) planner.changeSubtask(project.id,index,waiting)
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
                    }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                EntryButton("编辑项目",{edit(project)},Modifier.weight(1f),compact=true,enabled=!planner.busy)
                EntryButton("＋子项目",{planner.addChild(project)},Modifier.weight(1f),compact=true,enabled=!planner.busy)
                EntryButton("完成项目",{planner.finishPrompt=project},Modifier.weight(1f),filled=true,
                    compact=true,enabled=ready && !planner.busy)
            }
        }
    }
}
