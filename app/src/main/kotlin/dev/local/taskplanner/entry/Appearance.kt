package dev.local.taskplanner.entry

import android.app.Activity
import android.content.SharedPreferences
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.local.taskplanner.R
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal enum class Season(val label:String) { SPRING("春樱"), SUMMER("夏林"), AUTUMN("秋枫"), WINTER("冬雪") }
internal enum class Light(val label:String, val asset:Int) {
    DAWN("清晨",R.drawable.season_light), DAY("白天",R.drawable.season_day),
    DUSK("傍晚",R.drawable.season_evening), NIGHT("夜晚",R.drawable.season_night)
}

internal enum class Palette(val label:String, val day:Long, val night:Long) {
    JADE("翡翠",0xFF087254,0xFF77DAB5), BLUE("湖蓝",0xFF286596,0xFF95C9FF),
    PURPLE("藤紫",0xFF7050A0,0xFFCBB2FF), ROSE("蔷薇",0xFFA64363,0xFFFFA9BF),
    MAPLE("枫茶",0xFFA34E1D,0xFFFFB384);
    val ink get() = Color(if (darkUI) night else day)
}

internal data class Appearance(
    val season: Season? = null, val light: Light? = null, val palette: Palette = Palette.JADE,
    val art: Boolean = true, val motion: Boolean = true, val compact: Boolean = false
) {
    fun seasonAt(month:Int) = season ?: when(month) {
        in 3..5 -> Season.SPRING
        in 6..8 -> Season.SUMMER
        in 9..11 -> Season.AUTUMN
        else -> Season.WINTER
    }
    fun lightAt(hour:Int,dark:Boolean) = if(dark) Light.NIGHT else light ?: when(hour) {
        in 5..8 -> Light.DAWN
        in 9..16 -> Light.DAY
        in 17..18 -> Light.DUSK
        else -> Light.NIGHT
    }
    fun save(prefs:SharedPreferences) {
        look=this
        prefs.edit().putString("season",season?.name).putString("light",light?.name)
            .putString("palette",palette.name).putBoolean("art",art)
            .putBoolean("motion",motion).putBoolean("compact",compact).apply()
    }
}

internal var look by mutableStateOf(Appearance())
    private set

internal fun loadAppearance(p:SharedPreferences) {
    darkUI=p.getBoolean("dark",false)
    look=Appearance(
        Season.entries.find { it.name==p.getString("season",null) },
        Light.entries.find { it.name==p.getString("light",null) },
        Palette.entries.find { it.name==p.getString("palette",null) } ?: Palette.JADE,
        p.getBoolean("art",true),p.getBoolean("motion",true),p.getBoolean("compact",false)
    )
}

internal fun duration(ms:Int=180) = if(look.motion) ms else 0

@Composable
internal fun wallMinute():Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val owner=LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_RESUME) now=System.currentTimeMillis()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(now) {
        delay(60000L - System.currentTimeMillis()%60000L)
        now=System.currentTimeMillis()
    }
    return now
}

@Suppress("DEPRECATION")
@Composable
internal fun Activity.SystemColors() {
    val dark=darkUI
    val paper=Paper.toArgb()
    val navigation=CardPaper.toArgb()
    SideEffect {
        window.statusBarColor=paper
        val lightStatus=android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val lightNav=if(android.os.Build.VERSION.SDK_INT>=26) android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        val flags=lightStatus or lightNav
        val view=window.decorView
        view.systemUiVisibility=if(dark) view.systemUiVisibility and flags.inv() else view.systemUiVisibility or flags
        if(android.os.Build.VERSION.SDK_INT>=26) window.navigationBarColor=navigation
    }
}

