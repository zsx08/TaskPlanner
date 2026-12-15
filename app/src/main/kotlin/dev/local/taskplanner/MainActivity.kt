package dev.local.taskplanner

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import dev.local.taskplanner.entry.SystemColors
import android.content.Intent
import dev.local.taskplanner.entry.IdeaReminders
import dev.local.taskplanner.navigation.AppDestination
import java.util.UUID
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import dev.local.taskplanner.navigation.PlannerState
import dev.local.taskplanner.navigation.TaskPlannerApp

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background

class MainActivity : ComponentActivity() {
    internal val appLock by lazy { PlannerLock(this) }
    private val planner by viewModels<PlannerState>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.local.taskplanner.entry.loadAppearance(getSharedPreferences("board",0))
        if (savedInstanceState == null) openReminder(intent)
        appLock.protect()
        if(android.os.Build.VERSION.SDK_INT>=25) lifecycleScope.launch(Dispatchers.IO) {
            val context = applicationContext
            try {
                context.getSystemService(android.content.pm.ShortcutManager::class.java).dynamicShortcuts=listOf(
                    android.content.pm.ShortcutInfo.Builder(context,"collect").setShortLabel("快速收集")
                        .setIcon(android.graphics.drawable.Icon.createWithResource(context,android.R.drawable.ic_input_add))
                        .setIntent(Intent(context,MainActivity::class.java).setAction(PlannerWidget.ADD)).build())
            } catch (e: RuntimeException) {
                android.util.Log.w("TaskPlanner", "Shortcut update unavailable", e)
            }
        }
        setContent {
            SystemColors()
            val state = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            if (appLock.locked) {
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.fillMaxSize().background(dev.local.taskplanner.entry.Paper),
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    dev.local.taskplanner.entry.EntryButton("验证身份并解锁",appLock::unlock,filled = true)
                }
            } else state.SaveableStateProvider("planner") { TaskPlannerApp(planner) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openReminder(intent)
    }

    private fun openReminder(intent: Intent) {
        if(intent.action==PlannerWidget.ADD || intent.action==Intent.ACTION_SEND) {
            if(planner.editor!=null) {
                android.widget.Toast.makeText(this,"请先完成当前编辑后再收集",android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            planner.sync.page=false
            planner.decisionId=null
            planner.selectTab(AppDestination.Inbox)
            planner.capture(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.take(12000)?.toString().orEmpty())
            return
        }
        val id = intent.getStringExtra(IdeaReminders.OPEN_IDEA) ?: return
        planner.decisionId = runCatching { UUID.fromString(id) }.getOrNull()
        planner.destination = AppDestination.Ideas
    }

    override fun onResume() {
        super.onResume()
        planner.refreshDay()
        planner.sync.onOpen()
    }
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            planner.sync.onBackground()
            appLock.stop()
        }
    }
}
