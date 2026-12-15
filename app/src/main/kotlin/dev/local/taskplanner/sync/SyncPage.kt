package dev.local.taskplanner.sync

import android.app.AlertDialog
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import dev.local.taskplanner.entry.*

private const val prefix = "TaskPlanner:key:1:"
private fun qr(code: String): Bitmap {
    val matrix = QRCodeWriter().encode(prefix + code, BarcodeFormat.QR_CODE, 384, 384)
    val pixels = IntArray(384 * 384) { if (matrix[it % 384, it / 384]) 0xff142c24.toInt() else -1 }
    return Bitmap.createBitmap(pixels, 384, 384, Bitmap.Config.ARGB_8888)
}
private fun scan(image: Bitmap): String {
    val pixels = IntArray(image.width * image.height)
    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
    val data = RGBLuminanceSource(image.width, image.height, pixels)
    val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(data))).text
    require(result.startsWith(prefix))
    return result.removePrefix(prefix).also { DataKey.fromCode(it) }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().paperCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EntryText(title, 18, bold = true)
        content()
    }
}

@Composable
private fun Setting(title: String, value: Boolean, enabled: Boolean, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        EntryText(title, 15, modifier = Modifier.weight(1f))
        EntryButton(if (value) "已开启" else "已关闭", { toggle(!value) }, filled = value, enabled = enabled)
    }
}

