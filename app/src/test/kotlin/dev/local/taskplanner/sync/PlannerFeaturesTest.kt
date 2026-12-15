package dev.local.taskplanner.sync

import dev.local.taskplanner.course.*
import dev.local.taskplanner.entry.*
import dev.local.taskplanner.entry.EntryField.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

class PlannerFeaturesTest {
    @Test fun retiredNatureDoesNotRestrictSavedViews() {
        assertTrue(EntryType.entries.none { NATURE in it.fields() })
        assertTrue(defaultManagedOptions().all { it.kind==OptionKind.AREA })
        val old=filterSpec(EntryFilter.ALL_TASKS,"","legacy",mapOf("NATURE" to "old","_excludeNATURE" to "1"))
            .replace("ALL_TASKS","NATURE_VIEW")
        assertEquals(listOf(task),filterEntries(listOf(task),emptyList(),d.atMinute(0),old))
    }

    @Test fun fifthSectionPreservesEveningPeriods() {
        val fifth=Course(name="训练",section=5)
        val evening=Course(name="晚课",section=6,first=10,count=3)
        assertEquals("17:05",fifth.start.toString())
        assertEquals("18:40",fifth.end.toString())
        assertEquals("19:20",evening.start.toString())
        assertEquals("21:45",evening.end.toString())
        val table=Timetable(d,courses=listOf(evening,fifth))
        val loaded=PlannerData(emptyList(),emptyList(),table).records().toData().timetable
        assertEquals(listOf(5,6),loaded.lessonsOn(d).map { it.course.row })
    }

    @Test fun dailyProjectCheckIsIndependentOfCompletionAndSurvivesSync() {
        val today=PlannerDay.current(d.atMinute(0))
        val tomorrow=PlannerDay.current(d.plusDays(1).atMinute(0))
        val p=task.copy(type=EntryType.PROJECT,properties=mapOf(HEART to "是",
            SUBTASK_PROGRESS to EntryProgress(5).encode(),
            HEART_LOG to writeProjectDay(null,d.toString(),ProjectDay(summary="练习第一章"))))
        assertEquals(1,p.todayProgress(today).count)
        val done=p.toggleProjectDay(today)
        assertTrue(done.todayProgress(today).finished)
        assertFalse(done.progress(today).finished)
        assertFalse(done.achieved(today))
        assertFalse(done.afterDay(tomorrow).isArchived)
        assertFalse(done.todayProgress(tomorrow).finished)
        val next=done.toggleProjectDay(tomorrow)
        val restored=PlannerData(listOf(next),emptyList(),Timetable()).records().toData().entries.single()
        assertEquals(2,projectDays(restored.properties[HEART_LOG]).size)
        val undone=restored.toggleProjectDay(today)
        assertFalse(undone.todayProgress(today).finished)
        assertTrue(undone.todayProgress(tomorrow).finished)
        assertEquals("练习第一章",projectDays(undone.properties[HEART_LOG])[d.toString()]?.summary)
        assertTrue(undone.archiveAs("已完成").success)
        assertFalse(undone.duplicate().todayProgress(tomorrow).finished)
        assertEquals(5,undone.copy(properties=undone.properties-HEART).progress(today).count)
    }

    @Test fun boardDragInsertsWithoutSwappingNeighbors() {
        val keys=listOf("a","b","c","d")
        val moved=movedBoardKeys(keys,0,2)
        assertEquals(listOf("b","c","a","d"),moved)
        assertEquals(keys,movedBoardKeys(moved,2,0))
        assertEquals(keys,movedBoardKeys(keys,-1,2))
    }

    @Test fun boardAutomaticOrderUsesUrgencyDeadlineAndInterest() {
        val high=BoardPriority(task.copy(properties=mapOf(URGENCY to "高",WILLINGNESS to "低")))
        val earlier=BoardPriority(task.copy(properties=mapOf(URGENCY to "高",DEADLINE to "100",WILLINGNESS to "高")))
        val hobby=BoardPriority(task.copy(properties=mapOf(INTEREST to "是")))
        val course=BoardPriority(null,20L)
        val list=listOf(hobby,high,course,earlier)
        assertEquals(listOf(earlier,high,course,hobby),list.sortedWith(boardComparator(false)))
        assertEquals(listOf(hobby,earlier,high,course),list.sortedWith(boardComparator(true)))
    }

