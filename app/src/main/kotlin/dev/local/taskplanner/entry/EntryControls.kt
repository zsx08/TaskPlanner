package dev.local.taskplanner.entry

import android.app.AlertDialog
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

internal val EntryAccent get() = look.palette.ink
internal val EntryInk get() = if(darkUI) Color(0xFFEBF5F0) else Color(0xFF162D27)
internal val EntryMuted get() = if(darkUI) Color(0xFFADC0B9) else Color(0xFF566A63)
internal val EntryLine get() = if(darkUI) Color(0xFF384C44) else Color(0xFFE0E8E2)
internal val EntryDanger get() = if(darkUI) Color(0xFFFF9AA1) else Color(0xFFAA3941)
private val ControlShape = RoundedCornerShape(14.dp)

@Composable
internal fun EntryText(
    text: String,
    size: Int = 16,
    color: Color = EntryInk,
    bold: Boolean = false,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier, TextStyle(
        color = color,
        fontSize = size.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
    ))
}

@Composable
internal fun EntryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    color: Color = EntryAccent,
    compact:Boolean=false,
) {
    val danger=color==EntryDanger || label=="删除"
    val neutral=label=="返回" || label=="取消" || label=="关闭" || label=="推荐"
    val tint=when {
        !enabled -> EntryMuted
        danger -> EntryDanger
        label=="收集" -> Wash.INBOX.ink
        neutral -> EntryInk
        else -> color
    }
    val solid=enabled && filled && !danger && !neutral
    val icon=when(label) {
        "收集"->Mark.Inbox
        "完成","保存"->Mark.Check
        "删除","永久删除"->Mark.Bin
        "推荐"->Mark.Spark
        else -> null
    }
    val background=when {
        !enabled -> wash(EntryMuted,.09f)
        neutral -> CardPaper
        else -> wash(tint,if(darkUI) .18f else .135f)
    }
    val foreground=if(solid) OnAccent else tint
    val stroke=if(solid) OnAccent.copy(alpha=.27f) else tint.copy(alpha=if(neutral) .09f else .18f)
    val shape=if(label=="推荐") RoundedCornerShape(50) else ControlShape
    BoxWithConstraints(
        modifier.heightIn(min=48.dp).pressable(enabled,onClick)
            .shadow(if(solid || label=="推荐") 2.dp else 0.dp,shape)
            .background(if(solid) sheen(tint) else Brush.verticalGradient(listOf(CardPaper,background)),shape)
            .border(1.dp,stroke,shape).padding(horizontal=if(compact) 2.dp else 11.dp,vertical=7.dp),
        contentAlignment=Alignment.Center
    ) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            if(icon!=null && this@BoxWithConstraints.maxWidth>=58.dp) Glyph(icon,18.dp,if(label=="推荐" && enabled) Amber else foreground)
            EntryText(label, size=if(compact) 13 else 15, color=foreground, bold=true)
        }
    }
}

@Composable
internal fun EntryTextInput(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    multiline: Boolean = false,
    numeric: Boolean = false,
    secret: Boolean = false,
) {
    Column {
        EntryText(label, size = 14, bold = true, modifier = Modifier.padding(bottom = 5.dp))
        BasicTextField(
            value = value,
            onValueChange = { next ->
                if (!numeric || (next.length <= 9 && next.all { it in '0'..'9' })) onChange(next)
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = TextStyle(color = EntryInk, fontSize = 16.sp),
            cursorBrush = SolidColor(EntryAccent),
            singleLine = !multiline,
            visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = when {
                secret -> KeyboardType.Password
                numeric -> KeyboardType.Number
                else -> KeyboardType.Text
            }),
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = if (multiline) 80.dp else 48.dp)
                        .background(Paper, ControlShape).border(1.dp, EntryLine, ControlShape)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart,
                ) { inner() }
            },
        )
    }
}