@Composable
internal fun SyncPage(sync: SyncController) {
    val context = LocalContext.current
    val view = LocalView.current
    var revealed by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var scanError by remember { mutableStateOf(false) }
    val preview = sync.preview
    val enabled = !sync.busy
    fun back() {
        if (revealed != null) revealed = null
        else if (preview != null && enabled) sync.cancelPreview()
        else sync.page = false
    }
    BackHandler { back() }
    DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window ?: (context as? android.app.Activity)?.window
        val protected = (window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            val lock = (context as? dev.local.taskplanner.MainActivity)?.appLock
            if (lock?.enabled == true) lock.protect()
            else if (!protected || lock != null) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) sync.export(uri)
    }
    val load = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) sync.importBackup(uri) }
    val camera = rememberLauncherForActivityResult(TakePicturePreview()) { bitmap ->
        if (bitmap != null) runCatching { scan(bitmap) }.onSuccess { input = it; scanError = false }.onFailure { scanError = true }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MorningHeader("数据与同步", sync.status, ::back)
        if (sync.message.isNotBlank()) EntryText(sync.message, 14, if (sync.failed) EntryDanger else EntryAccent,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        key(preview != null) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) body@{
                if (preview != null) {
                    PreviewSection(preview, sync)
                    return@body
                }
                Section("坚果云同步") {
                    EntryButton("同步与备份记录",{ AlertDialog.Builder(context).setTitle("最近 30 次操作")
                        .setMessage(sync.logLines()).setPositiveButton("关闭",null).show() })
                    if (sync.account == null) Login(sync)
                    else {
                        EntryText(if (sync.lastTime == 0L) "已连接 · 可立即同步" else "上次同步  ${sync.lastTime.ideaTime()}", 14, EntryMuted)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EntryButton("立即同步", sync::sync, Modifier.weight(1f), filled = true, enabled = enabled && sync.ready)
                            EntryButton("断开连接", sync::logout, enabled = enabled)
                        }
                        Setting("自动同步", sync.automatic, enabled && sync.ready && sync.lastTime > 0, sync::changeAutomatic)
                        Setting("仅 Wi-Fi 同步", sync.wifiOnly, enabled, sync::setWifi)
                        EntryText("设置密钥后，每次打开应用或从后台返回都会同步一次。开启自动同步后，保存约 2 秒后同步，运行期间每 30 秒检查更新。离线时保留本机修改。", 13, EntryMuted)
                        EntryText("加密目录   我的坚果云 / TaskPlanner-v1", 13, EntryMuted)
                        EntryText("后台由系统择机同步。两端同时修改同一内容时自动保留较新的版本，时间相同则以云端为准。",13,EntryMuted)
                        EntryButton("管理同步设备", {
                            val ids = (listOfNotNull(sync.deviceId) + sync.devices).distinct()
                            val labels = ids.map { (if (it == sync.deviceId) "本机同步 · " else "最近上传 · ") + sync.deviceName(it)+"\n"+sync.lastSeen(it) }
                            AlertDialog.Builder(context).setTitle("本机及已上传版本的设备")
                                .setItems(labels.toTypedArray()) { _, i ->
                                    val id = ids[i]
                                    val field = android.widget.EditText(context).apply { setText(sync.deviceName(id)) }
                                    AlertDialog.Builder(context).setTitle("本机备注 · ${id.take(8)}").setView(field)
                                        .setMessage("如需撤销访问，请在坚果云网页的第三方应用管理中删除该设备的应用密码。")
                                        .setPositiveButton("保存备注") { _, _ -> sync.renameDevice(id,field.text.toString()) }
                                        .setNegativeButton("取消",null).show()
                                }.show()
                        }, enabled = enabled)
                    }
                }
                Section("同步密钥") {
                    EntryText("第一台设备创建密钥，在另一台设备上拍摄二维码或输入恢复码。请妥善保存，丢失后无法解密。", 14, EntryMuted)
                    if (sync.ready) {
                        if (revealed == null) {
                            EntryButton("显示配对码", {
                                AlertDialog.Builder(context).setTitle("显示长期密钥？")
                                    .setMessage("只给自己的设备扫码。持有此码和备份的人可以读取备份。")
                                    .setNegativeButton("取消", null).setPositiveButton("显示") { _, _ ->
                                        sync.reveal { revealed = it }
                                    }.show()
                            }, enabled = enabled)
                        } else {
                            val code = requireNotNull(revealed)
                            LaunchedEffect(code) { kotlinx.coroutines.delay(60000); revealed = null }
                            Image(remember(code) { qr(code).asImageBitmap() }, "私密配对码",
                                Modifier.size(204.dp).align(Alignment.CenterHorizontally))
                            EntryText(code, 15, bold = true)
                            EntryButton("隐藏密钥", { revealed = null })
                        }
                    } else EntryButton("创建同步密钥", { sync.setKey(null) }, filled = true, enabled = enabled)
                    if (!sync.ready || sync.lastTime == 0L) {
                        EntryTextInput("从另一台设备导入恢复码", input, { input = it; scanError = false }, secret = true)
                        if (scanError) EntryText("未识别配对码，请靠近拍摄或手动输入", 13, EntryDanger)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EntryButton("拍摄二维码", { runCatching { camera.launch(null) }.onFailure { scanError = true } }, enabled = enabled)
                            EntryButton("导入密钥", {
                                fun accept() { revealed = null; sync.setKey(input); input = "" }
                                if (!sync.ready) accept() else AlertDialog.Builder(context).setTitle("替换本机密钥？")
                                    .setMessage("替换后旧备份仍需要原恢复码，请先单独保存。")
                                    .setNegativeButton("取消", null).setPositiveButton("替换") { _, _ -> accept() }.show()
                            }, enabled = enabled && input.isNotBlank())
                        }
                    }
                }
                Section("本机历史版本") {
                    EntryButton("从历史版本恢复单个事项",{
                        val names=sync.snapshots
                        AlertDialog.Builder(context).setTitle("选择备份").setItems(names.toTypedArray()){_,i->
                            sync.historyList(names[i]){rows->
                                if(rows.isNotEmpty()) AlertDialog.Builder(context).setTitle("选择要恢复的事项")
                                    .setItems(rows.map { it.value+" · "+it.key.takeLast(5) }.toTypedArray()){_,j->
                                        sync.restoreOne(names[i],rows.keys.elementAt(j))
                                    }.show()
                            }
                        }.show()
                    },enabled=enabled&&sync.snapshots.isNotEmpty())
                    (context as? dev.local.taskplanner.MainActivity)?.appLock?.let { lock ->
                        Setting("应用锁 · 系统身份验证", lock.enabled, enabled) { lock.toggle() }
                    }
                    Setting("自动加密备份",sync.autoBackup, enabled,sync::changeBackup)
                    EntryText("保留最近 7 个有记录的日期和 4 个周快照。卸载会清除本机历史，请另行导出重要数据。",13,EntryMuted)
                    if (sync.backupProblem) EntryText("本机备份未完成，请检查可用空间",13,EntryDanger)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EntryButton("更新今日备份",{sync.capture(true)},enabled = enabled)
                        EntryButton("历史版本 · ${sync.snapshots.size}",{
                            val names = sync.snapshots
                            AlertDialog.Builder(context).setTitle("选择版本并预览合并")
                                .setItems(names.map { it.replace("day-","日  ").replace("week-","周起始  ") }.toTypedArray()) { _, i ->
                                    sync.restoreHistory(names[i])
                                }.show()
                        },enabled = enabled && sync.snapshots.isNotEmpty())
                    }
                }
                Section("加密备份与合并") {
                    EntryText("包括各库、课表、日程、选项与完成记录。导入前先预览差异。", 14, EntryMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EntryButton("导出备份", { save.launch("TaskPlanner-${java.time.LocalDate.now()}.tpbackup") },
                            Modifier.weight(1f), enabled = enabled && sync.ready)
                        EntryButton("合并备份", { load.launch(arrayOf("*/*")) },
                            Modifier.weight(1f), enabled = enabled && sync.ready)
                    }
                    EntryButton("检查合并前快照", { sync.importBackup(null) }, enabled = enabled)
                }
                Section("本机提醒") {
                    Setting("本机全部通知", sync.notifyHere, enabled, sync::setAlerts)
                    if(sync.notifyHere) dev.local.taskplanner.entry.AlertPanel()
                    EntryText("建议在手机开启、平板关闭。两端仍会显示待决策条目。", 13, EntryMuted)
                }
            }
        }
    }
}

