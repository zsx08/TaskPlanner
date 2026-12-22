package dev.local.taskplanner.navigation

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.local.taskplanner.course.CourseStore
import dev.local.taskplanner.course.Timetable
import dev.local.taskplanner.course.importTimetable
import dev.local.taskplanner.entry.EntryField
import dev.local.taskplanner.entry.fromHeart
import dev.local.taskplanner.entry.toggleProjectDay
import dev.local.taskplanner.entry.afterDay
import dev.local.taskplanner.entry.reopened
import dev.local.taskplanner.entry.achieved
import dev.local.taskplanner.entry.directChildren
import dev.local.taskplanner.entry.descendants
import dev.local.taskplanner.entry.archiveBranch
import dev.local.taskplanner.entry.restoreBranch
import dev.local.taskplanner.entry.finished
import dev.local.taskplanner.entry.Routine
import dev.local.taskplanner.entry.parentField
import dev.local.taskplanner.entry.EntryStore
import dev.local.taskplanner.entry.EntryType
import dev.local.taskplanner.entry.timeBlocks
import dev.local.taskplanner.entry.localDate
import dev.local.taskplanner.entry.overlaps
import dev.local.taskplanner.entry.ManagedOption
import dev.local.taskplanner.entry.OptionKind
import dev.local.taskplanner.entry.PlannerEntry
import dev.local.taskplanner.entry.LibraryHierarchy
import dev.local.taskplanner.entry.childType
import dev.local.taskplanner.entry.PlannerDay
import dev.local.taskplanner.entry.SubtaskProgress
import dev.local.taskplanner.entry.SubtaskStatus
import dev.local.taskplanner.entry.isArchived
import dev.local.taskplanner.entry.progress
import dev.local.taskplanner.entry.IdeaReminders
import dev.local.taskplanner.entry.IdeaStage
import dev.local.taskplanner.entry.activeIdea
import dev.local.taskplanner.entry.archiveAs
import dev.local.taskplanner.entry.asCandidate
import dev.local.taskplanner.entry.conversionDraft
import dev.local.taskplanner.entry.planTime
import dev.local.taskplanner.entry.returnAt
import dev.local.taskplanner.entry.available
import dev.local.taskplanner.entry.stage
import dev.local.taskplanner.sync.SyncController
import dev.local.taskplanner.sync.SyncProblem
import dev.local.taskplanner.sync.PlannerData
import dev.local.taskplanner.course.toJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.time.LocalDate

internal data class EntryEdit(
    val existing: PlannerEntry?, val fullEdit: Boolean = false, val scheduleDate: LocalDate? = null,
    val newIdea: Boolean = false, val converting: PlannerEntry? = null, val parent: PlannerEntry? = null,
    val initialType: EntryType? = null,
    val shared:String="",
)

internal class PlannerState(private val app: Application) : AndroidViewModel(app) {
    var destination by mutableStateOf(AppDestination.Views)
    var libraryParentId by mutableStateOf<UUID?>(null)
        private set
    var finishPrompt by mutableStateOf<PlannerEntry?>(null)

    fun addRoot(type: EntryType) {
        editor = EntryEdit(null, initialType = type)
    }

