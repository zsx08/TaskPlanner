package dev.local.taskplanner.navigation

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import dev.local.taskplanner.entry.FormSurface
import dev.local.taskplanner.entry.Paper
import dev.local.taskplanner.entry.look
import dev.local.taskplanner.entry.LocalPlannerLayout
import dev.local.taskplanner.entry.PlannerLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.course.TimetablePage
import dev.local.taskplanner.entry.EntryButton
import dev.local.taskplanner.entry.ordered
import dev.local.taskplanner.entry.EntryEditor
import dev.local.taskplanner.entry.EntryList
import dev.local.taskplanner.entry.LibraryList
import dev.local.taskplanner.entry.EntryText
import dev.local.taskplanner.entry.FilteredView
import dev.local.taskplanner.entry.OptionManagement
import dev.local.taskplanner.entry.PlannerBoard
import dev.local.taskplanner.entry.SchedulePage
import dev.local.taskplanner.entry.isArchived
import dev.local.taskplanner.entry.activeIdea
import dev.local.taskplanner.entry.IdeaLibrary
import dev.local.taskplanner.entry.IdeaDecision
import dev.local.taskplanner.entry.PlanNotificationPermission
import dev.local.taskplanner.sync.SyncPage
import androidx.compose.runtime.DisposableEffect

@Composable
internal fun TaskPlannerApp(planner: PlannerState) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Paper)) {
        val layout = remember(maxWidth, maxHeight) { PlannerLayout(maxWidth, maxHeight) }
        CompositionLocalProvider(LocalPlannerLayout provides layout) {
            PlannerScreens(planner)
        }
    }
}

@Composable
private fun PlannerScreens(planner: PlannerState) {
    val current = planner.destination
    var lastLibrary by rememberSaveable { mutableStateOf(AppDestination.Tasks) }
    LaunchedEffect(current) { if (current in libraries) lastLibrary = current }
    val screenState = rememberSaveableStateHolder()
    val editor = planner.editor
    val entries = planner.entries
    val context = androidx.compose.ui.platform.LocalContext.current
    val prompt = planner.finishPrompt
    DisposableEffect(prompt) {
        val dialog = prompt?.let {
            android.app.AlertDialog.Builder(context)
                .setTitle("完成${it.type.label}「${it.title}」？")
                .setMessage("确认后将一并归档已完成的下属任务。")
                .setNegativeButton("暂不完成") { _, _ -> planner.finishPrompt = null }
                .setPositiveButton("完成并归档") { _, _ -> planner.finishPrompt = null; planner.finishGroup(it) }
                .setOnCancelListener { planner.finishPrompt = null }.show()
        }
        onDispose { dialog?.dismiss() }
    }
    PlanNotificationPermission(entries.orEmpty())
    var showTimetable by rememberSaveable { mutableStateOf(false) }

    if (current == AppDestination.Mine && showTimetable) {
        DisposableEffect(planner) {
            planner.timetableOpen = true
            onDispose { planner.timetableOpen = false }
        }
        TimetablePage(planner) { showTimetable = false }
        return
    }

    if (editor != null) {
        FormSurface {
            key(editor.existing?.id) {
                EntryEditor(
                    existing = editor.existing, entries = entries.orEmpty(), options = planner.options, saving = planner.busy,
                    fullEdit = editor.fullEdit,
                    shared = editor.shared,
                    timetable = planner.timetable,
                    initialType = editor.initialType,
                    parent = editor.parent, onCancelTask = planner::cancelTask,
                    scheduleDate = editor.scheduleDate,
                    newIdea = editor.newIdea, converting = editor.converting != null, onReturn = planner::returnToCandidates,
                    error = planner.error, onClose = planner::closeEditor, onDelete = planner::delete,
                    onSave = { planner.save(it) }, onSaveAndOpen = planner::save,
                    onRestore = planner::restore, onFinishGroup = planner::finishGroup,
                )
            }
        }
        return
    }

    val decision = entries?.firstOrNull { it.id == planner.decisionId && it.activeIdea }
    if (decision != null) {
        FormSurface { key(decision.id) { IdeaDecision(decision, planner) } }
        return
    }

    val reveal = remember(current) { Animatable(if (look.motion) .88f else 1f) }
    if (planner.sync.page) {
        SyncPage(planner.sync)
        return
    }
    LaunchedEffect(current,look.motion) {
        if(look.motion) {
            reveal.animateTo(1f, tween(155))
        } else reveal.snapTo(1f)
    }
    Column(Modifier.fillMaxSize().background(Paper)) {
        Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { alpha = reveal.value }) {
            screenState.SaveableStateProvider(current.name) {
                when {
                    entries == null -> Column(Modifier.padding(16.dp)) {
                        EntryText(planner.error ?: "正在读取条目…")
                        if (planner.error != null) EntryButton("重试", planner::load)
                    }
                    current == AppDestination.Views -> PlannerBoard(
                        planner.sync, planner, entries, planner.day, planner.busy, planner.error,
                        timetable = planner.timetable, onCourse = planner::toggleCourse,
                        onDecision = planner::decide,
                        onAdd = { planner.openEditor() }, onOpen = planner::openEditor, onSubtask = planner::changeSubtask,
                    )
                    current == AppDestination.Schedule -> SchedulePage(planner, entries)
                    current == AppDestination.Planning -> dev.local.taskplanner.entry.TimePlanner(planner, entries)
                    current in libraries -> Column(Modifier.fillMaxSize()) {
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = LocalPlannerLayout.current.gutter, vertical = 6.dp),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                            libraries.forEach { tab ->
                                EntryButton(stringResource(tab.titleRes), { planner.selectTab(tab) },
                                    Modifier.weight(1f), filled = current == tab, color = dev.local.taskplanner.entry.sectionWash(stringResource(tab.titleRes)).ink)
                            }
                        }
                        LibraryList(entries, planner)
                    }
                    current == AppDestination.FilteredViews -> FilteredView(
                        planner = planner,
                        entries = entries, options = planner.options,
                        onOpen = { entry ->
                            if (entry.inInbox) planner.openEditor(entry) else planner.decide(entry)
                        },
                    )
                    current == AppDestination.Ideas -> IdeaLibrary(entries, planner)
                    current == AppDestination.Inbox -> EntryList(
                        title = stringResource(current.titleRes), entries = entries.filter { it.inInbox }.ordered(), planner = planner,
                        onAdd = { planner.openEditor() }, onOpen = planner::openEditor,
                    )
                    current == AppDestination.Archive -> dev.local.taskplanner.entry.ArchivePage(entries, planner::openLibraryEditor)
                    current == AppDestination.Mine -> OptionManagement(
                        tools = { dev.local.taskplanner.entry.PlannerTools(planner) },
                        onTimetable = { showTimetable = true },
                        onSync = { planner.sync.page = true }, syncStatus = planner.sync.status,
                        options = planner.options, busy = planner.busy, error = planner.error,
                        add = planner::addOption, rename = planner::renameOption, remove = planner::removeOption,
                    )
                    else -> LibraryList(entries, planner)
                }
            }
        }
        if (planner.canUndo) androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            EntryText("已保存", 13)
            EntryButton("撤销上次操作", planner::undo, enabled = !planner.busy && !planner.sync.busy)
        }
        BottomTabBar(selected = current) { planner.selectTab(if (it in libraries) lastLibrary else it) }
    }
}
