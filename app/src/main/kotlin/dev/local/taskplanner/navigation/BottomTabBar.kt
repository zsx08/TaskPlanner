package dev.local.taskplanner.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.local.taskplanner.entry.*
import kotlinx.coroutines.flow.first

internal val AppDestination.icon: Mark get() = when (this) {
    AppDestination.Views -> Mark.Grid
    AppDestination.FilteredViews -> Mark.Filter
    AppDestination.Schedule -> Mark.Calendar
    AppDestination.Planning -> Mark.Clock
    AppDestination.Inbox -> Mark.Inbox
    AppDestination.Ideas -> Mark.Idea
    AppDestination.Goals -> Mark.Flag
    AppDestination.Projects -> Mark.Folder
    AppDestination.Tasks -> Mark.Task
    AppDestination.Routines -> Mark.Repeat
    AppDestination.Archive -> Mark.Archive
    AppDestination.Mine -> Mark.Person
}

@Composable
internal fun BottomTabBar(selected: AppDestination, onSelect: (AppDestination) -> Unit) {
    val layout = LocalPlannerLayout.current
    val state = rememberLazyListState()
    val tabs = AppDestination.entries.filter { it !in libraries || it == AppDestination.Tasks }
    val selectedTab = if (selected in libraries) AppDestination.Tasks else selected
    val index = tabs.indexOf(selectedTab)
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val fit = layout.width >= 62.dp * fontScale * tabs.size
    val fontSize = if (layout.width >= 850.dp * fontScale) 13 else 11
    val tabWidth = if (fit) (layout.width - 2.dp) / tabs.size else maxOf(64.dp * fontScale, layout.width / 6)
    val tone=when(selected) {
        AppDestination.Schedule -> Wash.PLAN
        AppDestination.Planning -> Wash.LAKE
        AppDestination.Inbox -> Wash.INBOX
        AppDestination.Ideas -> Wash.IDEA
        AppDestination.Goals -> Wash.GOAL
        AppDestination.Tasks -> Wash.TODAY
        AppDestination.Projects -> Wash.PROJECT
        AppDestination.Routines -> Wash.DAILY
        AppDestination.Archive -> Wash.ARCHIVE
        AppDestination.FilteredViews -> Wash.OTHER
        else -> null
    }
    val activeColor=tone?.ink ?: EntryAccent
    val motion=look.motion
    val indicator = index.toFloat()
    val tint by animateColorAsState(wash(activeColor,.16f),tween(duration()),label="tab wash")
    LaunchedEffect(selected, tabWidth,motion) {
        if (fit) state.scrollToItem(0) else {
            val info = snapshotFlow { state.layoutInfo }.first { it.viewportEndOffset > 0 }
            val item = info.visibleItemsInfo.firstOrNull { it.index == index }
            if (item == null) state.scrollToItem((index - 2).coerceAtLeast(0))
            else {
                val delta=when {
                    item.offset<0 -> item.offset
                    item.offset+item.size>info.viewportEndOffset -> item.offset+item.size-info.viewportEndOffset
                    else -> 0
                }
                if(delta!=0) state.animateScrollBy(delta.toFloat(),tween(if(motion) 160 else 0))
            }
        }
    }
    Column(Modifier.fillMaxWidth().background(CardPaper)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(EntryLine))
        LazyRow(Modifier.fillMaxWidth().selectableGroup().drawBehind {
            val step=tabWidth.roundToPx().toFloat()
            val w=minOf(step-6.dp.toPx(),98.dp.toPx())
            val x=(indicator-state.firstVisibleItemIndex)*step-state.firstVisibleItemScrollOffset+(step-w)/2
            drawRoundRect(tint,Offset(x,3.dp.toPx()),Size(w,size.height-6.dp.toPx()),CornerRadius(17.dp.toPx()))
        }, state = state) {
            items(tabs, key = { it.name }) { destination ->
                val active = selectedTab == destination
                val ink by animateColorAsState(if (active) activeColor else EntryMuted, tween(duration()), label = "tab ink")
                Column(Modifier.width(tabWidth).selectable(selected = active, role = Role.Tab) { onSelect(destination) }
                    .padding(vertical = if (layout.short) 3.dp else 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.width(48.dp).height(if (layout.short) 24.dp else 30.dp), contentAlignment = Alignment.Center) {
                        Glyph(destination.icon, if (layout.short) 18.dp else 22.dp, ink)
                    }
                    BasicText(stringResource(if (destination in libraries) dev.local.taskplanner.R.string.tab_library else destination.titleRes), style = TextStyle(
                        color = ink, fontSize = fontSize.sp, fontWeight = FontWeight.Medium,
                    ), maxLines = 1)
                }
            }
        }
    }
}
