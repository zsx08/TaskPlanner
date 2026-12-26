package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.*
import java.util.UUID

internal val PlannerEntry.boardHidden get() = type == EntryType.PROJECT && properties[HIDE_BOARD] == "是"

internal class EntryDeletion(entries: List<PlannerEntry>, private val selected: List<PlannerEntry>) {
    // Follow actual task ownership, including undeployed tasks. A separate archive
    // operation starts a new branch of history, just as it does for restoreBranch.
    val rows: Map<String, PlannerEntry> = buildMap {
        val index = EntryIndex(entries)
        val queue = ArrayDeque(selected)
        while (queue.isNotEmpty()) {
            val item = queue.removeFirst()
            if (put(item.id.toString(), item) != null) continue
            if (item.type != EntryType.TASK || item.inInbox) continue
            for (child in index.children(item)) {
                if (child.properties[ARCHIVED_AT] == item.properties[ARCHIVED_AT]) queue.add(child)
            }
        }
    }
    val extraCount get() = rows.size - selected.distinctBy { it.id }.size

    // A sync between displaying the dialog and confirming must not enlarge the deletion.
    fun verify(current: List<PlannerEntry>) {
        val byId = current.associateBy { it.id }
        check(selected.all { byId[it.id] == it && (it.isArchived || it.inInbox || it.type != EntryType.IDEA) })
        check(EntryDeletion(current, selected).rows == rows)
    }
}

// Archive a whole branch together; an individually cancelled child keeps its own history.
internal fun List<PlannerEntry>.archiveBranch(root:PlannerEntry, archived:PlannerEntry, day:PlannerDay):List<PlannerEntry> {
    val stamp = archived.properties.getValue(ARCHIVED_AT)
    val reason = archived.properties[ARCHIVE_REASON] ?: "已停止"
    return listOf(archived) + root.descendants(this).map { child ->
        child.copy(properties=child.properties + mapOf(ARCHIVED_AT to stamp,
            ARCHIVE_REASON to if(child.achieved(day)) "已完成" else reason))
    }
}

internal fun List<PlannerEntry>.restoreBranch(root:PlannerEntry, keepProgress:Boolean=false):List<PlannerEntry> {
    val stamp = root.properties[ARCHIVED_AT]
    val children = filter { it.isArchived && it.properties[ARCHIVED_AT]==stamp }
        .groupBy { it.ownerId }
    val queue = ArrayDeque(listOf(root))
    val visited = hashSetOf<UUID>()
    return buildList {
        while (queue.isNotEmpty()) {
            val item = queue.removeFirst()
            if (!visited.add(item.id)) continue
            add(if(keepProgress) item.copy(properties=item.properties-ARCHIVED_AT-ARCHIVE_REASON) else item.reopened())
            queue.addAll(children[item.id.toString()].orEmpty())
        }
    }
}

// Checking a project closes only its active branch. Undo leaves earlier, separately closed branches alone.
internal fun List<PlannerEntry>.toggleChildProject(project:PlannerEntry,day:PlannerDay):List<PlannerEntry> {
    require(project.type==EntryType.PROJECT && !project.inInbox && (!project.isArchived || project.success))
    if(project.success) return restoreBranch(project,keepProgress=true)
    return archiveBranch(project,project.archiveAs("已完成"),day)
}

internal fun EntryProgress.split() = count > 1 || marked.values.any {
    it.taskId != null || it.name.isNotBlank() || it.note.isNotBlank() || it.deployed
}

private fun PlannerEntry.withParts(state: EntryProgress) =
    if (storedProgress == state) this
    else copy(properties = properties + (SUBTASK_PROGRESS to state.encode()))

// Local changes only affect connected task branches. Include old and new links so
// moving or detaching a task updates both parents. Imports and deletions use full repair.
internal fun reconcileEditedBranches(
    previous: Map<UUID,PlannerEntry>, edits: List<PlannerEntry>, now: Long,
): List<PlannerEntry> {
    if (edits.isEmpty()) return emptyList()
    val affected = edits.mapTo(hashSetOf()) { it.id.toString() }
    val queue = ArrayDeque(affected)
    val edges = mutableMapOf<String,MutableList<String>>()
    for (row in previous.values.asSequence() + edits.asSequence()) {
        if (row.type != EntryType.TASK || row.inInbox) continue
        val parent = row.properties[PROJECT] ?: continue
        val key = row.id.toString()
        edges.getOrPut(parent) { mutableListOf() }.add(key)
        edges.getOrPut(key) { mutableListOf() }.add(parent)
    }
    while (queue.isNotEmpty()) {
        for (key in edges[queue.removeFirst()].orEmpty()) {
            if (affected.add(key)) queue.add(key)
        }
    }
    val branch = previous.values.filter { it.id.toString() in affected }
    if (branch.size == previous.size) return reconcileTasks(branch, edits, now)
    // A detached task can still own a deterministic ID reused by a later split.
    return reconcileTasks(branch, edits, now, previous.keys)
}