    fun moveItems(items: List<PlannerEntry>, target: PlannerEntry?) = update("移动失败，请重试") {
        val changed = items.map { entry ->
            val field = requireNotNull(entry.type.parentField)
            check(entry in entries.orEmpty() && (target == null ||
                target in entries.orEmpty() && target.type.childType == entry.type))
            val base = entry.properties - EntryField.SUPER_PROJECT
            entry.copy(properties = if (target == null) base - field
                else base + (field to target.id.toString()))
        }
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, changed) }
    }

    private fun offerParent(item: PlannerEntry) {
        val all = entries.orEmpty()
        val hierarchy=LibraryHierarchy(all)
        var parent = hierarchy.parentOf(item) ?: return
        val seen = hashSetOf<UUID>()
        while (parent.type==EntryType.TASK) {
            if (!seen.add(parent.id) || !parent.achieved(day)) return
            parent = hierarchy.parentOf(parent) ?: return
        }
        val children = parent.directChildren(all)
        if (!parent.fromHeart && children.isNotEmpty() && children.all { it.achieved(day) }) finishPrompt = parent
    }
    var requestedDate by mutableStateOf<LocalDate?>(null)
    var entries by mutableStateOf<List<PlannerEntry>?>(null)
        private set
    var options by mutableStateOf<List<ManagedOption>>(emptyList())
        private set
    var editor by mutableStateOf<EntryEdit?>(null)
        private set
    var decisionId by mutableStateOf<UUID?>(null)
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var day by mutableStateOf(PlannerDay.current())
        private set
    private val courseStore = CourseStore(app)
    var timetable by mutableStateOf<Timetable?>(null)
        private set
    var courseMessage by mutableStateOf<String?>(null)
        private set
    var timetableOpen = false
    private fun canSync() = !busy && entries != null && timetable != null && editor == null &&
        decisionId == null && !timetableOpen && finishPrompt == null
    val sync = SyncController(app, viewModelScope, ::canSync) { commit ->
        if (!canSync()) throw SyncProblem("本机正在编辑，稍后请重试")
        busy = true
        try {
            val data = withContext(Dispatchers.IO) { commit() }
            entries = data.entries
            options = data.options
            timetable = data.timetable
            refreshWidget()
        } finally {
            busy = false
        }
    }

    init {
        dev.local.taskplanner.sync.Maintenance.live = true
        dev.local.taskplanner.sync.Maintenance.schedule(app)
        sync.capture()
        load()
        viewModelScope.launch {
            while (isActive) {
                delay(30_000)
                sync.schedule(0)
                if (canSync()) sync.capture()
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(15_000)
                refreshDay()
            }
        }
    }

    override fun onCleared() {
        dev.local.taskplanner.sync.Maintenance.live = false
        super.onCleared()
    }

    private var courseDay: LocalDate? = null

    private suspend fun refreshCourses(next: Timetable? = null) {
        val date = LocalDate.now()
        val (table, updated) = withContext(Dispatchers.IO) { courseStore.refresh(next,date) }
        if (updated != null) entries = updated
        timetable = table
        courseDay = date
        courseMessage = null
    }

    fun loadTimetable() = update("课表读取失败，请重试。", false) {
        refreshCourses()
    }

    fun saveTimetable(next: Timetable, onSaved: () -> Unit = {}) = update("课表保存失败，请重试。") {
        refreshCourses(next)
        onSaved()
    }

    fun importCourses(uri: Uri, termId: String = "main") = update("导入失败，请选择有效的 XLS 课表。") {
        val before = timetable ?: return@update
        courseMessage = null
        var uncertain=0
        val next = try {
            withContext(Dispatchers.IO) {
                val courses = requireNotNull(app.contentResolver.openInputStream(uri)).use { importTimetable(it) }
                uncertain=courses.count { it.details.startsWith(dev.local.taskplanner.course.CHECK_IMPORT) }
                before.importCourses(courses.map { it.copy(termId = termId) })
            }
        } catch (invalid: IllegalArgumentException) {
            courseMessage = invalid.message ?: "无法识别课表"
            return@update
        }
        refreshCourses(next)
        val count = next.courses.size - before.courses.size
        courseMessage = if (count == 0) "这些课程已导入" else "已添加 $count 个课程时段，请核对学期和小节数"
        if(uncertain>0) courseMessage="$courseMessage。${uncertain} 条格式未识别，保留原文并暂按全周，请长按核对。"
    }

    fun toggleCourse(key: String) {
        val current = timetable ?: return
        saveTimetable(current.toggle(key, LocalDate.now()))
    }

    fun load() = update("无法读取条目，请重试。") {
        try {
            refreshCourses()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            courseMessage = "课表读取失败，请重试"
        }
        val (savedEntries, savedOptions) = withContext(Dispatchers.IO) {
            val records = IdeaReminders.sync(app)
            EntryStore(app).use { store ->
                val archived = dueForArchive(records, PlannerDay.current())
                store.saveAll(archived)
                replaceEntries(records, archived) to store.options()
            }
        }
        options = savedOptions
        entries = savedEntries
    }

    fun openEditor(existing: PlannerEntry? = null) {
        error = null
        editor = EntryEdit(existing)
    }

    fun capture(text:String) { editor=EntryEdit(null,shared=text) }

    fun openLibraryEditor(entry: PlannerEntry) {
        error = null
        editor = EntryEdit(entry, fullEdit = true)
    }

    fun selectTab(tab: AppDestination) {
        libraryParentId = null
        destination = tab
    }

    fun showChildren(parent: PlannerEntry?) {
        libraryParentId = parent?.id
    }

    fun addChild(parent: PlannerEntry) {
        if (parent.type !in listOf(EntryType.GOAL,EntryType.PROJECT) || parent.inInbox || parent.isArchived) return
        error = null
        editor = EntryEdit(null, parent = parent)
    }

    fun addIdea() {
        error = null
        editor = EntryEdit(null, newIdea = true)
    }

    fun decide(entry: PlannerEntry) {
        error = null
        if (entry.activeIdea) decisionId = entry.id else openLibraryEditor(entry)
    }

    fun convert(idea: PlannerEntry, target: EntryType) {
        error = null
        editor = EntryEdit(idea.conversionDraft(target), converting = idea)
    }

    fun changeIdea(idea: PlannerEntry, close: Boolean = true) = update("保存构想失败，请重试。") {
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, listOf(idea)) }
        if (close) decisionId = null
    }

    fun returnToCandidates(entry: PlannerEntry) = update("退回候选失败，请重试。") {
        val candidate = entry.asCandidate(entries.orEmpty())
        val archived = entry.archiveAs("退回候选", candidate.id)
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, entries.orEmpty().archiveBranch(entry,archived,day) + candidate) }
        destination = AppDestination.Ideas
        decisionId = candidate.id
        closeEditor()
    }

    fun editSchedule(date: LocalDate, entry: PlannerEntry?) {
        error = null
        editor = EntryEdit(entry, fullEdit = entry != null, scheduleDate = date)
    }

    fun closeEditor() {
        error = null
        editor = null
    }

    fun save(entry: PlannerEntry, openIndex:Int?=null) = update("保存失败，请重试。") {
        val source = editor?.converting
        val changes = if (source == null) listOf(entry) else listOf(
            source.archiveAs("转为${entry.type.label}", entry.id), entry,
        )
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, changes) }
        if (openIndex!=null) {
            val saved = entries.orEmpty().first { it.id==entry.id }
            val childId = saved.progress(day).marked[openIndex]?.taskId
            entries.orEmpty().find { it.id.toString()==childId }?.let {
                openLibraryEditor(it)
                return@update
            }
        }
        if (source != null) decisionId = null
        val followEntry = destination != AppDestination.Planning && (source != null || editor?.existing?.inInbox != false ||
            (editor?.fullEdit == true && !entry.isArchived && destination != AppDestination.FilteredViews &&
                (destination != AppDestination.Schedule || editor?.existing?.type != entry.type)))
        if (entry.returnAt != null) {
            selectTab(AppDestination.Ideas)
        } else if (entry.inInbox) {
            selectTab(AppDestination.Inbox)
        } else if (followEntry) {
            val hierarchy = LibraryHierarchy(entries.orEmpty())
            destination = hierarchy.rootOf(entry).type.destination
            showChildren(hierarchy.parentOf(entry))
        }
        if (destination == AppDestination.Schedule) {
            val selected = editor?.scheduleDate
            val blocks = entry.timeBlocks()
            val stillOnPage = selected != null && blocks.any { it.overlaps(selected) }
            if (!stillOnPage) requestedDate = blocks.minOfOrNull { it.plannedStartAtEpochMillis }
                ?.localDate()
        }
        closeEditor()
    }

    fun changeSubtask(id: UUID, index: Int, longPress: Boolean) = update("保存子任务状态失败，请重试。") {
        val entry = entries.orEmpty().firstOrNull { it.id == id && !it.inInbox && !it.isArchived } ?: return@update
        val now = PlannerDay.current()
        if(entry.fromHeart) {
            if(index!=0 || longPress) return@update
            val changed=entry.toggleProjectDay(now)
            withContext(Dispatchers.IO) { EntryStore(app).use { it.save(changed) } }
            entries=replaceEntries(entries.orEmpty(),listOf(changed))
            return@update
        }
        val previous = entry.progress(now)
        if (index !in 0 until previous.count) return@update
        val current = previous.marked[index]?.status ?: SubtaskStatus.OPEN
        if (current == SubtaskStatus.STOPPED || (longPress && current == SubtaskStatus.WAITING)) return@update
        val part = previous.marked[index] ?: SubtaskProgress()
        if (!longPress && current == SubtaskStatus.OPEN && part.depends != null &&
            previous.marked[part.depends]?.status != SubtaskStatus.DONE) {
            android.widget.Toast.makeText(app,"请先完成子任务 ${part.depends + 1}",android.widget.Toast.LENGTH_SHORT).show()
            return@update
        }
        val next = when {
            longPress -> part.copy(status = SubtaskStatus.WAITING, completedOn = null, completedAt = null)
            current == SubtaskStatus.OPEN -> part.copy(status = SubtaskStatus.DONE, completedOn = now.key, completedAt = System.currentTimeMillis())
            else -> part.reset()
        }
        val progress = previous.change(index, next, now)
        val properties = entry.properties.toMutableMap()
        properties[EntryField.SUBTASK_PROGRESS] = progress.encode()
        properties[EntryField.TOUCHED]=System.currentTimeMillis().toString()
        if (entry.type == EntryType.ROUTINE) {
            properties[EntryField.ROUTINE_LOG] = Routine(properties).record(LocalDate.now(), if (progress.finished) "完成" else "")
        }
        val changed = entry.copy(properties = properties)
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app,listOf(changed)) }
        if(next.status==SubtaskStatus.DONE) {
            val ready=progress.marked.filterValues { it.depends==index && it.status in listOf(SubtaskStatus.OPEN,SubtaskStatus.WAITING) }
            if(ready.isNotEmpty()) android.widget.Toast.makeText(app,"前置已完成 · "+ready.map { (i,s)->s.name.ifBlank{"子任务 ${i+1}"} }.joinToString(),android.widget.Toast.LENGTH_LONG).show()
        }
        val saved = entries.orEmpty().first { it.id==id }
        if (saved.progress(now).finished) {
            if (changed.type == EntryType.PROJECT && changed.directChildren(entries.orEmpty()).none {
                    !it.isArchived && !it.achieved(now) }) finishPrompt = saved
            else offerParent(saved)
        }
    }

    fun refreshDay() {
        val now = PlannerDay.current()
        day = now
        if (busy) return
        val refreshCoursesToday = timetable != null && courseDay != now.start.localDate()
        val instant = System.currentTimeMillis()
        if (entries.orEmpty().any { (it.returnAt ?: Long.MAX_VALUE) <= instant || it.activeIdea && it.stage == IdeaStage.PLAN && (it.planTime ?: Long.MAX_VALUE) <= instant }) {
            update("更新计划失败，下次将重试。") {
                entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app) }
            }
            return
        }
        val openedId = editor?.existing?.id ?: editor?.parent?.id
        val due = dueForArchive(entries.orEmpty(), now,openedId)
        if (due.isEmpty() && !refreshCoursesToday) return
        update("自动归档失败，下次将重试。") {
            if (due.isNotEmpty()) {
                withContext(Dispatchers.IO) { EntryStore(app).use { it.saveAll(due) } }
                entries = replaceEntries(entries.orEmpty(), due)
            }
            if (refreshCoursesToday) refreshCourses()
        }
    }

    private fun dueForArchive(list: List<PlannerEntry>, today: PlannerDay,editing:UUID?=null): List<PlannerEntry> {
        return list.available().flatMap { entry ->
            val archived=entry.afterDay(today)
            when {
                archived==entry -> emptyList()
                !archived.isArchived -> listOf(archived)
                else -> list.archiveBranch(entry,archived,today).takeUnless { group->group.any { it.id==editing } }.orEmpty()
            }
        }
    }

    fun restore(entry: PlannerEntry) = update("恢复失败，请重试") {
        if (!entry.isArchived) return@update
        val active = entry.reopened()
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, entries.orEmpty().restoreBranch(entry)) }
        val tree = LibraryHierarchy(entries.orEmpty())
        selectTab(tree.rootOf(active).type.destination)
        showChildren(tree.parentOf(active))
        requestedDate = if (active.type == EntryType.EVENT) active.timeBlocks().firstOrNull()?.plannedStartAtEpochMillis?.localDate() else null
        closeEditor()
    }

    fun finishGroup(entry: PlannerEntry) = update("完成失败，请重试") {
        if (entry.type.childType == null || entry.isArchived || entry.inInbox) return@update
        val all = entries.orEmpty()
        val original=all.single { it.id==entry.id }
        check(original==entry || (entry.fromHeart && original.type==entry.type && editor?.existing==original))
        val children = entry.descendants(all)
        check(children.all { it.achieved(day) })
        val changes = all.archiveBranch(entry,entry.archiveAs("已完成"),day)
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, changes) }
        offerParent(entry)
        closeEditor()
    }

    private fun replaceEntries(list: List<PlannerEntry>, changed: List<PlannerEntry>): List<PlannerEntry> {
        val byId = changed.associateBy { it.id }
        return list.map { byId[it.id] ?: it }
    }

    fun delete(id: UUID) = update("删除失败，请重试。", false) {
        val entry = entries.orEmpty().firstOrNull { it.id == id } ?: return@update
        if (!entry.isArchived && !entry.inInbox && entry.type == EntryType.IDEA) return@update
        entries = withContext(Dispatchers.IO) { EntryStore(app).use { it.deleteEntries(listOf(entry)) }; IdeaReminders.sync(app) }
        closeEditor()
    }

    fun cancelTask(id: UUID) = update("取消计划失败，请重试。") {
        val task = entries.orEmpty().firstOrNull {
            it.id == id && it.type == EntryType.TASK && !it.inInbox && !it.isArchived
        } ?: return@update
        val archived = task.archiveAs("取消计划（失败）")
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app, entries.orEmpty().archiveBranch(task,archived,day)) }
        closeEditor()
    }

    fun addOption(kind: OptionKind, name: String) = changeOptions { it.addOption(ManagedOption.create(kind, name)) }

    fun extra(key:String,value:String?,done:()->Unit={}) {
        val table=timetable ?: return
        saveTimetable(table.copy(extras=if(value==null) table.extras-key else table.extras+(key to value)),done)
    }

    fun renameOption(option: ManagedOption, name: String) = changeOptions { it.renameOption(option.id, name) }

    fun removeOption(option: ManagedOption) = changeOptions { it.removeOption(option.id) }

    private fun changeOptions(change: (EntryStore) -> Unit) = update("保存选项失败，请重试。") {
        options = withContext(Dispatchers.IO) {
            EntryStore(app).use {
                change(it)
                it.options()
            }
        }
    }

    fun deleteBatch(rows: List<PlannerEntry>) = update("批量删除失败",false) {
        entries = withContext(Dispatchers.IO) {
            EntryStore(app).use { it.deleteEntries(rows) }
            IdeaReminders.sync(app)
        }
    }

    fun batch(changes: List<PlannerEntry>) = update("批量修改失败") {
        entries = withContext(Dispatchers.IO) { IdeaReminders.sync(app,changes) }
    }

    private var previous: Pair<PlannerData,PlannerData>? = null
    var canUndo by mutableStateOf(false)
        private set
    private fun snapshot(): PlannerData? { return PlannerData(entries ?: return null, options, timetable ?: return null) }
    fun undo() = update("数据已发生变化，无法撤销",false) {
        val (old, expected) = previous ?: return@update
        require(snapshot() == expected)
        entries = withContext(Dispatchers.IO) {
            synchronized(IdeaReminders) {
                EntryStore(app).use { store ->
                    store.transaction {
                        check(store.entries() == expected.entries && store.options() == expected.options &&
                            courseStore.read(store) == expected.timetable)
                        val before = expected.records()
                        val after = old.records()
                        store.markChanged((before.keys + after.keys).filter { before[it] != after[it] })
                        store.applySnapshot(old.entries,old.options,expected.entries,expected.options)
                        store.setSyncValue("timetable",old.timetable.toJson().toString())
                    }
                }
                IdeaReminders.sync(app)
            }
        }
        options = old.options
        timetable = old.timetable
        finishPrompt = null
    }

    private fun refreshWidget() {
        viewModelScope.launch(Dispatchers.IO) { runCatching { dev.local.taskplanner.PlannerWidget.refresh(app) } }
    }
    private fun update(message: String, undoable: Boolean = true, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                val old = snapshot()
                action()
                val current = snapshot()
                if (old != current) {
                    refreshWidget()
                    if (old != null && old.timetable != current?.timetable) viewModelScope.launch(Dispatchers.IO) {
                        runCatching { IdeaReminders.sync(app) }
                            .onFailure { Log.w("TaskPlanner","Could not refresh course reminders",it) }
                    }
                    previous = if (undoable && old != null && current != null) old to current else null
                    canUndo = previous != null
                    val pending = previous
                    if (pending != null) viewModelScope.launch {
                        delay(10_000)
                        if (previous === pending) { canUndo = false; previous = null }
                    }
                }
                if (entries != null && timetable != null) sync.capture()
                sync.schedule()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e("TaskPlanner", message, failure)
                error = message
            } finally {
                busy = false
            }
        }
    }
}