    @Test fun projectInheritsGoalUnlessOverridden() {
        val g=task.copy(id=UUID.randomUUID(),type=EntryType.GOAL,properties=mapOf(AREA to "study"))
        val p=task.copy(type=EntryType.PROJECT,properties=mapOf(GOAL to g.id.toString()))
        val inherited=p.withGoalArea(null,g)
        assertEquals("study",inherited.properties[AREA])
        val moved=g.copy(properties=mapOf(AREA to "life"))
        assertEquals("life",inherited.withGoalArea(inherited,moved).properties[AREA])
        val custom=inherited.copy(properties=inherited.properties+mapOf(AREA to "other",AREA_MODE to "manual"))
        assertEquals(custom,custom.withGoalArea(inherited,moved))
        assertNull(inherited.withGoalArea(inherited,g.copy(properties=emptyMap())).properties[AREA])
        for(t in listOf(EntryType.GOAL,EntryType.PROJECT,EntryType.TASK))
            assertTrue(WILLINGNESS in t.fields())
    }

    @Test fun orderedProjectsUnlockOneAtATimeWithoutChangingProgressTotals() {
        val goalId=UUID.randomUUID()
        fun project()=task.copy(id=UUID.randomUUID(),type=EntryType.PROJECT,properties=mapOf(GOAL to goalId.toString()))
        val a=project()
        val b=project()
        val c=project()
        val independent=project()
        val goal=task.copy(id=goalId,type=EntryType.GOAL,properties=mapOf(SEQUENCE to listOf(a,b,c).joinToString(","){it.id.toString()}))
        val sub=task.copy(properties=mapOf(PROJECT to b.id.toString())).schedule(slot)
        val all=listOf(goal,a,b,c,independent,sub)
        assertEquals(listOf(a,independent),LibraryHierarchy(all).childrenOf(goal))
        assertEquals(4,goal.directChildren(all).size)
        assertTrue(scheduleFor(d,all,null).isEmpty())
        assertTrue(EntryFilter.ALL_TASKS.applyTo(all,"",day.start).isEmpty())
        val next=all.map { if(it==a) a.archiveAs("已完成") else it }
        assertEquals(listOf(b,independent),LibraryHierarchy(next).childrenOf(goal))
        assertEquals(sub,scheduleFor(d,next,null).single().entry)
        assertEquals(25,goal.groupPercent(next,day))
        assertEquals(listOf(b,independent),LibraryHierarchy(all-a).childrenOf(goal))
        val copy=instantiate(captureTemplate(goal,all),"复制")
        val copiedGoal=copy.single { it.type==EntryType.GOAL }
        assertEquals(3,copiedGoal.sequence(copy).size)
        assertEquals(2,LibraryHierarchy(copy).childrenOf(copiedGoal).size)
    }

    @Test fun parkingKeepsSubtreeAndRestoresOnBoundaryOrEarly() {
        val g=task.copy(id=UUID.randomUUID(),type=EntryType.GOAL,properties=emptyMap())
        val p=task.copy(id=UUID.randomUUID(),type=EntryType.PROJECT,properties=mapOf(GOAL to g.id.toString()))
        val sub=task.copy(properties=mapOf(PROJECT to p.id.toString())).schedule(slot)
        val base=listOf(g,p,sub)
        val end=d.atMinute(660)
        for((i,item) in base.withIndex()) {
            val parked=item.copy(properties=item.properties+(RETURN_AT to end.toString()))
            val saved=PlannerData(base.map { if(it==item) parked else it },emptyList(),table).records().toData().entries
            assertEquals(base.take(i).toSet(),saved.available(end-1).toSet())
            assertEquals(3,saved.available(end).size)
            assertEquals(item,parked.resumeEntry())
        }
    }

