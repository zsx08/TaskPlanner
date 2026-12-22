package dev.local.taskplanner.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

internal object Maintenance {
    private val syncing = AtomicBoolean(false)
    val isSyncing get() = syncing.get()

    // Acquire and release inside the same coroutine, including cancellation and
    // early returns from the background worker.
    inline fun trySync(action: () -> Unit): Boolean {
        if (!syncing.compareAndSet(false,true)) return false
        try {
            action()
            return true
        } finally {
            syncing.set(false)
        }
    }
    @Volatile var live = false
    fun schedule(context: Context) {
        val prefs = context.getSharedPreferences("planner-sync",0)
        val jobs = context.getSystemService(JobScheduler::class.java)
        val sync = prefs.getBoolean("auto",false)
        val backup = prefs.getBoolean("autoBackup",true)
        if (!sync && !backup) { jobs.cancel(341); return }
        val period = if (sync) 30 * 60_000L else 12 * 3600_000L
        if (jobs.getPendingJob(341)?.intervalMillis == period) return
        jobs.schedule(JobInfo.Builder(341, ComponentName(context, PlannerJob::class.java))
            .setPersisted(true).setPeriodic(period).build())
    }
}

class PlannerJob : JobService() {
    private var task: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        task = CoroutineScope(Dispatchers.Main).launch {
            try {
                withContext(Dispatchers.IO) { maintain() }
            } finally {
                if (isActive) jobFinished(params,false)
            }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        return false
    }
    private suspend fun maintain() {
        if (!Maintenance.live) Maintenance.trySync { runMaintenance() }
    }

    private suspend fun runMaintenance() {
        if (Maintenance.live) return
        val prefs = getSharedPreferences("planner-sync",0)
        try {
            if (prefs.getBoolean("autoBackup",true)) History(this).capture()
            if (!prefs.getBoolean("auto",false) || Maintenance.live) return
            checkNetwork(this,prefs.getBoolean("wifi",false))
            val key = DataKey.load(this) ?: return
            val local = LocalReplica(this)
            val cloud = Nutstore(this)
            val uid = cloud.user ?: return
            val previous = local.last(uid)
            val session = cloud.session(key)
            val remote = session.fetch(previous)
            val (plan, result) = local.plan(previous, remote, uid)
            val (records, edits) = result
            currentCoroutineContext().ensureActive()
            if (Maintenance.live || !prefs.getBoolean("auto",false)) return
            records.toData()
            val next = session.publish(remote,records,previous.head != remote.head, edits)
            currentCoroutineContext().ensureActive()
            synchronized(dev.local.taskplanner.entry.IdeaReminders) {
                if (Maintenance.live) return
                if (plan.local != next.records || previous.head != next.head) local.apply(plan,next,key)
                dev.local.taskplanner.PlannerWidget.refresh(this)
                recordSync(this,"后台同步完成")
                prefs.edit().putLong("last",System.currentTimeMillis()).remove("background").apply()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            recordSync(this,"后台维护未完成 · "+((e as? SyncProblem)?.detail ?: e.javaClass.simpleName))
            prefs.edit().putString("background","后台维护未完成，请检查网络及授权").apply()
        }
    }
}

@Synchronized internal fun recordSync(context:Context,message:String) {
    val p=context.getSharedPreferences("planner-sync",0)
    val line=java.time.LocalDateTime.now().withNano(0).toString().replace("T"," ")+"  "+message
    p.edit().putString("sync-history",(listOf(line)+p.getString("sync-history","").orEmpty().lines()).take(30).joinToString("\n")).apply()
}

internal fun checkNetwork(context: Context, wifiOnly: Boolean) {
    val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
    val network = manager.getNetworkCapabilities(manager.activeNetwork)
    if (network == null || !network.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET))
        throw SyncProblem("当前离线，已保留本机修改")
    if (wifiOnly && !network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
        throw SyncProblem("正在等待 Wi-Fi")
}
