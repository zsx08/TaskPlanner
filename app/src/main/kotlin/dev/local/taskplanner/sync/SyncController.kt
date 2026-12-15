package dev.local.taskplanner.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.runtime.*
import dev.local.taskplanner.entry.EntryStore
import dev.local.taskplanner.entry.ideaTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException

internal class SyncController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val idle: () -> Boolean,
    private val install: suspend (suspend () -> PlannerData) -> Unit,
) {
    private val prefs = context.getSharedPreferences("planner-sync", 0)
    private val local = LocalReplica(context)
    private val history = History(context)
    var snapshots by mutableStateOf(history.names())
        private set
    var autoBackup by mutableStateOf(prefs.getBoolean("autoBackup", true))
        private set
    var backupProblem by mutableStateOf(false)
        private set

    fun changeBackup(value: Boolean) {
        autoBackup = value
        prefs.edit().putBoolean("autoBackup",value).apply()
        Maintenance.schedule(context)
        if (value) capture()
    }

    fun capture(force: Boolean = false) {
        if (!force && !autoBackup) return
        scope.launch {
            try {
                snapshots = withContext(Dispatchers.IO) { history.capture(force); history.names() }
                backupProblem = false
                if (force) message = "已更新今天的加密备份"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                backupProblem = true
            }
        }
    }

    fun restoreHistory(name: String) = execute {
        preview = withContext(Dispatchers.IO) {
            Preview(local.current(), EmptyCloud, CloudCopy(emptyMap(), history.read(name), null), backup = true)
        }
        choices.clear()
        "请确认历史备份中的变更。本机独有的条目会保留"
    }
    private val cloud = Nutstore(context)
    fun lastSeen(id:String)= (if(id==deviceId) lastTime else prefs.getLong("published-$id",0L))
        .takeIf { it>0 }?.ideaTime() ?: "暂未记录"
    fun logLines()=prefs.getString("sync-history","").orEmpty().ifBlank { "暂无记录" }
    fun historyList(name:String,show:(Map<String,String>)->Unit)=execute {
        val list=withContext(Dispatchers.IO) { history.read(name).filterKeys { it.startsWith("entry/") }
            .mapValues { it.value.getValue("title") } }
        show(list)
        if(list.isEmpty()) "该版本没有事项" else "选择一条记录预览"
    }
    fun restoreOne(name:String,id:String)=execute {
        preview=withContext(Dispatchers.IO) {
            val here=local.current()
            val saved=history.read(name).getValue(id)
            val prior=if(id in here) mapOf(id to here.getValue(id)) else emptyMap()
            Preview(here,CloudCopy(emptyMap(),prior,null),CloudCopy(emptyMap(),mapOf(id to saved),null),backup=true)
        }
        "预览指定条目，确认后替换本机同一条目"
    }
    private var queued: Job? = null
    var page by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var ready by mutableStateOf(prefs.contains("wrapped"))
        private set
    var automatic by mutableStateOf(prefs.getBoolean("auto", false))
        private set
    var wifiOnly by mutableStateOf(prefs.getBoolean("wifi", false))
        private set
    var notifyHere by mutableStateOf(prefs.getBoolean("alerts", true))
        private set
    var account by mutableStateOf(runCatching { cloud.user }.getOrNull())
        private set
    var lastTime by mutableLongStateOf(prefs.getLong("last", 0L))
        private set
    var preview by mutableStateOf<Preview?>(null)
        private set
    val choices = mutableStateMapOf<Difference, Boolean>()
    var message by mutableStateOf(prefs.getString("background","").orEmpty())
        private set
    var failed by mutableStateOf(false)
        private set
    val status: String get() = when {
        busy -> "处理中…"
        preview != null -> "等待确认"
        account == null -> "本机模式"
        !ready -> "等待设置密钥"
        failed -> "需要检查"
        lastTime == 0L -> "待首次同步"
        !automatic -> "打开时同步"
        else -> "上次同步 ${lastTime.ideaTime()}"
    }

    fun changeAutomatic(value: Boolean) {
        automatic = value
        prefs.edit().putBoolean("auto", value).apply()
        Maintenance.schedule(context)
        if (value) schedule()
    }

    fun setWifi(value: Boolean) {
        wifiOnly = value
        prefs.edit().putBoolean("wifi", value).apply()
    }

    fun setAlerts(value: Boolean) {
        notifyHere = value
        dev.local.taskplanner.PlannerWidget.quick(context,value&&prefs.getBoolean("quick",false))
        prefs.edit().putBoolean("alerts", value).apply()
        scope.launch(Dispatchers.IO) { runCatching { dev.local.taskplanner.entry.IdeaReminders.sync(context) } }
    }

    private fun execute(action: suspend () -> String) {
        if (busy) return
        if (!Maintenance.syncing.compareAndSet(false,true)) {
            message = "后台正在维护数据，请稍后重试"
            return
        }
        busy = true
        failed = false
        message = ""
        scope.launch {
            try {
                message = action()
            } catch (failure: Throwable) {
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                if (failure is Error && failure !is LinkageError) throw failure
                failed = true
                message = when (failure) {
                    is SyncProblem -> failure.detail
                    is GeneralSecurityException -> "无法解密，请检查两端同步密钥、账号或备份文件。本机数据未被覆盖"
                    is javax.net.ssl.SSLException -> "无法验证安全连接，已停止同步"
                    is java.io.IOException -> "连接中断或文件读取失败，本机数据已保留，请稍后重试"
                    is TimeoutCancellationException -> "请求超时，稍后请重试"
                    is LinkageError -> "当前设备与同步组件不兼容"
                    is IllegalArgumentException, is org.json.JSONException -> "内容格式有误，请检查密钥、备份或云端数据版本"
                    else -> "操作未完成，请检查网络、账号与云端配置（${failure.javaClass.simpleName}）"
                }
            } finally {
                if(message.isNotBlank()) recordSync(context,message)
                Maintenance.syncing.set(false)
                busy = false
            }
        }
    }

    fun login(email: String, password: String) = execute {
        withContext(Dispatchers.IO) { cloud.connect(email, password) }
        account = requireNotNull(cloud.user)
        if (ready) "已连接，请点「立即同步」同步数据" else "已连接。请先创建或导入同步密钥"
    }

    fun logout() = execute {
        changeAutomatic(false)
        cancelPreview()
        withContext(Dispatchers.IO) { cloud.disconnect() }
        account = null
        "已退出，保留本机数据和密钥"
    }

    private fun dataKey() = DataKey.load(context) ?: throw SyncProblem("请先创建或导入同步密钥")

    fun setKey(code: String?) = execute {
        if (EntryStore(context).use { it.syncValue("owner") } != null && ready)
            throw SyncProblem("已连接的设备不能直接替换密钥")
        val key = if (code == null) DataKey.generate() else DataKey.fromCode(code)
        key.save(context)
        ready = true
        "密钥已保存，请另外保管恢复码。卸载后需要它才能恢复数据"
    }

    fun reveal(show: (String) -> Unit) = execute {
        show(dataKey().code())
        "请勿泄露恢复码或二维码"
    }

    fun export(uri: Uri) = execute {
        withContext(Dispatchers.IO) {
            val text = "TP1:" + dataKey().lock("backup-v1", local.current().encode())
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray()) }
        }
        "加密备份已导出，请单独保存恢复码"
    }

    fun importBackup(uri: Uri?) = execute {
        preview = withContext(Dispatchers.IO) {
            val contents = if (uri == null) EntryStore(context).use { it.syncValue("safety") }
                ?: throw SyncProblem("暂无合并前的快照")
            else requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                val bytes = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    if (bytes.size() + n > 24 * 1024 * 1024) throw SyncProblem("文件超过 24 MB")
                    bytes.write(buf, 0, n)
                }
                val text = bytes.toString("UTF-8")
                require(text.startsWith("TP1:"))
                text.removePrefix("TP1:")
            }
            val data = if (uri == null && contents.startsWith("L1:"))
                Vault.local(context).unlock("backup-v1", contents.removePrefix("L1:")).decodeRecords()
            else dataKey().unlock("backup-v1", contents).decodeRecords()
            data.toData()
            Preview(local.current(), EmptyCloud, CloudCopy(emptyMap(), data, null), backup = true)
        }
        choices.clear()
        "已读取备份，确认后合并。只在本机存在的条目会保留"
    }

    fun cancelPreview() {
        preview = null
        choices.clear()
        message = ""
    }

    private fun checkNetwork() = checkNetwork(context, wifiOnly)

    val deviceId get() = prefs.getString("dav-device",null)
    var devices by mutableStateOf(prefs.getStringSet("writers",emptySet()).orEmpty().toList())
        private set
    fun deviceName(id: String) = prefs.getString("label-$id",null) ?: id.take(8)
    fun renameDevice(id: String, value: String) {
        prefs.edit().putString("label-$id",value.trim().take(32)).apply()
    }

    private var foreground = false
    private var opening: Job? = null

    fun onOpen() {
        if (foreground) return
        foreground = true
        if (account == null || !ready || busy || preview != null) return
        queued?.cancel()
        opening = scope.launch {
            // Wait for both local stores and any editor opened from a shortcut.
            while (true) {
                snapshotFlow { idle() && !busy && preview == null }.first { it }
                if (!Maintenance.syncing.get()) break
                delay(250)
            }
            if (account != null && ready) sync()
        }
    }

    fun onBackground() {
        foreground = false
        opening?.cancel()
    }

    fun schedule(wait: Long = 2000L) {
        if (opening?.isActive == true) return
        if (!automatic || account == null || !ready || preview != null) return
        queued?.cancel()
        queued = scope.launch {
            delay(wait)
            if (automatic && !busy && preview == null && idle()) sync()
        }
    }

    fun sync() = execute {
        opening?.cancel()
        queued?.cancel()
        checkNetwork()
        val uid = account ?: throw SyncProblem("请先登录")
        val key = dataKey()
        val before = withContext(Dispatchers.IO) { local.last(uid) }
        val remote = withContext(Dispatchers.IO) { cloud.session(key).fetch(before) }
        val (plan, result) = withContext(Dispatchers.IO) { local.plan(before, remote, uid) }
        finish(plan, result.first, result.second)
    }

    fun confirm() = execute {
        val plan = requireNotNull(preview)
        val merged = plan.calculate(choices)
        if (merged.conflicts.isNotEmpty()) throw SyncProblem("请先为每个冲突选择要保留的版本")
        if (!plan.backup) {
            checkNetwork()
            check(plan.uid == account)
        }
        val result = finish(plan, merged.records)
        cancelPreview()
        result
    }

    private suspend fun finish(plan: Preview, records: Records, edits: Map<String, Long> = emptyMap()): String {
        val key = if (plan.backup && !ready) Vault.local(context) else dataKey()
        if (!idle()) throw SyncProblem("当前正在编辑，请保存或关闭后再同步")
        withContext(Dispatchers.IO) {
            records.toData()
            if (local.current() != plan.local) throw SyncProblem("本机已变化，请重新同步")
        }
        val next = withContext(Dispatchers.IO) {
            if (plan.backup) CloudCopy(emptyMap(), records, null)
            else cloud.session(key).publish(plan.remote, records, recheck = plan.previous.head != plan.remote.head, edits = edits)
        }
        if (plan.local != next.records || plan.previous.head != next.head) {
            install { local.apply(plan, next, key) }
        }
        if (plan.backup) return "备份已合并"
        lastTime = System.currentTimeMillis()
        devices = next.head.orEmpty().split(",").mapNotNull { versionPattern.matchEntire(it)?.groupValues?.get(1) }
        prefs.edit().putLong("last", lastTime).putStringSet("writers",devices.toSet()).remove("background").apply()
        return "同步完成 · ${lastTime.ideaTime()}"
    }
}