@Composable
internal fun EntryChoiceInput(
    label: String,
    value: String,
    choices: List<FieldChoice>,
    onChange: (String) -> Unit,
    optional: Boolean = true,
    fallbackLabel: String? = null,
    emptyLabel: String = "暂无可关联条目",
) {
    val context = LocalContext.current
    val selected = choices.firstOrNull { it.value == value }?.label
    val options = if (optional) listOf(FieldChoice("", "未设置")) + choices else choices
    val display = selected ?: fallbackLabel ?: if (choices.isEmpty()) emptyLabel else "请选择"
    val canPick = choices.isNotEmpty() || (optional && value.isNotEmpty())
    EntryPicker(label, display, enabled = canPick) {
        AlertDialog.Builder(context).setTitle(label)
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOfFirst { it.value == value }) { dialog, index ->
                onChange(options[index].value)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}

internal fun dateDigits(raw:String):LocalDate? = runCatching {
    require(raw.length==8 && raw.all { it in '0'..'9' })
    LocalDate.parse(raw,DateTimeFormatter.BASIC_ISO_DATE).also { require(it.year in 1900..2100) }
}.getOrNull()

internal fun clockDigits(raw:String):LocalTime? = runCatching {
    require(raw.length==4 && raw.all { it in '0'..'9' })
    LocalTime.of(raw.take(2).toInt(),raw.takeLast(2).toInt())
}.getOrNull()

internal val timeLabels=listOf("年","月","日","时","分")

internal fun timeDefaults(day:LocalDate)=listOf(day.year.toString(),day.monthValue.toString().padStart(2,'0'),
    day.dayOfMonth.toString().padStart(2,'0'),"00","00")

internal fun splitTimeFields(raw:String,labels:List<String> = timeLabels):List<String> {
    if('|' in raw) return raw.split('|')
    val digits=raw.filter { it in '0'..'9' }
    var offset=0
    return labels.map { unit ->
        val width=if(unit=="年") 4 else 2
        digits.drop(offset).take(width).also { offset+=width }
    }
}

internal fun resolveTimeFields(fields:List<String>,defaults:List<String>):String? {
    if(fields.size!=defaults.size) return null
    return buildString {
        fields.forEachIndexed { i,value ->
            val width=defaults[i].length
            if(value.isEmpty()) append(defaults[i])
            else {
                if(value.length>width || (width==4 && value.length!=4) || value.any { it !in '0'..'9' }) return null
                append(value.padStart(width,'0'))
            }
        }
    }
}

internal fun inputNumbers(context:Context,label:String,hint:String,initial:String,labels:List<String>,
    clear:(()->Unit)?=null, accept:(String)->Boolean) {
    val defaults=timeDefaults(LocalDate.now())
    val hints=labels.map { defaults[timeLabels.indexOf(it.takeLast(1))] }
    val values=splitTimeFields(initial,labels)
    val density=context.resources.displayMetrics.density
    fun dp(n:Int)=(density*n).toInt()
    val row=android.widget.LinearLayout(context).apply {
        orientation=android.widget.LinearLayout.HORIZONTAL
        setPadding(dp(14),dp(8),dp(14),dp(8))
    }
    val boxes=labels.mapIndexed { i,unit ->
        val cell=android.widget.LinearLayout(context).apply {
            orientation=android.widget.LinearLayout.VERTICAL
            setPadding(dp(2),0,dp(2),0)
            addView(android.widget.TextView(context).apply {
                text=unit
                gravity=android.view.Gravity.CENTER
                textSize=13f
            },-1,dp(26))
        }
        row.addView(cell,android.widget.LinearLayout.LayoutParams(0,-2,if(unit=="年") 1.55f else 1f))
        android.widget.EditText(context).apply {
            inputType=android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            contentDescription="$label $unit"
            gravity=android.view.Gravity.CENTER
            textSize=16f
            setPadding(0,0,0,0)
            this.hint=hints[i]
            setHintTextColor(android.graphics.Color.GRAY)
            filters=arrayOf(android.text.InputFilter.LengthFilter(hints[i].length))
            setText(values[i])
            setSelectAllOnFocus(true)
            imeOptions=if(i==labels.lastIndex) android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                else android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
            setOnFocusChangeListener { _,focused ->
                background=android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius=dp(8).toFloat()
                    setStroke(dp(1).coerceAtLeast(1),if(focused) 0xff208679.toInt() else 0xffa1aaa7.toInt())
                }
            }
            onFocusChangeListener?.onFocusChange(this,false)
            cell.addView(this,-1,dp(48))
        }
    }
    val builder=AlertDialog.Builder(context).setTitle(label).setMessage(hint).setView(row)
        .setNegativeButton("取消",null).setPositiveButton("确定",null)
    if(clear!=null) builder.setNeutralButton("清除"){_,_->clear()}
    val dialog=builder.create()
    fun submit() {
        val raw=resolveTimeFields(boxes.map { it.text.toString() },hints)
        if(raw!=null && accept(raw)) dialog.dismiss() else dialog.setMessage("请检查输入 · $hint")
    }
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
        boxes.forEachIndexed { i,box ->
            box.setOnEditorActionListener { _,_,_ ->
                if(i<boxes.lastIndex) boxes[i+1].requestFocus() else submit()
                true
            }
        }
        boxes.first().requestFocus()
        boxes.first().selectAll()
    }
    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()
}

