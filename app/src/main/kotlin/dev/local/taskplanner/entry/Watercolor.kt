package dev.local.taskplanner.entry

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import dev.local.taskplanner.R

// Sprite order follows the four rows in vignettes.jpg.
internal enum class Wash(val mark:Mark,private val light:Long, private val night:Long) {
    PLAN(Mark.Clock,0xFF256498,0xFF91CCFF),
    DAILY(Mark.Sun,0xFF985710,0xFFFFCA7A),
    PROJECT(Mark.Folder,0xFF7552A3,0xFFD4B6FF),
    STUDY(Mark.Book,0xFFA54561,0xFFFFB0BC),
    TODAY(Mark.Task,0xFF30763E,0xFFA1E5A1),
    OTHER(Mark.Layers,0xFF246869,0xFF8BD8D6),
    INBOX(Mark.Inbox,0xFF926013,0xFFFFD37F),
    IDEA(Mark.Idea,0xFF694697,0xFFCAB6FF),
    GOAL(Mark.Peak,0xFFAB501F,0xFFFFAE7E),
    ARCHIVE(Mark.Archive,0xFF82553A,0xFFE6BF92),
    JOURNAL(Mark.Filter,0xFF177157,0xFF93DFBC),
    LAKE(Mark.Calendar,0xFF226F86,0xFF95DEEE);
    val ink get() = Color(if(darkUI) night else light)
}
internal fun sectionWash(label:String) = when(label) {
    "日程" -> Wash.PLAN
    "每日任务","例行事项库" -> Wash.DAILY
    "项目","项目库" -> Wash.PROJECT
    "复习" -> Wash.STUDY
    "今日任务","任务库" -> Wash.TODAY
    "其他任务" -> Wash.OTHER
    "收集箱" -> Wash.INBOX
    "想法库" -> Wash.IDEA
    "目标库" -> Wash.GOAL
    "归档库" -> Wash.ARCHIVE
    else -> Wash.JOURNAL
}
internal val PlannerEntry.tone get() = when {
    isArchived -> Wash.ARCHIVE
    inInbox -> Wash.INBOX
    else -> when(type) {
        EntryType.GOAL -> Wash.GOAL
        EntryType.PROJECT -> Wash.PROJECT
        EntryType.TASK -> Wash.TODAY
        EntryType.ROUTINE -> Wash.DAILY
        EntryType.EVENT -> Wash.PLAN
        EntryType.IDEA -> Wash.IDEA
    }
}

internal fun wash(color:Color,amount:Float=if(darkUI) .17f else .12f) =
    color.copy(alpha=amount).compositeOver(CardPaper)

internal fun sheen(color:Color) = Brush.verticalGradient(listOf(
    lerp(color,Color.White,if(darkUI) .14f else .09f),color,lerp(color,Color.Black,.12f)
))

internal fun Modifier.paperCard(tint:Color=EntryAccent,strong:Boolean=false):Modifier {
    val top=wash(tint,if(strong) .14f else if(darkUI) .09f else .087f)
    val edge=if(darkUI) tint.copy(alpha=.19f) else Color.White.copy(alpha=.93f)
    return shadow(if(look.compact) 2.dp else 4.dp,CardShape,clip=false,
        ambientColor=Color(0x49393426),spotColor=Color(0x483E3322))
        .clip(CardShape).background(Brush.verticalGradient(0f to top,.55f to CardPaper,1f to CardPaper))
        .border(1.dp,Brush.verticalGradient(listOf(edge,tint.copy(alpha=.12f))),CardShape)
}

@Composable internal fun TintedIcon(mark:Mark,color:Color,diameter:Dp) {
    val shape=RoundedCornerShape(diameter*.31f)
    Box(Modifier.size(diameter).background(Brush.verticalGradient(listOf(wash(color,.08f),wash(color,.2f))),shape)
        .border(1.dp,color.copy(alpha=.12f),shape),contentAlignment=Alignment.Center) {
        Glyph(mark,diameter*.61f,color)
    }
}

// Key the white paper out of each small painting, so it also works on dark surfaces.
@Composable internal fun Vignette(tone:Wash, modifier:Modifier) {
    if(!look.art) return
    val sheet=ImageBitmap.imageResource(R.drawable.vignettes)
    val night=darkUI
    val mask=remember(night) {
        val lift=if(night) 56f else 0f
        ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            1f,0f,0f,0f,lift, 0f,1f,0f,0f,lift, 0f,0f,1f,0f,lift,
            -.92f,-.92f,-.92f,0f,684f
        )))
    }
    Canvas(modifier) {
        val w=sheet.width/3
        val h=sheet.height/4
        val width=minOf(size.width,size.height*2).toInt()
        if(width>=2) drawImage(sheet,IntOffset(w*(tone.ordinal%3)+3,h*(tone.ordinal/3)+4),
            IntSize(w-6,h-8),IntOffset((size.width-width).toInt(),((size.height-width/2)/2).toInt()),
            IntSize(width,width/2),alpha=if(night) .73f else .98f,colorFilter=mask,filterQuality=FilterQuality.Medium)
    }
}

@Composable internal fun Modifier.pressable(enabled:Boolean=true,onClick:()->Unit):Modifier {
    val source=remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val motion=look.motion
    val scale by animateFloatAsState(if(down && motion) .955f else 1f,
        animationSpec=if(down) tween(duration(120)) else keyframes {
            durationMillis=duration(180)
            if(motion) 1.013f at 105
        },label="press")
    return graphicsLayer { scaleX=scale; scaleY=scale }
        .clickable(interactionSource=source,indication=null,enabled=enabled,role=Role.Button,onClick=onClick)
}

@Composable internal fun GroupBar(percent:Int,tint:Color=Wash.PROJECT.ink,caption:Boolean=true) {
    val goal=percent.coerceIn(0,100)/100f
    val bar=remember { Animatable(if(look.motion) 0f else goal) }
    val motion=look.motion
    LaunchedEffect(goal,motion) {
        if(motion) bar.animateTo(goal,tween(240)) else bar.snapTo(goal)
    }
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(wash(tint,.18f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(bar.value.coerceIn(0f,1f)).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(lerp(tint,CardPaper,.36f),tint))))
        }
        if(caption) EntryText("$percent%",12,tint,true)
    }
}
