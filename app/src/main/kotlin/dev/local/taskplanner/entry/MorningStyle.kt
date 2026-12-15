package dev.local.taskplanner.entry

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.local.taskplanner.R

internal val Paper get() = if(darkUI) Color(0xFF111C1A) else Color(0xFFFAF8F3)
internal val Mint get() = wash(EntryAccent)
internal val Sky get() = if(darkUI) Color(0xFF95C9FF) else Color(0xFF356E9C)
internal val Amber get() = if(darkUI) Color(0xFFFFCD80) else Color(0xFF996017)
internal var darkUI by mutableStateOf(false)
internal val CardPaper get() = if(darkUI) Color(0xFF1C2C28) else Color.White
internal val OnAccent get() = if(darkUI) Paper else Color.White
internal val CardShape = RoundedCornerShape(19.dp)

internal data class PlannerLayout(val width: Dp, val height: Dp) {
    val tablet = width >= 680.dp && height >= 480.dp
    val wide = width >= 940.dp && width > height
    val short = height < 560.dp
    val gutter = when { wide -> 24.dp; tablet -> 18.dp; else -> 12.dp }
    val gap get() = if (look.compact) { if(tablet) 9.dp else 6.dp } else if (tablet) 14.dp else 10.dp
    val gridColumns = when { width >= 1120.dp -> 3; width >= 680.dp -> 2; else -> 1 }
}
internal val LocalPlannerLayout = staticCompositionLocalOf { PlannerLayout(390.dp, 800.dp) }

// Stroked on a common 24-unit grid so the icons scale cleanly on phones and tablets.
internal enum class Mark(val data: String) {
    Cloud("M7 18H6A4.5 4.5 0 0 1 5 9A7 7 0 0 1 18 8A5 5 0 0 1 18 18H17 M12 21V11 M8 15L12 11L16 15"),
    Grid("M4 3H9Q10 3 10 4V9Q10 10 9 10H4Q3 10 3 9V4Q3 3 4 3Z M15 3H20Q21 3 21 4V9Q21 10 20 10H15Q14 10 14 9V4Q14 3 15 3Z M4 14H9Q10 14 10 15V20Q10 21 9 21H4Q3 21 3 20V15Q3 14 4 14Z M15 14H20Q21 14 21 15V20Q21 21 20 21H15Q14 21 14 20V15Q14 14 15 14Z"),
    Filter("M2 4H22L14 13V21L10 19V13Z"),
    Calendar("M5 5H19Q21 5 21 7V19Q21 21 19 21H5Q3 21 3 19V7Q3 5 5 5Z M3 10H21 M7 3V7 M17 3V7 M7 14H9 M12 14H14 M7 17H9"),
    Inbox("M2 13L6 4H18L22 13V19Q22 20 21 20H3Q2 20 2 19Z M2 13H8L10 16H14L16 13H22"),
    Idea("M9 17C9 14 5 13 5 9A7 7 0 1 1 19 9C19 13 15 14 15 17Z M9.5 20H14.5 M11 22H13"),
    Flag("M5 22V4Q9 2 13 4T21 4V14Q17 16 13 14T5 14"),
    Folder("M4 5H10L12.5 8H20Q22 8 22 10V18Q22 20 20 20H4Q2 20 2 18V7Q2 5 4 5Z"),
    Task("M20 12V19Q20 21 18 21H5Q3 21 3 19V6Q3 4 5 4H15 M8 11L12 15L21 4"),
    Repeat("M4 10V9Q4 6 7 6H20L16 2 M20 6L16 10 M20 14V15Q20 18 17 18H4L8 22 M4 18L8 14"),
    Archive("M3 4H21V9H3Z M5 9V20H19V9 M10 13H14"),
    Person("M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7Z M4 21Q4 14 12 14T20 21Z"),
    Clock("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z M12 6V12L16 15"),
    Sun("M17 12A5 5 0 1 1 7 12A5 5 0 1 1 17 12Z M12 1V4 M12 20V23 M1 12H4 M20 12H23 M4 4L6 6 M18 18L20 20 M4 20L6 18 M18 6L20 4"),
    Book("M2 5Q7 3 12 6Q17 3 22 5V20Q17 18 12 21Q7 18 2 20Z M12 6V21"),
    Layers("M2 7L12 2L22 7L12 12Z M2 12L12 17L22 12 M2 17L12 22L22 17"),
    Peak("M2 20L9 7L13 14L17 5L23 20Z"),
    Next("M9 6L15 12L9 18"),
    Spark("M12 2L14.7 9.3L22 12L14.7 14.7L12 22L9.3 14.7L2 12L9.3 9.3Z"),
    Bin("M3 6H21 M9 6V3H15V6 M5 6L6.5 21H17.5L19 6 M10 10V17 M14 10V17"),
    Sand("M5 3H19 M5 21H19 M7 3V7L17 17V21 M17 3V7L7 17V21"),
    Cross("M6 6L18 18 M18 6L6 18"),
    Plus("M5 12H19 M12 5V19"),
    Check("M5 12L10 17L19 7")
}

