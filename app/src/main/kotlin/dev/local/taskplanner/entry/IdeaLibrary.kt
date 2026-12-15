package dev.local.taskplanner.entry

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.navigation.PlannerState

@Composable
internal fun PlanNotificationPermission(entries: List<PlannerEntry>) {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val permission = Manifest.permission.POST_NOTIFICATIONS
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val hasPlans = entries.any { it.activeIdea && it.stage == IdeaStage.PLAN ||
        it.properties.keys.any { f -> f in listOf(EntryField.DDL_ALERT,EntryField.ROUTINE_ALERT,EntryField.SLOT_ALERT,EntryField.CUSTOM_ALERT) } ||
        it.progress(PlannerDay.current()).marked.values.any { p -> p.remind!=null } }
    LaunchedEffect(hasPlans) {
        if (hasPlans && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            val prefs = context.getSharedPreferences("idea_reminders", 0)
            if (!prefs.getBoolean("requested", false)) {
                prefs.edit().putBoolean("requested", true).apply()
                launcher.launch(permission)
            }
        }
    }
}

@Composable
private fun ReminderSettings() {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
    val uri = Uri.parse("package:${context.packageName}")
    key(refresh) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) {
            EntryButton("开启计划通知", { settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) })
        } else if (Build.VERSION.SDK_INT >= 31 && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri)
            EntryButton("允许准时提醒", {
                try {
                    settings.launch(intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                }
            })
        }
    }
}

@Composable
internal fun EntryLinks(entry: PlannerEntry, entries: List<PlannerEntry>) {
    val fields = entry.properties
    for (field in listOf(SOURCE_ID, RESULT_ID)) {
        val id = fields[field] ?: continue
        val linked = entries.firstOrNull { it.id.toString() == id }
        val label = if (linked == null) "已删除" else "${linked.type.label} · ${linked.title}"
        EntryText("${field.label}  $label", size = 14, color = EntryAccent)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IdeaLibrary(entries: List<PlannerEntry>, planner: PlannerState) {
    var filter by rememberSaveable(entries.count { it.returnAt!=null }) { mutableStateOf("全部") }
    val parked=entries.filter { it.parked(System.currentTimeMillis()) }.sortedBy { it.returnAt }
    val temporary=if(filter=="全部" || filter=="暂回") parked else emptyList()
    val ideas = entries.filter { it.activeIdea }
    val visible = ideas.filter { filter == "全部" || it.stage.label == filter }
        .sortedWith(compareByDescending<PlannerEntry> { it.returned }
        .thenBy { if (it.stage == IdeaStage.PLAN) it.planTime else Long.MAX_VALUE })
    val layout = LocalPlannerLayout.current
    Column(Modifier.fillMaxSize()) {
        MorningHeader("想法库", "共 ${ideas.size+parked.size} 条") {
            EntryButton("＋", { filter = "全部"; planner.addIdea() }, filled = true, enabled = !planner.busy)
        }
        LazyRow(contentPadding = PaddingValues(horizontal = layout.gutter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf("全部","暂回") + IdeaStage.entries.map { it.label }) { label ->
                EntryButton(label, { filter = label }, filled = filter == label)
            }
            if (ideas.any { it.stage == IdeaStage.PLAN }) item { ReminderSettings() }
        }
        EntryText("点按决策，长按编辑", size = 13, color = EntryMuted, modifier = Modifier.padding(horizontal = layout.gutter, vertical = 12.dp))
        planner.error?.let { EntryText(it, color = EntryDanger) }
        key(filter) {
            if (visible.isEmpty() && temporary.isEmpty()) EmptyMessage("暂无构想")
            LazyVerticalGrid(GridCells.Fixed(layout.gridColumns), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = layout.gutter, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(layout.gap), horizontalArrangement = Arrangement.spacedBy(layout.gap)) {
                items(temporary,key={it.id.toString()}) { item ->
                    Column(Modifier.fillMaxWidth().paperCard(Sky).padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        EntryText("暂回 · "+item.type.label,14,Sky,true)
                        EntryText(item.title,17,bold=true)
                        EntryText("${item.returnAt?.ideaTime()} 自动恢复",14,EntryMuted)
                        EntryButton("提前恢复",{planner.batch(listOf(item.resumeEntry()))},enabled=!planner.busy)
                    }
                }
                items(visible, key = { it.id.toString() }) { idea ->
                    Column(Modifier.fillMaxWidth().paperCard(Wash.IDEA.ink).combinedClickable(enabled = !planner.busy,
                        onClick = { planner.decide(idea) }, onLongClick = { planner.openLibraryEditor(idea) },
                        onLongClickLabel = "编辑构想").padding(horizontal = 16.dp, vertical = if(look.compact) 7.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val tint = when (idea.stage) {
                            IdeaStage.IDEA -> Wash.IDEA.ink
                            IdeaStage.CANDIDATE -> EntryAccent
                            IdeaStage.PLAN -> Sky
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Glyph(if (idea.stage == IdeaStage.PLAN) Mark.Clock else Mark.Idea, 18.dp, tint)
                            EntryText(idea.stage.label, 14, tint, bold = true)
                            if (idea.returned) EntryText("计划到期", 13, color = EntryDanger, bold = true)
                        }
                        EntryText(idea.title, size = 17, bold = true)
                        val area = planner.options.firstOrNull { it.id == idea.properties[AREA] }?.label
                        val will = idea.properties[WILLINGNESS]?.let { "意愿$it" }
                        if (area != null || will != null) EntryText(listOfNotNull(area, will).joinToString(" · "), 14, color = EntryMuted)
                        if (idea.stage == IdeaStage.PLAN) idea.planTime?.let {
                            EntryText("${it.ideaTime()} 回到候选", 14, color = Sky)
                        }
                        idea.properties[START_CONDITION]?.let { EntryText("启动条件  $it", 14, color = EntryMuted) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DecisionPanel(entries: List<PlannerEntry>, decide: (PlannerEntry) -> Unit, modifier: Modifier,
    reorder:((List<String>)->Unit)?,open:(PlannerEntry)->Unit) {
    if (entries.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(true) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
    EntryText("待决策（${entries.size}）" + if (expanded) " ▴" else " ▾", 14, bold = true, color = EntryDanger,
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 8.dp))
    if (expanded) BoardList(entries,modifier,{ it.id.toString() },reorder) { entry,width ->
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { open(entry) }.padding(vertical = 5.dp)) {
                EntryText(entry.title, 14, bold = true)
                EntryText("计划到期 · 已回到候选", 12, color = EntryDanger)
            }
            EntryButton("决策",{decide(entry)},Modifier.onSizeChanged { width(it.width) })
        }
    }
}