    @Test fun dayOrderAndDateOnlyBoundary() {
        val list=listOf("低","高","中","").map { level ->
            task.copy(id=UUID.randomUUID(),properties=mapOf(WILLINGNESS to level,EARLIEST_START to d.atMinute(0).toString()))
        }
        fun order(ids:List<String>)=rankBoard(list,ids,{it.id.toString()},{it.willRank})
        assertEquals(listOf(3,2,1,0),order(emptyList()).map { it.willRank })
        assertEquals(list,order(list.map { it.id.toString() }))
        assertTrue(boardTasks(list,day,emptySet(),d.atMinute(0)-1).second.isEmpty())
        assertEquals(list,boardTasks(list,day,emptySet(),d.atMinute(0)).second)
    }

    @Test fun scheduleTimeTypingAndValidation() {
        assertEquals(d.atMinute(570),parseScheduleTime("202612140930",null))
        assertEquals(d.atMinute(570),parseScheduleTime("0930",d))
        assertEquals("202612140930",scheduleDigits(d.atMinute(570)))
        for (input in listOf("2400","2360","202602290900","202612141","202613010000"))
            assertNull(parseScheduleTime(input,d))
        val edited=mapOf("${slot.id}/start" to "202612152300","${slot.id}/end" to "2345")
        val updated=slot.withTimes(edited,d)
        assertEquals(d.plusDays(1).atMinute(1425),updated.end)
        assertNull(updated.copy(end=updated.start).toTimeBlock(task.id))
        val cleared=edited + ("${slot.id}/end" to "")
        assertNull(slot.withTimes(cleared,d).end)
        val partial=edited + ("${slot.id}/end" to "12")
        assertTrue(slot.withTimes(partial,d).invalidInput(partial))
        assertEquals("202612140000",resolveTimeFields(splitTimeFields(""),timeDefaults(d)))
        assertEquals("202603040905",resolveTimeFields(splitTimeFields("|3|4|9|5"),timeDefaults(d)))
        assertEquals("0007",resolveTimeFields(listOf("","7"),listOf("00","00")))
        assertNull(resolveTimeFields(splitTimeFields("26|3|4|9|5"),timeDefaults(d)))
        val parts=mapOf("${slot.id}/start" to "|1|2|9|5","${slot.id}/end" to "|||11|")
        val result=slot.withTimes(parts,d)
        assertEquals(LocalDate.of(2026,1,2).atMinute(545),result.start)
        assertEquals(LocalDate.of(2026,1,2).atMinute(660),result.end)
        for(bad in listOf("|2|29||","|||24|","||||60","202|1|1||")) {
            val invalid=mapOf("${slot.id}/start" to bad)
            assertTrue(slot.withTimes(invalid,d).invalidInput(invalid))
        }
    }

    @Test fun singleTimeSurvivesCalendarAndTemplatesWithoutBlockingTime() {
        val event=task.copy(type=EntryType.EVENT,properties=emptyMap()).schedule(slot.copy(end=null))
        val data=PlannerData(listOf(event),emptyList(),Timetable(d))
        val saved=data.records().toData().entries.single()
        val row=scheduleFor(d,listOf(saved),null).single()
        assertEquals("08:20",row.time)
        assertEquals(row.start,row.end)
        assertTrue(scheduleFor(d.plusDays(1),listOf(saved),null).isEmpty())
        assertEquals(listOf(420 until 720),gaps(d,listOf(row),420,720))
        assertFalse(row.overlaps(row.copy(key="other",start=row.start-60_000,end=row.start+60_000)))
        assertTrue(report(data,d,d).area.isEmpty())
        val ics=calendarText(data)
        assertFalse(ics.contains("DTEND"))
        assertNull(calendarRead(ics).single().timeBlocks().single().plannedEndAtEpochMillis)
        val copied=weekApply(weekSave(listOf(saved),d),d.plusWeeks(1),listOf(saved)).single()
        assertEquals("08:20",scheduleFor(d.plusWeeks(1),listOf(copied),null).single().time)
        val midnight=task.copy(properties=emptyMap()).schedule(ScheduleSlot(start=d.atMinute(0)))
        assertEquals(listOf(midnight),EntryFilter.TODAY.applyTo(listOf(midnight),"",d.atMinute(30)))
    }

