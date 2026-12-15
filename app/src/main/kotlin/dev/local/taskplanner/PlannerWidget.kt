package dev.local.taskplanner

import android.app.*
import android.appwidget.*
import android.content.*
import android.os.Build
import android.widget.RemoteViews
import dev.local.taskplanner.course.CourseStore
import dev.local.taskplanner.entry.*
import kotlin.concurrent.thread

class PlannerWidget:AppWidgetProvider() {
    override fun onUpdate(context:Context, manager:AppWidgetManager, ids:IntArray) {
        val pending=goAsync()
        thread { try { refresh(context) } finally { pending.finish() } }
    }
    companion object {
        const val ADD="dev.local.taskplanner.COLLECT"
        fun quick(context:Context,enabled:Boolean) {
            val n=context.getSystemService(NotificationManager::class.java)
            if(!enabled) {n.cancel(502);return}
            val b=if(Build.VERSION.SDK_INT>=26) {
                n.createNotificationChannel(NotificationChannel("capture","快速收集",NotificationManager.IMPORTANCE_LOW))
                Notification.Builder(context,"capture")
            } else @Suppress("DEPRECATION") Notification.Builder(context)
            n.notify(502,b.setSmallIcon(android.R.drawable.ic_input_add).setContentTitle("＋ 收集到收集箱")
                .setContentIntent(intent(context,true)).setOngoing(true).setOnlyAlertOnce(true).build())
        }
        private fun intent(c:Context,add:Boolean)=PendingIntent.getActivity(c,if(add) 302 else 301,
            Intent(c,MainActivity::class.java).setAction(if(add) ADD else "dev.local.taskplanner.SHOW")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE)
        @Synchronized fun refresh(context:Context) {
            val manager=AppWidgetManager.getInstance(context)
            val ids=manager.getAppWidgetIds(ComponentName(context,PlannerWidget::class.java))
            if(ids.isEmpty()) return
            val view=RemoteViews(context.packageName,R.layout.planner_widget)
            val locked=context.getSharedPreferences("planner-sync",0).getBoolean("device-lock",false)
            val message=if(locked) "已锁定 · 打开应用查看" else runCatching {
                val now=System.currentTimeMillis()
                val day=PlannerDay.current(now)
                val all=EntryStore(context).use { it.entries() }
                val table=CourseStore(context).read()
                val rows=scheduleFor(now.localDate(),all,table).filter { it.end>now }.take(4).map { it.time+"  "+it.title }
                val tasks=EntryFilter.TODAY.applyTo(all,"",now).filterNot { it.onHold(all) }.take(5).map { "□  "+it.title }
                val n=table.assignmentsOn(day.start.localDate()).count { it.key !in table.completed }
                (rows+tasks+if(n>0) listOf("复习与作业  $n 项") else emptyList()).joinToString("\n").ifBlank{"今天暂无安排"}
            }.getOrDefault("打开应用查看")
            view.setTextViewText(R.id.widget_rows,message)
            view.setOnClickPendingIntent(R.id.widget_rows,intent(context,false))
            view.setOnClickPendingIntent(R.id.widget_add,intent(context,true))
            manager.updateAppWidget(ids,view)
        }
    }
}