// Child records own their attributes. The parent's slots store order, dependencies and board placement.
// Walk iteratively so a leaf checkbox never generates another child by itself.
internal fun reconcileTasks(previous: List<PlannerEntry>, edits: List<PlannerEntry>, now: Long,
                            occupied: Set<UUID> = emptySet()): List<PlannerEntry> {
    val day = PlannerDay.current(now)
    val before = previous.associateBy { it.id.toString() }
    val rows = before.toMutableMap()
    val changed = edits.associateBy { it.id.toString() }
    rows.putAll(changed)
    val linked = rows.values.filter { it.type == EntryType.TASK && !it.inInbox }.groupBy { it.properties[PROJECT] }
    val branches = mutableMapOf<String,EntryProgress>()
    val requests = ArrayDeque<Pair<String,SubtaskProgress>>()
    for ((id, original) in rows.toMap()) {
        if (original.inInbox || original.isArchived || original.fromHeart ||
            original.type !in listOf(EntryType.TASK,EntryType.PROJECT)) continue
        val p = original.progress(day)
        // Older versions allowed large counters without allocating records.
        if (p.count > 10000) continue
        val children = linked[id].orEmpty().filter { it.id != original.id }
        if (original.type == EntryType.TASK && !p.split() && children.isEmpty()) continue
        val old = if (id in changed) before[id]?.progress(day)?.marked?.values.orEmpty().associateBy { it.taskId }
            else emptyMap()
        val slots = mutableListOf<SubtaskProgress>()
        val used = hashSetOf<String>()
        val indices = mutableMapOf<Int,Int>()
        // Existing projects may have both independent children and a single untouched placeholder.
        if (p.split() || children.isEmpty() || p.marked.isNotEmpty()) {
            for (i in 0 until p.count) {
                val part = p.marked[i] ?: SubtaskProgress()
                var key = part.taskId
                if (key == null || key=="new") {
                    val seed = "task/$id/$i"
                    var uuid = UUID.nameUUIDFromBytes(seed.toByteArray())
                    if (uuid.toString() in rows || uuid in occupied) uuid = UUID.randomUUID()
                    key = uuid.toString()
                    val leaf = part.copy(name="",note="",depends=null,taskId=null,deployed=false)
                    val props = mapOf(PROJECT to id, SUBTASK_PROGRESS to
                        EntryProgress().change(0,leaf,day).encode())
                    rows[key] = PlannerEntry(uuid,EntryType.TASK,part.name.ifBlank { "子任务 ${i+1}" },part.note,props,false)
                }
                val task = rows[key] ?: continue
                if (task.type!=EntryType.TASK || task.properties[PROJECT]!=id || key==id || !used.add(key)) continue
                val prior = old[key]
                if (id in changed && prior != null && !task.isArchived) {
                    rows[key] = task.copy(
                        title=if(part.name!=prior.name) part.name.ifBlank { "子任务 ${i+1}" } else task.title,
                        description=if(part.note!=prior.note) part.note else task.description)
                    if (part.status != prior.status || part.condition != prior.condition || part.remind != prior.remind)
                        requests.add(key to part)
                }
                indices[i] = slots.size
                slots.add(part.copy(taskId=key))
            }
        }
        for (child in children) {
            val key = child.id.toString()
            if (key in used) continue
            if (id in changed && key in old) {
                // Shrinking a list must not erase the removed task's notes or descendants.
                rows[key] = child.copy(properties=child.properties-PROJECT)
            } else slots.add(SubtaskProgress(taskId=key,deployed=true,name=child.title,note=child.description))
        }
        if (slots.isEmpty()) {
            if (original.type==EntryType.PROJECT)
                rows[id] = original.copy(properties=original.properties-SUBTASK_PROGRESS)
            else if (p.split()) rows[id] = original.withParts(EntryProgress())
            continue
        }
        val state = EntryProgress(slots.size,slots.mapIndexed { i,s ->
            i to s.copy(depends=s.depends?.let { indices[it] })
        }.toMap(),p.stoppedOn)
        branches[id] = state
    }
    val visited = hashSetOf<String>()
    while (requests.isNotEmpty()) {
        val (key,part) = requests.removeFirst()
        if (!visited.add(key)) continue
        val task = rows[key] ?: continue
        if (task.isArchived) continue
        val branch = branches[key]
        if (branch!=null) {
            for (slot in branch.marked.values) slot.taskId?.let { requests.add(it to part) }
        } else {
            val leaf = part.copy(name="",note="",depends=null,taskId=null,deployed=false)
            rows[key] = task.withParts(EntryProgress().change(0,leaf,day))
        }
    }
    // Resolve children before their parents, including changes received via cloud sync.
    val remaining = branches.mapValues { (_,p) -> p.marked.values.count { it.taskId in branches } }.toMutableMap()
    val ready = ArrayDeque(remaining.filterValues { it==0 }.keys)
    while (ready.isNotEmpty()) {
        val id = ready.removeFirst()
        val item = rows.getValue(id)
        val p = branches.getValue(id)
        val marks = p.marked.mapValues { (i,part) ->
            val child = rows.getValue(requireNotNull(part.taskId))
            val state = child.progress(day)
            val status = when {
                child.isArchived -> if(child.success) SubtaskStatus.DONE else SubtaskStatus.STOPPED
                state.finished -> SubtaskStatus.DONE
                state.stopped -> SubtaskStatus.STOPPED
                state.marked.values.count { it.status==SubtaskStatus.WAITING }==state.count -> SubtaskStatus.WAITING
                else -> SubtaskStatus.OPEN
            }
            val last = state.marked.values.maxByOrNull { it.completedAt ?: 0L }
            part.copy(status=status, name=if(part.name.isBlank() && child.title=="子任务 ${i+1}") "" else child.title,
                note=child.description,condition=if(status==SubtaskStatus.WAITING) last?.condition.orEmpty() else "",
                remind=last?.remind.takeIf { status==SubtaskStatus.WAITING },
                completedOn=last?.completedOn.takeIf { status==SubtaskStatus.DONE },
                completedAt=last?.completedAt.takeIf { status==SubtaskStatus.DONE })
        }
        rows[id] = item.withParts(p.copy(marked=marks).normalized(p.count,day))
        val parent = item.properties[PROJECT] ?: continue
        val n = remaining[parent] ?: continue
        remaining[parent]=n-1
        if (n==1) ready.add(parent)
    }
    return rows.values.toList()
}

