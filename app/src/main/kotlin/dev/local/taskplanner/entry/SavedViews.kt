package dev.local.taskplanner.entry

import android.app.AlertDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.local.taskplanner.navigation.*
import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.sync.*
import dev.local.taskplanner.course.*
import java.time.*
import java.util.UUID
import org.json.JSONObject

internal fun filterSpec(filter:EntryFilter,query:String,option:String,extra:Map<String,String>)=JSONObject()
    .put("filter",filter.name).put("query",query).put("option",option).put("extra",JSONObject(extra)).toString()

internal fun readFilterSpec(spec:String):JSONObject = JSONObject(spec).apply {
    if(optString("filter")=="NATURE_VIEW") {
        put("filter",EntryFilter.ALL_TASKS.name)
        put("option","")
    }
    getJSONObject("extra").apply {
        remove("NATURE")
        remove("_excludeNATURE")
    }
}

internal fun filterEntries(entries:List<PlannerEntry>,options:List<ManagedOption>,now:Long,spec:String):List<PlannerEntry> {
    val obj=readFilterSpec(spec)
    val x=obj.getJSONObject("extra")
    val day=PlannerDay.current(now)
    val params=x.keys().asSequence().filterNot { it.startsWith("_") }.associateWith { x.getString(it) }
    val rows=EntryFilter.valueOf(obj.getString("filter")).applyTo(entries,obj.getString("option"),now).filter { e->
        val checks=params.map { (k,v)->
            val met=v.split('|').any { e.matchCriteria("",mapOf(k to it),day,options) }
            met != (x.optString("_exclude$k")=="1")
        }
        e.matchCriteria(obj.getString("query"),emptyMap(),day,options) &&
            (if(x.optString("_any")=="1" && checks.isNotEmpty()) checks.any { it } else checks.all { it })
    }
    return when(x.optString("_order")){
        "名称"->rows.sortedBy { it.title }
        "优先级"->rows.sortedBy { it.properties[PRIORITY] ?: "Z" }
        "截止"->rows.sortedBy { it.properties[DEADLINE]?.toLongOrNull() ?: Long.MAX_VALUE }
        "手动"->rows.ordered()
        else->rows
    }
}

@Composable internal fun FilterOptions(key:String,label:String,choices:List<FieldChoice>,params:Map<String,String>,set:(String,String)->Unit) {
    val context=LocalContext.current
    val selected=params[key].orEmpty().split('|')
    val flag="_exclude$key"
    val exclude=params[flag]=="1"
    Row(verticalAlignment=Alignment.CenterVertically){
        EntryButton(label+" · "+choices.filter { it.value in selected }.joinToString { it.label }.ifBlank{"全部"},{
            val checked=BooleanArray(choices.size){choices[it].value in selected}
            AlertDialog.Builder(context).setTitle(label).setMultiChoiceItems(choices.map{it.label}.toTypedArray(),checked){_,i,b->checked[i]=b}
                .setPositiveButton("确定"){_,_->set(key,choices.filterIndexed { i,_->checked[i] }.joinToString("|"){it.value})}
                .setNeutralButton("清除"){_,_->set(key,"")}.show()
        },Modifier.weight(1f))
        EntryButton(if(exclude)"排除" else "包含",{set(flag,if(exclude)"" else "1")},filled=exclude)
    }
}

internal val boardSections=listOf("日程","其他任务","复习","每日任务","项目")
internal fun String.boardOrder()=lines().map { if(it=="今日任务") "其他任务" else it }.distinct()
@Composable internal fun LayoutSettings(planner:PlannerState) {
    val prefs=LocalContext.current.getSharedPreferences("board",0)
    val layout=LocalPlannerLayout.current
    val key=if(layout.width>layout.height)"横屏" else "竖屏"
    val all=boardSections+planner.timetable?.extras.orEmpty().keys.filter { it.startsWith("filter/") }
    var order by remember(key) { mutableStateOf(prefs.getString(key,null)?.boardOrder()?.filter { it in all } ?: boardSections) }
    fun store(next:List<String>){
        order=next
        prefs.edit().putString(key,next.joinToString("\n")).apply()
    }
    EntryText("当前设备 · $key。启用后按顺序显示卡片，拖动卡片底边调整高度。",13,EntryMuted)
    EntryButton(if(darkUI)"深色模式 · 已开" else "深色模式 · 已关",{
        darkUI=!darkUI
        prefs.edit().putBoolean("dark",darkUI).apply()
    },filled=darkUI)
    EntryButton("启用自定义首页",{store(order)})
    for(name in order) Row(verticalAlignment=Alignment.CenterVertically) {
        EntryText(name.substringAfter('/'),14,modifier=Modifier.weight(1f))
        val i=order.indexOf(name)
        for(d in listOf(-1,1)) EntryButton(if(d<0)"↑" else "↓",{
            store(order.toMutableList().apply{removeAt(i);add(i+d,name)})
        },enabled=i+d in order.indices)
        EntryButton("隐藏",{store(order-name)},enabled=order.size>1)
    }
    for(name in all-order.toSet()) EntryButton("＋ "+name.substringAfter('/'),{store(order+name)})
    EntryButton("恢复默认布局",{prefs.edit().remove(key).apply();order=boardSections})
}
