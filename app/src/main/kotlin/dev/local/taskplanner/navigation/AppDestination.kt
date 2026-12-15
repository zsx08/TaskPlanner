package dev.local.taskplanner.navigation

import dev.local.taskplanner.R

internal enum class AppDestination(
    val titleRes: Int,
) {
    Views(R.string.tab_views),
    FilteredViews(R.string.tab_filtered_views),
    Schedule(R.string.tab_schedule),
    Planning(R.string.tab_planning),
    Inbox(R.string.tab_inbox),
    Ideas(R.string.tab_ideas),
    Goals(R.string.tab_goals),
    Projects(R.string.tab_projects),
    Tasks(R.string.tab_tasks),
    Routines(R.string.tab_routines),
    Archive(R.string.tab_archive),
    Mine(R.string.tab_mine),
}

internal val libraries = listOf(AppDestination.Tasks, AppDestination.Goals, AppDestination.Projects)
