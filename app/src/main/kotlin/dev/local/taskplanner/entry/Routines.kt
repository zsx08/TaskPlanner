package dev.local.taskplanner.entry

import android.app.AlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.local.taskplanner.entry.EntryField.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.json.JSONObject

private val weekNames = "一二三四五六日"
private val patterns = listOf("每天", "每周指定日", "每隔数天", "每月指定日", "每周几次")
private fun String.number() = filter { it in '0'..'9' }.toIntOrNull() ?: 0
private fun String.mode() = when {
    startsWith("每周") && endsWith("次") -> patterns[4]
    startsWith("每周") -> patterns[1]
    startsWith("每隔") -> patterns[2]
    startsWith("每月") -> patterns[3]
    else -> patterns[0]
}

internal fun String.validRule() = when (mode()) {
    patterns[1] -> weekNames.any { it in this }
    patterns[2] -> number() in 1..365
    patterns[3] -> number() in 1..31
    patterns[4] -> number() in 1..7
    else -> isBlank() || this in listOf("每天", "每日")
}

internal class Routine(private val fields: Map<EntryField, String>) {
    val rule = fields[REPEAT_RULE].orEmpty().ifBlank { "每天" }
    private val log = JSONObject(fields[ROUTINE_LOG] ?: "{}")
    val interest = fields[INTEREST] == "是"
    val paused = fields[PAUSED] == "是"
    val start = fields[ROUTINE_START]?.let { LocalDate.parse(it) }
    val end = fields[ROUTINE_END]?.let(LocalDate::parse)
    val exceptions = fields[EXCEPTIONS].orEmpty().lines().filter(String::isNotBlank)
    val quota get() = if (rule.mode() == patterns[4]) rule.number() else 0
    fun times(date: LocalDate) = when(val s=log.optString(date.toString())) { "完成" -> 1; else -> s.toIntOrNull() ?: 0 }
    fun status(date: LocalDate) = if (times(date)>0) "完成" else log.optString(date.toString())
    fun weekTotal(date: LocalDate): Int {
        val monday = date.minusDays(date.dayOfWeek.value-1L)
        return (0L..6L).sumOf { times(monday.plusDays(it)) }
    }
    fun excluded(date: LocalDate) = start != null && date < start || end != null && date > end ||
        exceptions.any { date.toString() >= it.substringBefore('/') && date.toString() <= it.substringAfter('/') } || status(date) == "跳过"
    fun record(date: LocalDate, status: String): String {
        val next = JSONObject(log.toString())
        if (status.isBlank()) next.remove(date.toString()) else next.put(date.toString(), status)
        return next.toString()
    }
    fun due(date: LocalDate): Boolean {
        if (paused) return false
        return planned(date)
    }
    private fun planned(date:LocalDate):Boolean {
        if (excluded(date)) return false
        if (status(date) == "完成") return true
        return when (rule.mode()) {
            patterns[1] -> weekNames[date.dayOfWeek.value - 1] in rule
            patterns[2] -> ChronoUnit.DAYS.between(start ?: date, date) % rule.number().coerceAtLeast(1) == 0L
            patterns[3] -> date.dayOfMonth == minOf(date.lengthOfMonth(), rule.number())
            patterns[4] -> weekTotal(date) < quota
            else -> rule.validRule()
        }
    }
    fun streak(today: LocalDate): Int {
        if (interest) return 0
        var d = today
        var count = 0
        val first = log.keys().asSequence().minOrNull()?.let(LocalDate::parse) ?: return 0
        if (quota>0) {
            if (weekTotal(today)<quota) d=d.minusWeeks(1)
            while (d >= first.minusDays(6) && weekTotal(d)>=quota) { count++; d=d.minusWeeks(1) }
        } else while (d>=first) {
            if (times(d)>0) count++ else if (d!=today && planned(d)) break
            d=d.minusDays(1)
        }
        return count
    }
    fun rate(a: LocalDate,b: LocalDate): String {
        if (interest) {
            val count = log.keys().asSequence().map(LocalDate::parse).filter { it in a..b }.sumOf { times(it) }
            return "兴趣 · 已打卡 $count 次"
        }
        var dueCount=0
        var actual=0
        var d=a
        while (d<=b) {
            if (quota>0) {
                val days=0L..minOf(7L-d.dayOfWeek.value,ChronoUnit.DAYS.between(d,b))
                if (days.any { !excluded(d.plusDays(it)) }) {
                    dueCount += quota
                    actual += minOf(quota,days.sumOf { times(d.plusDays(it)) })
                }
                d=d.plusDays(days.last+1)
            } else {
                if (planned(d)) { dueCount++; if (times(d)>0) actual++ }
                d=d.plusDays(1)
            }
        }
        return if(dueCount==0) "—" else "$actual/$dueCount · ${actual*100/dueCount}%"
    }
    fun history() = log.keys().asSequence().sortedDescending().joinToString("\n") { "$it    ${log.getString(it)}" }
}