internal fun inputDate(context:Context,label:String,date:LocalDate?,before:LocalDate?=null,change:(LocalDate)->Unit) {
    inputNumbers(context,label,if(before==null) "留空使用今天的日期" else "年月日 · 早于 $before",
        date?.toString().orEmpty(),timeLabels.take(3)) { raw ->
        val d=dateDigits(raw) ?: return@inputNumbers false
        if(before!=null && d>=before) return@inputNumbers false
        change(d)
        true
    }
}

@Composable internal fun ClockInput(label:String,value:String,optional:Boolean=true,change:(String)->Unit) {
    val context=LocalContext.current
    EntryPicker(label,value.ifEmpty { "输入时分" }) {
        inputNumbers(context,label,"24 小时制，留空按 00 计算",value,timeLabels.takeLast(2),
            if(optional && value.isNotEmpty()) ({ change("") }) else null) { raw ->
            if(raw.isEmpty() && optional) change("")
            else change(clockDigits(raw)?.toString() ?: return@inputNumbers false)
            true
        }
    }
}

@Composable
internal fun EntryDateInput(label:String,value:String,onChange:(String)->Unit,
    showTodayShortcut:Boolean=false,allowDateOnly:Boolean=false) {
    val context=LocalContext.current
    val millis=value.toLongOrNull()
    val dateOnly=allowDateOnly && millis!=null && millis.localDate().atMinute(0)==millis
    val display=when {
        millis==null -> "输入年月日时分"
        dateOnly -> millis.localDate().toString()
        else -> DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(millis))
    }
    val action:(@Composable ()->Unit)?=when {
        showTodayShortcut -> ({ EntryButton("今日任务",{onChange(LocalDate.now().atMinute(1439).toString())}) })
        allowDateOnly -> ({ EntryButton("只填日期",{
            inputDate(context,label,millis?.localDate()) { onChange(it.atMinute(0).toString()) }
        }) })
        else -> null
    }
    EntryPicker(label,display,action=action) {
        inputNumbers(context,label,"年份填 4 位，其余填 1–2 位。留空使用灰色默认值。",
            if(dateOnly) millis?.localDate().toString() else scheduleDigits(millis),timeLabels,
            if(millis!=null) ({ onChange("") }) else null) { raw ->
            val t=parseScheduleTime(raw,null)
            if(t==null) false else {onChange(t.toString());true}
        }
    }
}

@Composable
internal fun EntryPicker(
    label: String,
    display: String,
    enabled: Boolean = true,
    action: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column {
        EntryText(label, size = 14, bold = true, modifier = Modifier.padding(bottom = 5.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).background(Paper, ControlShape).border(1.dp, EntryLine, ControlShape)
                    .semantics { contentDescription = label }
                    .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) { EntryText(display, color = EntryMuted) }
            action?.invoke()
        }
    }
}
