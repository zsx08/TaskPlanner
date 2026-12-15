package dev.local.taskplanner.entry

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun OptionManagement(
    options: List<ManagedOption>,
    busy: Boolean,
    error: String?,
    add: (OptionKind, String) -> Unit,
    rename: (ManagedOption, String) -> Unit,
    remove: (ManagedOption) -> Unit,
    onTimetable: () -> Unit,
    tools: @Composable () -> Unit,
    onSync: () -> Unit,
    syncStatus: String,
) {
    val context = LocalContext.current
    val kind = OptionKind.AREA
    val active = options.filter { it.kind == kind && it.active }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MorningHeader("我的", "外观、数据、课表与选项管理")
        LazyColumn(Modifier.widthIn(max = 820.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            item { Column {
            tools()
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).paperCard().clickable(onClick = onSync).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconTile(Mark.Cloud)
                EntryText("数据与同步", 16, bold = true, modifier = Modifier.weight(1f))
                EntryText(syncStatus, 12, EntryMuted, modifier = Modifier.widthIn(max = 130.dp))
                Glyph(Mark.Next, 20.dp, EntryMuted)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 14.dp).paperCard().clickable(onClick = onTimetable).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(Mark.Calendar)
                EntryText("课表", 17, bold = true, modifier = Modifier.weight(1f))
                Glyph(Mark.Next, 20.dp, EntryMuted)
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EntryText(kind.label, bold = true)
                EntryButton("新增选项", {
                    editOptionName(context, kind, active) { add(kind, it) }
                }, enabled = !busy)
            }
            if (error != null) EntryText(error, color = EntryDanger, modifier = Modifier.padding(bottom = 10.dp))
            if (active.isEmpty()) {
                EntryText("暂无选项", color = EntryMuted, modifier = Modifier.padding(vertical = 16.dp))
            }
            } }
                items(active, key = { it.id }) { option ->
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 7.dp).paperCard().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EntryText(option.label, modifier = Modifier.weight(1f))
                        EntryButton("重命名", {
                            editOptionName(context, option.kind, active, option) { rename(option, it) }
                        }, enabled = !busy)
                        EntryButton("删除", {
                            AlertDialog.Builder(context)
                                .setTitle("删除选项？")
                                .setMessage("「${option.label}」将从选择列表移除，已引用它的条目仍会保留该选项。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("确认删除") { _, _ -> remove(option) }
                                .show()
                        }, enabled = !busy, color = EntryDanger)
                    }
                }
        }
    }
}

private fun editOptionName(
    context: Context,
    kind: OptionKind,
    options: List<ManagedOption>,
    existing: ManagedOption? = null,
    onSave: (String) -> Unit,
) {
    val input = EditText(context).apply {
        hint = "选项名称"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true)
        setText(existing?.label.orEmpty())
        selectAll()
    }
    val content = FrameLayout(context).apply {
        val margin = (24 * resources.displayMetrics.density).toInt()
        setPadding(margin, 0, margin, 0)
        addView(input)
    }
    val dialog = AlertDialog.Builder(context)
        .setTitle(if (existing == null) "新增${kind.label}" else "重命名${kind.label}")
        .setView(content)
        .setNegativeButton("取消", null)
        .setPositiveButton("保存", null)
        .create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            when {
                name.isEmpty() -> input.error = "请填写选项名称"
                options.any { it.id != existing?.id && it.label.equals(name, ignoreCase = true) } -> input.error = "已有同名选项"
                else -> {
                    onSave(name)
                    dialog.dismiss()
                }
            }
        }
    }
    input.requestFocus()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()
}