@Composable
private fun Login(sync: SyncController) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    EntryText("手机和平板使用同一坚果云账号，各自生成应用密码。连接并设置密钥后，点击立即同步或下次打开应用时自动合并加密数据。", 14, EntryMuted)
    EntryTextInput("坚果云邮箱", email, { email = it })
    EntryTextInput("WebDAV 应用密码", password, { password = it }, secret = true)
    EntryText("在坚果云网页「账户信息 → 安全选项 → 第三方应用管理」生成。请勿输入网页登录密码。", 13, EntryMuted)
    EntryButton("连接坚果云", {
        sync.login(email, password)
        password = ""
    }, Modifier.fillMaxWidth(), filled = true, enabled = !sync.busy && email.contains('@') && password.isNotBlank())
}

@Composable
private fun PreviewSection(plan: Preview, sync: SyncController) {
    val result = remember(plan) { plan.calculate(emptyMap()) }
    val current = plan.calculate(sync.choices)
    val from = if (plan.backup) "备份" else "云端"
    Section("合并预览") {
        for ((title, prefix) in listOf("条目" to "entry/", "课程" to "course/", "选项" to "option/", "课程完成记录" to "done/")) {
            val here = plan.local.keys.count { it.startsWith(prefix) }
            val there = plan.remote.records.keys.count { it.startsWith(prefix) }
            EntryText("$title    本机 $here  ·  $from $there", 14)
        }
        val removed = plan.local.keys.count { it !in current.records }
        val added = current.records.keys.count { it !in plan.local }
        val updates = plan.local.keys.count { it in current.records && plan.local[it] != current.records[it] }
        if (plan.remote.forks.isNotEmpty()) EntryText("两台设备同时写入了独立版本。下方预计变更包含所有版本。", 14, EntryAccent)
        if (!plan.backup) {
            val removedRemote = plan.remote.records.keys.filter { it !in current.records }
            EntryText("云端将移除或去重 ${removedRemote.size} 项。", 14, EntryMuted)
            if (removedRemote.isNotEmpty() || removed > 0) {
                val impacted = (removedRemote + plan.local.keys.filter { it !in current.records }).distinct()
                EntryText(impacted.take(10).joinToString("、") { id ->
                    val row = (plan.local[id] ?: plan.remote.records[id]).orEmpty()
                    row["title"] ?: row["name"] ?: row["label"] ?: id
                } + if (impacted.size > 10) " 等" else "", 13, EntryDanger)
            }
        }
        EntryText("预计本机新增 $added，更新 $updates，移除或去重 $removed。冲突 ${result.conflicts.size} 项。", 14, EntryMuted)
    }
    val conflicts = (result.conflicts + current.conflicts + sync.choices.keys).distinct()
    for (diff in conflicts) {
        Section(diff.title) {
            val label = EntryField.entries.firstOrNull { it.name == diff.field }?.label ?: when (diff.field) {
                "title" -> "名称"; "desc" -> "介绍"; else -> "版本"
            }
            EntryText("$label 有冲突，请选择保留内容", 14, EntryDanger)
            for ((here, text) in listOf(true to diff.here, false to diff.there)) {
                val name = when {
                    diff.branch > 0 -> if (here) "云端版本一" else "云端版本二"
                    here -> "本机"
                    else -> from
                }
                EntryButton("$name · ${text ?: "已删除或清空"}", { sync.choices[diff] = here },
                    Modifier.fillMaxWidth(), filled = sync.choices[diff] == here, enabled = !sync.busy)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        EntryButton("取消", sync::cancelPreview, Modifier.weight(1f), enabled = !sync.busy)
        EntryButton(if (plan.backup) "合并到本机" else "确认并同步", sync::confirm, Modifier.weight(1f),
            filled = true, enabled = !sync.busy && current.conflicts.isEmpty())
    }
}
