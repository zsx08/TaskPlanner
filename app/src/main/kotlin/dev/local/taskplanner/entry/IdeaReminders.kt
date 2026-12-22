package dev.local.taskplanner.entry

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import dev.local.taskplanner.MainActivity
import dev.local.taskplanner.entry.EntryField.*
import kotlin.concurrent.thread

class IdeaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        thread(name = "IdeaAlarm") {
            try {
                IdeaReminders.sync(context.applicationContext)
                dev.local.taskplanner.PlannerWidget.refresh(context.applicationContext)
                if(intent.action==Intent.ACTION_BOOT_COMPLETED) {
                    val prefs=context.getSharedPreferences("planner-sync",0)
                    dev.local.taskplanner.PlannerWidget.quick(context,prefs.getBoolean("quick",false)&&prefs.getBoolean("alerts",true))
                }
            } catch (failure: Exception) {
                Log.e("IdeaAlarm", "Could not process plan reminders", failure)
            } finally {
                pending.finish()
            }
        }
    }
}

internal object IdeaReminders {
    const val OPEN_IDEA = "dev.local.taskplanner.OPEN_IDEA"
    private const val channel = "idea_plans"

    // Serialize the alarm and editor paths so each due plan is claimed only once.
    @Synchronized
    fun sync(context: Context, changes: List<PlannerEntry> = emptyList()): List<PlannerEntry> {
        val now = System.currentTimeMillis()
        val due = mutableListOf<PlannerEntry>()
        val entries = EntryStore(context).use { store ->
            val records = store.entries().asReversed().associateByTo(linkedMapOf()) { it.id }
            val writes = changes.associateByTo(linkedMapOf()) { it.id }
            val previous = records.toMap()
            records.putAll(writes)
            val goals = records.values.filter { it.type==EntryType.GOAL && !it.isArchived && !it.inInbox }.associateBy { it.id.toString() }
            for (record in records.values) {
                val linked = record.withGoalArea(previous[record.id],goals[record.properties[GOAL]])
                val updated = if ((linked.returnAt ?: Long.MAX_VALUE) <= now) linked.resumeEntry() else linked
                if (updated != record) writes[record.id] = updated
                if (!record.activeIdea || record.stage != IdeaStage.PLAN) continue
                val time = record.planTime ?: continue
                if (time > now) continue
                val candidate = record.moveTo(IdeaStage.CANDIDATE)
                val changed = candidate.copy(properties = candidate.properties + (PLAN_DUE to time.toString()))
                writes[record.id] = changed
                due.add(changed)
            }
            for (item in reconcileTasks(previous.values.toList(),writes.values.toList(),now)) {
                if (previous[item.id] != item) writes[item.id] = item
            }
            store.saveAll(writes.values.toList())
            records.putAll(writes)
            records.values.toList().asReversed()
        }
        val next = entries.filter { it.activeIdea && it.stage == IdeaStage.PLAN }.mapNotNull { it.planTime }.minOrNull()
        val resume = entries.mapNotNull { it.returnAt }.minOrNull()
        val regular=runCatching { Alerts.next(context,entries,now) }.onFailure { Log.e("Planner","Reminder unavailable",it) }.getOrNull()
        runCatching { schedule(context, listOfNotNull(next,resume,regular).minOrNull()) }.onFailure { Log.e("IdeaAlarm", "Alarm unavailable", it) }
        val notifications = context.getSystemService(NotificationManager::class.java)
        for (item in changes) {
            if (!item.returned) notifications.cancel(item.id.toString(), 1)
        }
        if (context.getSharedPreferences("planner-sync", 0).getBoolean("alerts", true)) for (item in due) {
            runCatching { notify(context, notifications, item) }.onFailure { Log.w("IdeaAlarm", "Notification unavailable", it) }
        }
        return entries
    }

    private fun schedule(context: Context, time: Long?) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val alarm = PendingIntent.getBroadcast(context, 0, Intent(context, IdeaAlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (time == null) {
            manager.cancel(alarm)
            return
        }
        if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, alarm)
                return
            } catch (_: SecurityException) {
                // Exact-alarm access can be revoked after the check.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, alarm)
    }

    private fun notify(context: Context, manager: NotificationManager, item: PlannerEntry) {
        if (!manager.areNotificationsEnabled()) return
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(OPEN_IDEA, item.id.toString())
        val open = PendingIntent.getActivity(context, item.id.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channel, "计划到期", NotificationManager.IMPORTANCE_HIGH))
            Notification.Builder(context, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        manager.notify(item.id.toString(), 1, builder.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("计划到期，已回到候选").setContentText(item.title)
            .setContentIntent(open).setAutoCancel(true).build())
    }
}