@Composable
internal fun RuleInput(value: String, set: (String) -> Unit) {
    val context = LocalContext.current
    val mode = value.mode()
    EntryChoiceInput("重复规则", mode, patterns.map { FieldChoice(it,it) }, {
        set(when (it) {
            patterns[1] -> "每周一"
            patterns[2] -> "每隔2天"
            patterns[3] -> "每月1日"
            patterns[4] -> "每周3次"
            else -> "每天"
        })
    }, optional = false)
    if (mode == patterns[1]) EntryButton(value, {
        val days = BooleanArray(7) { weekNames[it] in value }
        AlertDialog.Builder(context).setTitle("选择星期")
            .setMultiChoiceItems(weekNames.map { "星期$it" }.toTypedArray(), days) { _, i, b -> days[i] = b }
            .setNegativeButton("取消", null).setPositiveButton("确定") { _, _ ->
                if (days.any { it }) set("每周" + weekNames.filterIndexed { i, _ -> days[i] }.toList().joinToString("、"))
            }.show()
    }) else if (mode != patterns[0]) {
        val label = when (mode) {
            patterns[2] -> "间隔天数（1–365，2 表示隔天）"
            patterns[3] -> "每月几号（1–31，短月取月末）"
            else -> "每周次数（1–7，每日最多一次）"
        }
        EntryTextInput(label, value.filter { it.isDigit() }, { n ->
            set(when (mode) {
                patterns[2] -> "每隔${n}天"
                patterns[3] -> "每月${n}日"
                else -> "每周${n}次"
            })
        }, numeric = true)
    }
    if (!value.validRule()) EntryText("请重新设置规则，原值为 $value", 13, EntryDanger)
}

@Composable
internal fun RoutinePanel(fields: Map<EntryField,String>, change: (EntryField,String) -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now()
    val r = Routine(fields)
    val start = r.start ?: today
    EntryButton("起始日  $start", {
        inputDate(context,"起始日",start) { change(ROUTINE_START,it.toString()) }
    })
    DateOnly("结束日期",fields[ROUTINE_END].orEmpty()) { change(ROUTINE_END,it) }
    var from by remember { mutableStateOf("") }
    var until by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    EntryButton("例外与假期 · ${r.exceptions.size}", { expanded=!expanded })
    if(expanded) {
        for (span in r.exceptions) EntryButton("$span  移除",{change(EXCEPTIONS,(r.exceptions-span).joinToString("\n"))})
        DateOnly("暂停起始",from){from=it}
        DateOnly("暂停结束（可空）",until){until=it}
        EntryButton("添加例外",{ change(EXCEPTIONS,(r.exceptions+"$from/${until.ifBlank{from}}").distinct().joinToString("\n")) },
            enabled=from.isNotBlank()&&(until.isBlank()||from<=until))
    }
    val week=today.minusDays(today.dayOfWeek.value-1L)
    val month=today.withDayOfMonth(1)
    if (r.interest) EntryText("兴趣事项仅记录打卡，不计算达标率或连续天数。",14,EntryAccent)
    else EntryText(if(r.quota>0) "连续达标 ${r.streak(today)} 周 · 本周 ${r.weekTotal(today)}/${r.quota} 次"
        else "连续完成 ${r.streak(today)} 次 · 今天${r.status(today).ifBlank { if(r.due(today)) "待完成" else "休息" }}",14,EntryAccent)
    EntryText("本周 ${r.rate(week,week.plusDays(6))}    本月 ${r.rate(month,month.plusMonths(1).minusDays(1))}",13)
    if(r.quota>0 && r.times(today)>0) Row {
        EntryButton("今日再记 1 次",{change(ROUTINE_LOG,r.record(today,(r.times(today)+1).toString()))})
        if(r.times(today)>1) EntryButton("减 1 次",{change(ROUTINE_LOG,r.record(today,(r.times(today)-1).toString()))})
    }
    var cursor by remember { mutableStateOf(month) }
    Row {
        EntryButton("上月",{cursor=cursor.minusMonths(1)})
        EntryButton("${cursor.year} · ${cursor.monthValue} 月",{cursor=month})
        EntryButton("下月",{cursor=cursor.plusMonths(1)},enabled=cursor<month)
    }
    val first=cursor.minusDays(cursor.dayOfWeek.value-1L)
    for(w in 0..5) Row(Modifier.fillMaxWidth()) {
        for(i in 0..6) {
            val date=first.plusDays(7L*w+i)
            EntryText(if(date.month!=cursor.month) "" else "${date.dayOfMonth}"+when{
                r.times(date)>0 -> "✓"; r.excluded(date) -> "–"; else -> "" },13,
                if(r.times(date)>0) EntryAccent else EntryMuted,modifier=Modifier.weight(1f))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EntryButton(if (r.paused) "恢复" else "暂停", { change(PAUSED, if (r.paused) "" else "是") })
        val skipped = r.status(today) == "跳过"
        if (!r.interest || skipped) EntryButton(if (skipped) "撤销跳过" else "跳过今天", {
            change(ROUTINE_LOG, r.record(today, if (skipped) "" else "跳过"))
        }, enabled = skipped || r.due(today) && r.status(today) != "完成")
        EntryButton("记录", {
            AlertDialog.Builder(context).setTitle("打卡记录").setMessage(r.history().ifEmpty { "暂无记录" })
                .setPositiveButton("关闭",null).show()
        })
    }
    EntryButton("补记以前的打卡", {
        inputDate(context,"补记打卡",today.minusDays(1),today) { change(ROUTINE_LOG,r.record(it,"完成")) }
    })
}

@Composable
internal fun DateOnly(label:String,value:String,shortcut:String?=null,change:(String)->Unit) {
    val context=LocalContext.current
    val date=if(value.isBlank()) null else LocalDate.parse(value)
    EntryText(label,14,bold=true)
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        item { EntryButton(value.ifBlank{"输入日期"},{
            inputDate(context,label,date) { change(it.toString()) }
        }) }
        if(shortcut!=null) item { EntryButton(shortcut,{change(LocalDate.now().toString())}) }
        if(value.isNotEmpty()) item { EntryButton("清除",{change("")}) }
    }
}