internal fun List<PlannerEntry>.boardTaskIds(day: PlannerDay, index: EntryIndex = EntryIndex(this)): Set<UUID> {
    val byId = index.byId
    val slots = mutableMapOf<String,Pair<Boolean,Boolean>>()
    for (item in this) {
        if (item.type!=EntryType.TASK && item.type!=EntryType.PROJECT) continue
        val progress = item.progress(day)
        progress.marked.forEach { (index,part) ->
            part.taskId?.let { slots[it] = part.deployed to progress.prerequisitesDone(index) }
        }
    }
    val allowed = hashMapOf<String,Boolean>()
    val path = mutableListOf<String>()
    fun ready(item: PlannerEntry): Boolean {
        path.clear()
        var node = item
        var result = true
        while (true) {
            val key = node.id.toString()
            // A provisional false blocks cycles without recursion.
            val known = allowed.putIfAbsent(key,false)
            if (known != null) { result = known; break }
            if (slots[key]?.second == false || node.properties[PROJECT_HOLD] == "是") {
                result = false
                break
            }
            path.add(key)
            node = byId[node.properties[PROJECT]] ?: break
        }
        if (result) for (key in path) allowed[key] = true
        return result
    }
    val visible = hashSetOf<UUID>()
    for (item in this) {
        if (item.type != EntryType.TASK) continue
        val own = slots[item.id.toString()]
        if (own != null && (!own.first || item.achieved(day))) continue
        if (ready(item)) visible.add(item.id)
    }
    return visible
}