@Composable
internal fun Landscape(modifier:Modifier) {
    if(!look.art) return
    val now=wallMinute()
    val local=remember(now) { java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()) }
    val scene=look.lightAt(local.hour,darkUI)
    val season=look.seasonAt(local.monthValue)
    val image=ImageBitmap.imageResource(scene.asset)
    val paper=Paper
    Canvas(modifier) {
        val band=image.height/4
        val width=minOf(size.width,(size.height*8.5f)).toInt().coerceAtLeast(1)
        val srcWidth=minOf(image.width,(width*(band-8)/size.height).toInt().coerceAtLeast(1))
        val srcHeight=minOf(band-8,(size.height*srcWidth/width).toInt().coerceAtLeast(1))
        val left=(size.width-width).roundToInt()
        drawImage(image,IntOffset(((image.width-srcWidth)*.87f).toInt(),band*season.ordinal+4+((band-srcHeight-8)*.16f).toInt()),
            IntSize(srcWidth,srcHeight),IntOffset(left,0),IntSize(width,size.height.toInt()),filterQuality=FilterQuality.Medium)
        val clear=paper.copy(alpha=0f)
        drawRect(Brush.horizontalGradient(0f to paper,.08f to paper,.30f to paper.copy(alpha=.81f),.63f to clear,1f to clear,
            startX=left.toFloat(),endX=size.width))
        drawRect(Brush.verticalGradient(0f to paper,.10f to clear,.77f to clear,1f to paper))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceSettings() {
    val prefs=LocalContext.current.getSharedPreferences("board",0)
    val config=look
    val now=wallMinute()
    val time=java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
    val season=config.seasonAt(time.monthValue)
    val light=config.lightAt(time.hour,darkUI)
    Box(Modifier.fillMaxWidth().height(86.dp).clip(CardShape)) {
        Landscape(Modifier.fillMaxSize())
        EntryText("${season.label} · ${light.label}",17,EntryInk,true,Modifier.align(Alignment.CenterStart)
            .background(Paper.copy(alpha=.86f),CardShape).padding(10.dp))
    }
    EntryText("本机外观 · 修改后立即生效",13,EntryMuted)
    EntryText("四季主题",bold=true)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        (listOf(null)+Season.entries).forEach { value ->
            EntryButton(value?.label ?: "自动",{config.copy(season=value).save(prefs)},filled=config.season==value)
        }
    }
    EntryText("晨昏山景",bold=true)
    if(darkUI) EntryText("深色模式固定使用月夜，关闭后恢复时段设置。",13,EntryMuted)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        (listOf(null)+Light.entries).forEach { value ->
            EntryButton(value?.label ?: "随时间",{config.copy(light=value).save(prefs)},filled=config.light==value,enabled=!darkUI)
        }
    }
    EntryText("主题色",bold=true)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Palette.entries.forEach { value ->
            EntryButton(value.label,{config.copy(palette=value).save(prefs)},color=value.ink,filled=config.palette==value)
        }
    }
    @Composable fun toggle(name:String, value:Boolean, change:()->Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value,role=Role.Switch) { change() },verticalAlignment=Alignment.CenterVertically) {
            EntryText(name,modifier=Modifier.weight(1f))
            Box(Modifier.size(52.dp,30.dp).background(if(value) EntryAccent else EntryMuted,CircleShape).padding(4.dp),
                contentAlignment=if(value) Alignment.CenterEnd else Alignment.CenterStart) {
                Box(Modifier.size(22.dp).background(OnAccent,CircleShape),contentAlignment=Alignment.Center) {
                    if(value) Glyph(Mark.Check,16.dp)
                }
            }
        }
    }
    toggle("深色模式",darkUI) { darkUI=!darkUI; prefs.edit().putBoolean("dark",darkUI).apply() }
    toggle("水彩插画",config.art) { config.copy(art=!config.art).save(prefs) }
    toggle("界面动效",config.motion) { config.copy(motion=!config.motion).save(prefs) }
    toggle("紧凑卡片",config.compact) { config.copy(compact=!config.compact).save(prefs) }
    EntryButton("恢复默认外观",{
        Appearance().save(prefs)
        darkUI=false
        prefs.edit().putBoolean("dark",false).apply()
    })
}