    @Test fun seasonalScenesAndClockBoundaries() {
        val defaults=Appearance()
        assertEquals(listOf(3,3,0,0,0,1,1,1,2,2,2,3),(1..12).map { defaults.seasonAt(it).ordinal })
        assertEquals(List(5){3}+List(4){0}+List(8){1}+List(2){2}+List(5){3},
            (0..23).map { defaults.lightAt(it,false).ordinal })
        assertEquals(4,Light.entries.map { it.asset }.distinct().size)
        for(season in Season.entries) for(light in Light.entries) {
            val chosen=defaults.copy(season=season,light=light)
            assertTrue((1..12).all { chosen.seasonAt(it)==season })
            assertTrue((0..23).all { chosen.lightAt(it,false)==light && chosen.lightAt(it,true)==Light.NIGHT })
        }
    }

    @Test fun colorRolesStayDistinct() {
        val labels=listOf("日程","每日任务","项目","复习","今日任务","其他任务","收集箱","想法库","目标库","归档库")
        assertEquals(Wash.entries.take(10),labels.map(::sectionWash))
        assertEquals(10,labels.map { sectionWash(it).ink }.distinct().size)
        assertEquals(5,Palette.entries.map { it.day }.distinct().size)
        assertEquals(5,Palette.entries.map { it.night }.distinct().size)
    }
    val d=LocalDate.of(2026,12,14)
    private val day=PlannerDay.current(d.atMinute(540))
    private val task=PlannerEntry(UUID.randomUUID(),EntryType.TASK,"算法", "作业",mapOf(PLAN_DATE to d.toString(),
        DEADLINE to d.plusDays(3).atMinute(660).toString()),false)
    private val slot=ScheduleSlot(start=d.atMinute(500),end=d.atMinute(560))
    private val math=Course(name="数学",review=true,homework=true,spacing="1,2,4")
    private val table=Timetable(d,d.plusDays(10),listOf(math))
    @Test fun earliestStartGatesBothBoardSectionsOnly() {
        val start=d.atMinute(600)
        val gate=mapOf(EARLIEST_START to start.toString())
        val planned=task.copy(properties=task.properties+gate)
        val due=task.copy(id=UUID.randomUUID(),properties=gate+(DEADLINE to day.start.toString()))
        val timed=task.copy(id=UUID.randomUUID(),properties=gate).schedule(slot)
        val other=task.copy(id=UUID.randomUUID(),properties=gate)
        val unrestricted=task.copy(id=UUID.randomUUID(),properties=emptyMap())
        val entries=listOf(planned,due,timed,other,unrestricted)
        val scheduled=setOf(timed.id)
        assertEquals(emptyList<PlannerEntry>() to listOf(unrestricted),boardTasks(entries,day,scheduled,start-1))
        assertEquals(listOf(planned,due,timed) to listOf(other,unrestricted),boardTasks(entries,day,scheduled,start))
        assertEquals(entries,EntryFilter.ALL_TASKS.applyTo(entries,"",start-1))
        assertEquals(entries,LibraryHierarchy(entries).roots(EntryType.TASK.destination))
        assertEquals(timed,scheduleFor(d,entries,null).single().entry)
        assertEquals(listOf(EntryType.TASK),EntryType.entries.filter { EARLIEST_START in it.fields() })
        assertTrue(EARLIEST_START.advanced)
        assertEquals(start.toString(),PlannerData(entries,emptyList(),table).records().toData().entries.first { it.id==planned.id }.properties[EARLIEST_START])
        assertFalse(instantiate(captureTemplate(planned,entries),"副本").single().properties.containsKey(EARLIEST_START))
    }
    @Test fun overlapConsumesTimeOnce(){
        val e=task.schedule(slot)
        val rows=scheduleFor(d,listOf(e),table)
        assertEquals(2,rows.size)
        assertTrue(rows[0].overlaps(rows[1]))
        assertEquals(listOf(420 until 480,575 until 1380),gaps(d,rows,420,1380))
        assertEquals(1,e.schedule(slot.copy(result="中断")).timeBlocks().size)
    }
    @Test fun calendarProjectionKeepsBothOverlapsWithoutDuplicateDays(){
        val event=task.schedule(slot).schedule(ScheduleSlot(start=d.atMinute(1430),end=d.plusDays(1).atMinute(60)))
        val blocks=calendarBlocks(PlannerData(listOf(event),emptyList(),table),d)
        assertEquals(4,blocks.size)
        assertEquals(2,blocks.count { it.name==event.title })
        assertEquals(4,blocks.distinctBy {it.tag}.size)
    }
    @Test fun weeklyCountTracksExceptionsAndMultipleChecks(){
        val r=Routine(mapOf(REPEAT_RULE to "每周3次", ROUTINE_LOG to """{"2026-12-14":"2","2026-12-15":"完成"}"""))
        assertEquals(3,r.weekTotal(d))
        assertFalse(r.due(d.plusDays(2)))
        assertEquals("3/3 · 100%",r.rate(d,d.plusDays(6)))
    }
    @Test fun customWorkAndSavedFiltersSurviveMerge(){
        val work=table.assignmentsOn(d).first { it.key.endsWith("homework") }
        val state=WorkState("作业 12",listOf("解题","订正"),setOf(0))
        val before=PlannerData(listOf(task),emptyList(),table)
        val phone=before.copy(timetable=table.copy(work=mapOf(work.key to state.encode())))
        val tablet=before.copy(timetable=table.copy(extras=mapOf("filter/读书" to "123")))
        val next=merge(before.records(),phone.records(),tablet.records())
        assertTrue(next.conflicts.isEmpty())
        val merged=next.records.toData().timetable
        assertEquals(state,WorkState.decode(merged.work[work.key]))
        assertEquals("123",merged.extras["filter/读书"])
        assertEquals(2,WorkState.decode(merged.toggle(work.key,d).work[work.key]).checked.size)
    }
    @Test fun excelIsReadable(){
        val out=java.io.ByteArrayOutputStream()
        exportExcel(PlannerData(listOf(task),emptyList(),table),out)
        val book=jxl.Workbook.getWorkbook(out.toByteArray().inputStream())
        try { assertEquals(task.title,book.getSheet(0).getCell(0,1).contents) } finally {book.close()}
    }
    @Test fun desktopBackupVector(){
        val key=DataKey.fromCode(ByteArray(32).encoded())
        val data=key.unlock("backup-v1","AAAAAAAAAAAAAAAAtYU0WD8NSVR8bLan24HpOkhCMfoFkAdF44_EulcqF-uzLpMSb3jRSXbFaRVqPAfVOjzfwhE9ngBuffE5xUBxBe3E").decodeRecords().toData()
        assertEquals(d,data.timetable.start)
    }
    @Test fun historiesRemainVisible(){
        val e=task.schedule(slot).copy(properties=task.schedule(slot).properties+(ARCHIVED_AT to d.plusDays(1).atMinute(0).toString()))
        assertEquals(1,scheduleFor(d,listOf(e),null).size)
        assertEquals(listOf(task),EntryFilter.TODAY.applyTo(listOf(task),"",d.atMinute(780)))
    }
    @Test fun partReorderingAndMixedClosure(){
        val s=EntryProgress(2).change(0,SubtaskProgress(SubtaskStatus.DONE,name="读"),day)
            .change(1,SubtaskProgress(SubtaskStatus.STOPPED,name="写",depends=0),day)
        assertFalse(s.canDepend(0,1))
        val p=EntryProgress.decode(s.swap(0,1).encode())
        assertEquals(1,p.marked[0]?.depends)
        val e=task.copy(properties=mapOf(SUBTASK_PROGRESS to p.encode()))
        assertEquals(e,e.afterDay(day))
        assertEquals("部分完成",e.afterDay(PlannerDay.current(day.end)).archiveGroup)
        assertEquals("写",e.afterDay(PlannerDay.current(day.end)).reopened().progress(day).marked[0]?.name)
    }
    @Test fun spacedReviewUsesActualCheck(){
        val first=table.assignmentsOn(d).first{it.key.endsWith("review")}
        val later=table.toggle(first.key,d.plusDays(2))
        assertEquals(1,later.assignmentsOn(d.plusDays(3)).count{it.key.endsWith("~1")})
        val next=later.toggle(first.key+"~1",d.plusDays(3))
        assertTrue(next.assignmentsOn(d.plusDays(4)).none{it.key.endsWith("~2")})
        assertTrue(next.assignmentsOn(d.plusDays(5)).any{it.key.endsWith("~2")})
        val mastered=next.copy(work=mapOf(first.key+"~1" to WorkState(rating="掌握").encode()))
        assertTrue(mastered.assignmentsOn(d.plusDays(5)).none { it.key.endsWith("~2") })
        assertEquals(mastered,PlannerData(emptyList(),emptyList(),mastered).records().toData().timetable)
    }
    @Test fun streakMatchesSchedule(){
        val log="""{"2026-12-14":"完成","2026-12-16":"完成","2026-12-18":"完成"}"""
        val fields=mapOf(ROUTINE_LOG to log,REPEAT_RULE to "每周一、三、五")
        assertEquals(3,Routine(fields).streak(d.plusDays(5)))
        assertEquals(1,Routine(fields+(REPEAT_RULE to "每周3次")).streak(d.plusDays(5)))
        assertFalse(Routine(fields+(EXCEPTIONS to "2026-12-21/2026-12-31")).due(d.plusWeeks(1)))
    }
    @Test fun alertOffsetsAndSilence(){
        val r=AlertRule(blocks="5,15",ddl="1440",work="21:30")
        val list=alerts(listOf(task.schedule(slot)),table,d,r)
        assertTrue(list.any {it.time==d.atMinute(485)})
        assertTrue(list.any {it.time==d.plusDays(2).atMinute(660)})
        assertTrue(list.any {it.time==d.atMinute(1290)})
        assertTrue(alerts(listOf(task.copy(properties=task.properties+(SILENT to "是"))),Timetable(),d,r).isEmpty())
    }
    @Test fun filtersAndRecommendations(){
        val spec=filterSpec(EntryFilter.GLOBAL,"算法","",mapOf("分类" to "GOAL|TASK","AREA" to "not","_any" to "1"))
        assertEquals(listOf(task),filterEntries(listOf(task),emptyList(),day.start,spec))
        assertEquals(listOf(task),recommendations(listOf(task),day.start,"","",false))
        assertTrue(recommendations(listOf(task),day.start,"","",true).isEmpty())
    }
    @Test fun groupAndTemplate(){
        val project=task.copy(id=UUID.randomUUID(),type=EntryType.PROJECT)
        val child=task.copy(properties=task.properties+(PROJECT to project.id.toString()))
        val copy=instantiate(captureTemplate(project,listOf(project,child)),"项目2")
        val root=copy.single{it.type==EntryType.PROJECT}
        assertEquals("项目2",root.title)
        assertEquals(1,root.directChildren(copy).size)
        assertTrue(copy.none{it.id==task.id || it.properties.containsKey(DEADLINE)})
    }
    @Test fun scheduleAndImport(){
        val e=task.schedule(slot)
        val data=PlannerData(listOf(e),emptyList(),Timetable())
        val parsed=calendarRead(calendarText(data)).single()
        assertEquals(slot.start,parsed.timeBlocks().single().plannedStartAtEpochMillis)
        assertEquals(60L,report(data,d,d).area.values.single())
        val next=weekApply(weekSave(listOf(e),d),d.plusWeeks(1),listOf(e)).single()
        assertEquals(2,next.timeBlocks().size)
        assertEquals(d.plusWeeks(1).atMinute(500),next.timeBlocks().last().plannedStartAtEpochMillis)
        assertEquals(d.plusDays(1).atMinute(870),parseCapture("明天下午2点30分讨论",d).time)
    }
}