internal val EntryType.mark get() = when (this) {
    EntryType.TASK -> Mark.Task
    EntryType.EVENT -> Mark.Calendar
    EntryType.PROJECT -> Mark.Folder
    EntryType.GOAL -> Mark.Peak
    EntryType.IDEA -> Mark.Idea
    EntryType.ROUTINE -> Mark.Repeat
}

@Composable
internal fun Glyph(mark: Mark, size: Dp = 22.dp, color: Color = EntryAccent) {
    val path = remember(mark) { PathParser().parsePathString(mark.data).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path, color, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun IconTile(mark: Mark, color: Color = EntryAccent) {
    TintedIcon(mark,color,42.dp)
}

@Composable
internal fun MorningHeader(
    title: String,
    subtitle: String = "",
    back: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val layout = LocalPlannerLayout.current
    val h = when {
        layout.short -> 56.dp
        layout.tablet && layout.height >= 760.dp -> 106.dp
        layout.height < 690.dp -> 76.dp
        else -> 92.dp
    }
    Box(Modifier.fillMaxWidth().height(h)) {
        Landscape(Modifier.fillMaxSize())
        Row(Modifier.fillMaxSize().padding(horizontal = layout.gutter + 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (back != null) EntryButton("返回", back)
            val library=title.endsWith("库") || title=="收集箱"
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                val decorated=library && look.art && layout.tablet
                Column(if(decorated) Modifier.widthIn(max=290.dp) else Modifier.weight(1f),
                    verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    val size=when {
                        layout.short || back!=null -> 21
                        layout.tablet -> 32
                        title.length>4 || layout.width<380.dp -> 23
                        else -> 29
                    }
                    BasicText(title,style=TextStyle(color=if(library) sectionWash(title).ink else EntryInk,
                        fontSize=size.sp,fontWeight=FontWeight.Bold),maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(subtitle.isNotBlank() && !layout.short) BasicText(subtitle,
                        style=TextStyle(fontSize=if(layout.tablet) 15.sp else 13.sp,color=EntryMuted),
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(decorated) Vignette(sectionWash(title),Modifier.width(120.dp).height(h*.74f))
            }
            actions()
        }
    }
}

@Composable
internal fun FormSurface(content: @Composable () -> Unit) {
    val layout = LocalPlannerLayout.current
    Box(Modifier.fillMaxSize().background(Paper), contentAlignment = Alignment.TopCenter) {
        if (layout.tablet) Landscape(Modifier.fillMaxWidth().height(164.dp).align(Alignment.BottomEnd))
        Box(Modifier.widthIn(max = 740.dp).fillMaxSize().then(
            if (layout.tablet) Modifier.padding(20.dp).paperCard() else Modifier.background(CardPaper)
        )) { content() }
    }
}

@Composable
internal fun EmptyMessage(text: String) {
    val layout = LocalPlannerLayout.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = if (layout.short) 12.dp else 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!layout.short && look.art && !darkUI) {
            Image(painterResource(R.drawable.morning_journal), null,
                Modifier.widthIn(max = if (layout.tablet) 260.dp else 188.dp).fillMaxWidth().aspectRatio(1.5f))
        }
        EntryText(text, size = if (layout.tablet) 16 else 14, color = EntryMuted)
    }
}
