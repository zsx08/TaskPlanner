package dev.local.taskplanner.sync

import dev.local.taskplanner.course.*
import dev.local.taskplanner.entry.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

class LifecycleTest {
    @Test fun courseTasksUseNormalLifecycleAndAreIssuedOnlyOnce() {
        val tomorrow = monday.plusDays(1)
        val (table, tasks) = term.issueCourseTasks(monday)
        val task = tasks.single()
        assertEquals(EntryType.TASK, task.type)
        assertEquals("预习", task.title)
        assertEquals(course.id, task.properties[EntryField.COURSE])
        assertEquals(setOf("数学：复习", "数学：作业"), table.assignmentsOn(monday).map(table::workLabel).toSet())
        val nextDay = PlannerDay.current(tomorrow.atMinute(0))
        assertEquals(task, task.afterDay(nextDay))
        assertEquals(listOf(task), boardTasks(listOf(task),nextDay,emptySet(),nextDay.start).second)
        val completed = task.copy(properties=task.properties+(EntryField.SUBTASK_PROGRESS to
            EntryProgress().change(0,SubtaskProgress().toggleCompletion(monday.atMinute(100)),day).encode()))
        assertTrue(completed.afterDay(nextDay).success)
        // Deleting an occurrence must survive a sync and must not remove the next occurrence.
        val saved = PlannerData(emptyList(),emptyList(),table).records().toData().timetable
        assertTrue(saved.issueCourseTasks(monday).second.isEmpty())
        assertTrue(saved.issueCourseTasks(tomorrow).second.isEmpty())
        assertNotEquals(task.id, saved.issueCourseTasks(monday.plusWeeks(1)).second.single().id)
    }

    @Test fun partiallyCheckedCourseWorkBecomesARealTaskTree() {
        val key = "${course.id}/$monday/${course.tasks.single().id}"
        val later = monday.plusDays(4)
        val deadline = later.atMinute(123)
        val old = term.copy(work=mapOf(key to WorkState("读第六章",listOf("阅读","练习"),setOf(0),deadline=deadline).encode()),
            extras=mapOf("dailyPlan/$later" to "[\"$key\"]"))
        val (table, tasks) = old.issueCourseTasks(later)
        val all = reconcileTasks(emptyList(),tasks,later.atMinute(0))
        val data = PlannerData(all,emptyList(),table).records().toData()
        val parent = data.entries.single { it.ownerId==null }
        val tomorrow = PlannerDay.current(later.plusDays(1).atMinute(0))
        assertEquals(listOf(parent.id.toString()),data.timetable.planKeys(later))
        assertEquals("读第六章",parent.description)
        assertEquals(deadline.toString(),parent.properties[EntryField.DEADLINE])
        assertEquals(listOf("阅读","练习"),parent.directChildren(data.entries).map { it.title })
        val state = parent.progress(tomorrow)
        assertEquals(SubtaskStatus.DONE,state.marked[0]?.status)
        assertEquals(SubtaskStatus.OPEN,state.marked[1]?.status)
        assertEquals(parent,parent.afterDay(tomorrow))
        assertTrue(data.timetable.issueCourseTasks(later).second.isEmpty())
        val done = state.change(1,state.marked.getValue(1).toggleCompletion(tomorrow.start),tomorrow)
        val changed = parent.copy(properties=parent.properties+(EntryField.SUBTASK_PROGRESS to done.encode()))
        val finished = reconcileTasks(data.entries,listOf(changed),tomorrow.start).first { it.id==parent.id }
        assertTrue(finished.afterDay(PlannerDay.current(tomorrow.end)).success)
    }

    @Test fun newRulesSkipPastWeeksButCatchUpAfterDaysOffline() {
        val weekly = CourseTask(name="报告",fixedWeekday=1,deadline=CourseDeadline(1,"15:00",monday.toString()))
        val prep = CourseTask(name="预习",offsetDays=-1,time="19:00")
        val c = Course(name="数学", tasks=listOf(weekly,prep))
        val empty = Timetable(monday,monday.plusWeeks(3))
        val tomorrow = monday.plusDays(1)
        val (saved, first) = empty.saveCourse(c,tomorrow,false).issueCourseTasks(tomorrow,empty)
        assertTrue(first.isEmpty())
        assertTrue(saved.assignmentsOn(tomorrow).isEmpty())
        assertTrue(saved.issueCourseTasks(tomorrow).second.isEmpty())
        val later = monday.plusWeeks(2).plusDays(1)
        val (table,tasks) = saved.issueCourseTasks(later)
        assertEquals(4,tasks.map { it.id }.distinct().size)
        assertEquals(2,tasks.count { it.title=="报告" })
        assertEquals(2,tasks.count { it.title=="预习" })
        assertTrue(tasks.any { it.properties[EntryField.EARLIEST_START]==monday.plusDays(6).atMinute(1140).toString() })
        assertTrue(tasks.any { it.properties[EntryField.DEADLINE]==monday.plusDays(8).atMinute(900).toString() })
        assertTrue(table.issueCourseTasks(later).second.isEmpty())
    }

    @Test fun laterOfflineGenerationDoesNotOverrideARealEdit() {
        val (table,tasks) = term.issueCourseTasks(monday)
        val task = tasks.single()
        val key = "entry/${task.id}"
        val fresh = PlannerData(tasks,emptyList(),table).records()
        val edited = fresh + (key to (fresh.getValue(key) + ("title" to "已经在另一台设备编辑")))
        val previous = CloudCopy(emptyMap(),PlannerData(emptyList(),emptyList(),term).records(),"initial")
        val pad = CloudCopy(emptyMap(),edited,"pad",edits=mapOf(key to 100L))
        val phone = CloudCopy(emptyMap(),fresh,"phone",edits=mapOf(key to COURSE_TASK_CREATED))
        val fromPad = Preview(fresh,previous,pad).automatic(phone.edits).first
        val fromPhone = Preview(edited,previous,phone).automatic(pad.edits).first
        for (result in listOf(fromPad,fromPhone)) {
            assertEquals(edited[key],result[key])
            assertTrue(result.toData().timetable.issueCourseTasks(monday).second.isEmpty())
        }
    }

    @Test fun migrationRestoresYesterdayButSkipsCancelledAndFinishedWork() {
        val tomorrow = monday.plusDays(1)
        val key = "${course.id}/$monday/${course.tasks.single().id}"
        assertEquals("预习",term.issueCourseTasks(tomorrow).second.single().title)
        assertTrue(term.toggle(key,monday).issueCourseTasks(tomorrow).second.isEmpty())
        assertTrue(term.copy(work=mapOf(key to WorkState(cancelled=true).encode())).issueCourseTasks(tomorrow).second.isEmpty())
        val weekly = CourseTask(name="报告",fixedWeekday=1)
        val a = course.copy(tasks=listOf(weekly))
        val b = a.copy(id="another",weekday=2)
        val multiple = term.copy(courses=listOf(a,b))
        assertEquals(1,multiple.issueCourseTasks(tomorrow).second.size)
        assertEquals(multiple.issueCourseTasks(tomorrow).second.single().id,
            multiple.copy(courses=listOf(b,a)).issueCourseTasks(tomorrow).second.single().id)
    }

    @Test fun independentProjectDaysKeepLatestTimestampAndBothSummaries() {
        val item = PlannerEntry(UUID.randomUUID(),EntryType.PROJECT,"阅读","",mapOf(EntryField.HEART to "是"),false)
        val id = "entry/${item.id}"
        val base = PlannerData(listOf(item),emptyList(),term).records()
        fun edit(day:String) = base + (id to (base.getValue(id) + ("HEART_LOG" to
            writeProjectDay(null, day, ProjectDay(true,day)))))
        val previous = CloudCopy(emptyMap(),base,"v1")
        val cloud = CloudCopy(emptyMap(),edit("2026-12-08"),"v2",edits=mapOf(id to 20L))
        val plan = Preview(edit("2026-12-07"),previous,cloud)
        val (merged,times) = plan.automatic(mapOf(id to 10L))
        assertEquals(20L,times[id])
        val days = projectDays(merged.toData().entries.single().properties[EntryField.HEART_LOG])
        assertEquals(setOf("2026-12-07","2026-12-08"),days.keys)
        assertTrue(days.all { (day,entry) -> entry.done && entry.summary == day })
    }

    @Test fun syncPreservesExamAndWeeklyProgress() {
        val exam = CourseExam(date=monday.toString())
        val task = CourseTask(name="报告", fixedWeekday=1)
        val table = term.copy(courses=listOf(course.copy(tasks=listOf(task), exams=listOf(exam))))
        val weekly = table.assignmentsOn(monday).single { it.key.startsWith("weekly/") }.key
        val saved = table.toggle(exam.id,monday).toggle(weekly,monday)
            .copy(work=mapOf(weekly to WorkState().encode()))
        val rows = PlannerData(emptyList(),emptyList(),saved).records()
        val result = Preview(rows,EmptyCloud,EmptyCloud).automatic(emptyMap()).first.toData().timetable
        assertEquals(saved.completed,result.completed)
        assertEquals(saved.checkedOn,result.checkedOn)
        assertEquals(saved.work,result.work)
    }

    @Test fun sameCourseImportRemapsLinkedItemsAndHomeworkExceptions() {
        val local = course.copy(source="math")
        val remote = local.copy(id=UUID.randomUUID().toString())
        val task = PlannerEntry(UUID.randomUUID(),EntryType.TASK,"报告","",mapOf(EntryField.COURSE to local.id),false)
        val here = PlannerData(listOf(task),emptyList(),term.copy(courses=listOf(local),
            extras=mapOf("${local.id}/$monday/homework" to "false"))).records()
        val there = PlannerData(emptyList(),emptyList(),term.copy(courses=listOf(remote))).records()
        val saved = merge(emptyMap(),here,there).records.toData()
        assertEquals(remote.id,saved.entries.single().properties[EntryField.COURSE])
        assertEquals("false",saved.timetable.extras["${remote.id}/$monday/homework"])
    }

    @Test fun homeworkUsesOneEditableCourseTaskAndKeepsLessonIdentity() {
        val enabled=course.copy(homework=false,review=false).withHomework(true).withHomework(true)
        assertEquals(1,enabled.tasks.count { it.isHomework })
        val task=enabled.homeworkTask.copy(name="习题",offsetDays=1,time="13:00",
            deadline=CourseDeadline(1,"18:00",monday.toString()))
        val edited=enabled.copy(tasks=enabled.tasks.map { if(it.isHomework) task else it })
        val saved=term.copy(courses=emptyList()).saveCourse(edited,monday,false)
        val loaded=PlannerData(emptyList(),emptyList(),saved).records().toData().timetable
        val lesson=loaded.lessonsOn(monday).single()
        val key="${lesson.key}/homework"
        assertTrue(loaded.assignmentsOn(monday).none { it.key==key })
        val item=loaded.assignmentsOn(monday.plusDays(1)).single { it.key==key }
        assertEquals("数学：习题",loaded.workLabel(item))
        assertEquals(monday.plusDays(2).atMinute(1080),item.deadline)
        assertFalse(loaded.setHomework(lesson,false).assignmentsOn(monday.plusDays(1)).any { it.key==key })
        assertEquals(course.tasks,edited.withHomework(false).tasks)
        val weekly=edited.copy(tasks=listOf(task.copy(fixedWeekday=3)))
        val table=term.copy(courses=listOf(weekly))
        assertEquals(key,table.assignmentsOn(monday.plusDays(2)).single().key)
        assertTrue(table.setHomework(table.lessonsOn(monday).single(),false).assignmentsOn(monday.plusDays(2)).isEmpty())
    }

    @Test fun courseDeadlinesPersistAndAllowIndividualChanges() {
        val rule=CourseDeadline(2,"17:30",monday.toString())
        val c=course.copy(review=false,homework=true,homeworkDeadline=rule,tasks=listOf(
            CourseTask(name="报告",deadline=rule),CourseTask(name="实验",fixedWeekday=1,deadline=rule)))
        val table=term.copy(courses=listOf(c))
        val next=monday.plusDays(1)
        val due=monday.plusDays(2).atMinute(1050)
        val items=table.assignmentsOn(next)
        assertEquals(3,items.size)
        assertTrue(items.all { it.deadline==due })
        val key=items.single { it.key.endsWith("/homework") }.key
        val edited=table.copy(work=mapOf(key to WorkState(deadline=due+60000).encode()))
        val loaded=PlannerData(emptyList(),emptyList(),edited).records().toData().timetable
        assertEquals(due+60000,loaded.assignmentsOn(next).single { it.key==key }.deadline)
        assertEquals(3,alerts(emptyList(),loaded,next,AlertRule(ddl="30")).size)
        val cleared=loaded.copy(work=mapOf(key to WorkState(deadline=0).encode()))
        assertNull(cleared.assignmentsOn(next).single { it.key==key }.deadline)
        assertEquals(2,alerts(emptyList(),cleared,next,AlertRule(ddl="30")).size)
        assertEquals(rule.on(monday.plusWeeks(1)),cleared.assignmentsOn(monday.plusWeeks(1))
            .single { it.date==monday.plusWeeks(1) && it.key.endsWith("/homework") }.deadline)
    }

    @Test fun importKeepsNameParenthesesAndSafelyReadsTrailingFields() {
        val item=readCourseLine("日语（第二外国语）（王老师；任选；1-12周；六教（东）101）",2,3)
        assertEquals("日语（第二外国语）",item.name)
        assertEquals("六教（东）101",item.location)
        assertEquals("王老师",item.details)
        assertEquals("1-12周",item.weeks)
        assertEquals("13:30",item.start.toString())
        val timed=readCourseLine("微积分A(2)(李老师;必修;全周 8:00-9:35;A101)",1,1)
        assertEquals("微积分A(2)",timed.name)
        assertEquals("08:00",timed.customStart)
        assertEquals("09:35",timed.customEnd)
        assertEquals("体育(2)",readCourseLine("体育(2)(老师；全周)",4,2).name)
        for(name in listOf("日语（第二外国语）","微积分A(2)","日语(老师；必修；待定；教室)","物理(老师；必修；1-99周)"))
            assertEquals(name,readCourseLine(name,2,1).name)
    }

    @Test fun aliasesDoNotChangeTaskKeysOrIncludeTimes() {
        val task=CourseTask(name="预习",time="08:00")
        val c=course.copy(alias="MA",tasks=listOf(task))
        val table=PlannerData(emptyList(),emptyList(),term.copy(courses=listOf(c))).records().toData().timetable
        val work=table.assignmentsOn(monday)
        assertEquals(setOf("MA：复习","MA：作业","MA：预习"),work.map(table::workLabel).toSet())
        assertEquals("数学：复习",term.workLabel(work.single { it.isReview }))
        assertEquals(listOf("其他任务","复习"),"今日任务\n复习\n其他任务".boardOrder())
        assertFalse("今日任务" in boardSections)
    }

    @Test fun sameTermSyncKeepsSlotsAndSharesWeeklyWorkAndExams() {
        val wed=monday.plusDays(2)
        val exam=CourseExam(name="期中",date=wed.toString())
        val second=CourseExam(name="期末",date=wed.toString(),start="13:00",end="15:00")
        val weekly=CourseTask(name="提交报告",fixedWeekday=3)
        val first=Course(name="VA",location="A",review=true,homework=true,exams=listOf(exam,second),
            tasks=listOf(weekly,CourseTask(name="预习",offsetDays=-1,time="19:30")))
        val other=Course(name="VA",weekday=3,section=3,location="B",weeks="1")
        val previous=other.copy(id="previous",termId="another")
        val table=Timetable(monday,courses=listOf(first,other,previous))
        val sync=table.saveCourse(first,monday,true)
        val saved=PlannerData(emptyList(),emptyList(),sync).records().toData().timetable
        val target=saved.courses.first { it.id==other.id }
        assertEquals(other.start,target.start)
        assertEquals(3,target.weekday)
        assertEquals("1",target.weeks)
        assertEquals("B",target.location)
        assertEquals(previous,saved.courses.first { it.id==previous.id })
        assertTrue(target.homework && target.review)
        assertEquals(first.withHomework(true).tasks,target.tasks)
        assertEquals(first.exams,target.exams)
        assertEquals(2,saved.lessonsOn(wed).count { it.exam })
        val work=saved.assignmentsOn(wed)
        assertEquals("VA · 提交报告",work.single { it.key.startsWith("weekly/") }.title)
        assertEquals(java.time.LocalTime.MIDNIGHT,weekly.startTime)
        assertEquals("00:00 VA · 提交报告",weekly.copy(time="00:00").title("VA"))
        assertEquals(2,work.count { it.isReview })
        assertEquals(3,work.count { !it.isReview })
        assertTrue(saved.assignmentsOn(wed.minusDays(1)).any { it.title=="19:30 VA · 预习" })
        val modified=saved.upsert(target.copy(exams=listOf(second.copy(room="C"))))
        assertEquals("C",modified.lessonsOn(wed).single { it.exam }.course.location)
        assertEquals(second.id,modified.lessonsOn(wed).single { it.exam }.key)
        assertTrue(saved.assignmentsOn(wed.plusWeeks(17)).none { it.key.startsWith("weekly/") })
    }

    @Test fun singleExamUpgradePreservesCompletion() {
        val key="${course.id}/exam-$monday"
        val old=term.copy(completed=setOf(key)).toJson()
        val row=old.getJSONArray("courses").getJSONObject(0)
        row.remove("exams")
        row.put("examDate",monday.toString()).put("examRoom","旧考场")
        val saved=decodeTimetable(old)
        val exam=saved.lessonsOn(monday).single { it.exam }
        assertTrue(exam.key in saved.completed)
        assertEquals("旧考场",exam.course.location)
        assertTrue(AssignedWork("id/$monday/review~1",monday,"复习").isReview)
        assertFalse(AssignedWork("id/$monday/homework",monday,"作业").isReview)
    }

    @Test fun numberFieldsRejectInvalidDatesAndTimes() {
        assertEquals(monday,dateDigits("20261207"))
        assertEquals("08:05",clockDigits("0805").toString())
        assertNull(clockDigits("2500"))
        assertNull(clockDigits("1260"))
        assertNull(dateDigits("20260229"))
        assertNull(dateDigits("202612"))
    }

    @Test fun taskCourseAndProjectRemainIndependentAcrossSyncAndLessonMerge() {
        assertEquals(setOf(EntryType.TASK,EntryType.PROJECT),
            EntryType.entries.filter { EntryField.COURSE in it.fields() }.toSet())
        val project=PlannerEntry(UUID.randomUUID(),EntryType.PROJECT,"课程报告","",emptyMap(),false)
        val third=Course(name="数学",section=3)
        val task=PlannerEntry(UUID.randomUUID(),EntryType.TASK,"整理数据","",
            mapOf(EntryField.PROJECT to project.id.toString(),EntryField.COURSE to third.id,
                EntryField.SUBTASK_PROGRESS to EntryProgress(count=3).encode()),false)
        val table=Timetable(monday,courses=listOf(third)).upsert(Course(name="数学",section=4))
        val data=PlannerData(listOf(project,task),emptyList(),table).records().toData()
        val saved=data.entries.single { it.type==EntryType.TASK }
        assertTrue(data.timetable.courses.single().owns(saved.properties[EntryField.COURSE]))
        assertEquals(task,LibraryHierarchy(data.entries).childrenOf(project).single())
        assertTrue(data.timetable.assignmentsOn(monday).isEmpty())
        val detached=saved.copy(properties=saved.properties-EntryField.COURSE)
        assertEquals(3,detached.progress(day).count)
        assertEquals(project,LibraryHierarchy(listOf(project,detached)).parentOf(detached))
        assertEquals(task.id,detached.id)
    }

    @Test fun relativeTasksCrossTermAndFollowRescheduling() {
        val prep = CourseTask(name="预习",offsetDays=-1)
        val after = CourseTask(name="实验报告",offsetDays=3)
        val single = term.copy(end=monday,courses=listOf(course.copy(tasks=listOf(prep,after))))
        val lesson = single.lessonsOn(monday).single()
        val saved = PlannerData(emptyList(),emptyList(),single).records().toData().timetable
        assertEquals("${lesson.key}/${prep.id}",saved.assignmentsOn(monday.minusDays(1)).single().key)
        assertEquals(2,saved.assignmentsOn(monday).size)
        assertEquals(3,saved.assignmentsOn(monday.plusDays(3)).size)
        val change = LessonChange("调课","教室","10:00","11:00",monday.plusDays(2).toString())
        val moved = saved.copy(end=monday.plusDays(2),adjustments=mapOf(lesson.key to change))
        assertTrue(moved.assignmentsOn(monday.minusDays(1)).isEmpty())
        assertEquals("${lesson.key}/${prep.id}",moved.assignmentsOn(monday.plusDays(1)).single().key)
        assertTrue(moved.copy(adjustments=mapOf(lesson.key to change.copy(target="cancel")))
            .assignmentsOn(monday.plusDays(1)).isEmpty())
    }

    @Test fun homeworkOverrideRemovesProgressAndDoesNotAffectNextWeek() {
        val lesson=term.lessonsOn(monday).single()
        val key="${lesson.key}/homework"
        val old=term.copy(work=mapOf(key to WorkState(title="练习").encode()),carried=mapOf(key to "练习"))
            .toggle(key,monday)
        val no=old.setHomework(lesson,false)
        assertFalse(key in no.work || key in no.checkedOn || key in no.completed || key in no.carried)
        assertTrue(no.assignmentsOn(monday).none { it.key==key })
        assertTrue(no.hasHomework(no.lessonsOn(monday.plusWeeks(1)).single()))
        val off=no.copy(courses=listOf(course.copy(homework=false)))
        val yes=off.setHomework(off.lessonsOn(monday).single(),true)
        val loaded=PlannerData(emptyList(),emptyList(),yes).records().toData().timetable
        assertEquals(1,loaded.assignmentsOn(monday).count { it.key==key })
        assertFalse(loaded.hasHomework(loaded.lessonsOn(monday.plusWeeks(1)).single()))
    }

    @Test fun fixedExamIsIndependentOfClassesAndAssignments() {
        val date=monday.plusWeeks(3)
        val exam=course.copy(exams=listOf(CourseExam(date=date.toString(),room="A101")))
        val t=term.copy(courses=listOf(exam),holidayOverrides=mapOf(date.toString() to "off"))
        val saved=PlannerData(emptyList(),emptyList(),t).records().toData().timetable
        val row=scheduleFor(date,emptyList(),saved).single()
        assertTrue(row.lesson!!.exam)
        assertEquals("09:00–11:00",row.time)
        assertEquals("A101",row.location)
        assertTrue(row.lesson.assignments().isEmpty())
        assertTrue(row.key in saved.toggle(row.key,date).completed)
        assertTrue(scheduleFor(date.plusWeeks(1),emptyList(),saved).isEmpty())
    }

    @Test fun projectIsSharedByCourseAndGoal() {
        val goal=PlannerEntry(UUID.randomUUID(),EntryType.GOAL,"目标","",emptyMap(),false)
        val project=PlannerEntry(UUID.randomUUID(),EntryType.PROJECT,"项目","",
            mapOf(EntryField.GOAL to goal.id.toString(),EntryField.COURSE to course.id),false)
        val data=PlannerData(listOf(goal,project),emptyList(),term).records().toData()
        assertEquals(project,LibraryHierarchy(data.entries).childrenOf(goal).single())
        assertEquals(project,data.entries.single { course.owns(it.properties[EntryField.COURSE]) })
    }

    @Test fun interestOnlyCountsPositiveCheckIns() {
        val fields=mapOf(EntryField.INTEREST to "是",EntryField.REPEAT_RULE to "每周3次",
            EntryField.ROUTINE_LOG to """{"2026-12-07":"完成","2026-12-10":"2"}""")
        val r=Routine(fields)
        assertFalse(r.due(monday.plusDays(4)))
        assertTrue(r.due(monday.plusWeeks(1)))
        assertTrue(Routine(fields + (EntryField.REPEAT_RULE to "每天")).due(monday.plusDays(1)))
        assertEquals("",r.status(monday.plusDays(1)))
        assertEquals("兴趣 · 已打卡 3 次",r.rate(monday,monday.plusWeeks(2)))
        val entry=PlannerEntry(UUID.randomUUID(),EntryType.ROUTINE,"画画","",fields+
            (EntryField.SCHEDULING to dev.local.taskplanner.task.SchedulingStatus.NEEDS_RESCHEDULING.name),false)
        assertTrue(EntryFilter.RESCHEDULE.applyTo(listOf(entry),"",0).isEmpty())
    }

    private val monday = LocalDate.of(2026, 12, 7)
    private val course = Course(name = "数学", homework = true, review = true,
        tasks = listOf(CourseTask(name = "预习")))
    private val term = Timetable(monday, monday.plusDays(7), listOf(course))
    private val day = PlannerDay(20261207, 0, 1)
    private val tomorrow = PlannerDay(20261208, 1, 2)
    @Test fun encryptedHistoryRetentionAndFreshCopies() {
        val names = (10..19).flatMap { listOf("day-2026-01-$it","week-2026-01-$it") }
        val keep = retention(names)
        assertEquals(11, keep.size)
        assertFalse("day-2026-01-10" in keep)
        val a = entry(EntryProgress(1,mapOf(0 to SubtaskProgress(SubtaskStatus.DONE))))
        val b = a.duplicate()
        assertNotEquals(a.id,b.id)
        assertTrue(b.progress(day).marked.isEmpty())
        val ordered = b.copy(properties = b.properties + (EntryField.ORDER to "0"))
        assertEquals(ordered,listOf(a,ordered).ordered().first())
    }
    @Test fun combinationsAndPartialWait() {
        val state = EntryProgress(2).change(0,SubtaskProgress(SubtaskStatus.WAITING),day)
        val base = entry(state)
        val task = base.copy(properties = base.properties + mapOf(EntryField.IMPORTANCE to "高",
            EntryField.AREA to "study", EntryField.ENERGY to "低", EntryField.START_CONDITION to "有空",
            EntryField.READY to "是",EntryField.QUICK to "是",EntryField.DEPENDENCIES to "书"))
        val area = ManagedOption("study",OptionKind.AREA,"学习")
        assertTrue(task.matchCriteria("测 学习", mapOf("AREA" to "study", "IMPORTANCE" to "高", "轻量" to "是",
            "状态" to "待完成"),day,listOf(area)))
        assertFalse(task.matchCriteria("",mapOf("AREA" to "other"),day,listOf(area)))
        assertTrue(EntryFilter.WAITING.applyTo(listOf(task),"",0).isEmpty())
        for (filter in listOf(EntryFilter.NEXT_ACTIONS,EntryFilter.SHORT_TASKS,EntryFilter.GLOBAL))
            assertEquals(listOf(task),filter.applyTo(listOf(task),"",0))
    }
    @Test fun mergingAfternoonLessonsKeepsWorkAndCheckDates() {
        val today = monday.plusDays(1)
        val third = course.copy(section = 3, first = 6, homeworkFrom = monday.toString(), tasks = emptyList())
        val fourth = Course(name = third.name, section = 4)
        val merged = term.copy(courses = listOf(third))
            .toggle("${third.id}/$monday/homework", today)
            .preserveBeforeEdit(today).upsert(fourth)
        assertEquals(monday.toString(), merged.courses.single().homeworkFrom)
        assertEquals(2, merged.assignmentsOn(today).size)
        assertEquals(today.toString(), merged.checkedOn["${fourth.id}/$monday/homework"])
        assertEquals("${fourth.id}/$monday/review", merged.assignmentsOn(today.plusDays(1)).single().key)
    }
    @Test fun rescheduledWorkRetainsIdentityAndTerm() {
        val key = term.lessonsOn(monday).single().key
        val date = monday.plusDays(2)
        val change = LessonChange("调课","教室","10:00","11:30",date.toString())
        val moved = term.copy(adjustments = mapOf(key to change))
        assertTrue(moved.lessonsOn(monday).isEmpty())
        assertEquals(key, moved.lessonsOn(date).single().key)
        assertTrue(moved.assignmentsOn(monday).isEmpty())
        assertEquals(3, moved.assignmentsOn(date).size)
        val canceled = term.copy(adjustments = mapOf(key to change.copy(target = "cancel")))
        assertTrue(canceled.assignmentsOn(date).isEmpty())
        val next = monday.plusWeeks(3)
        val both = moved.setTerm("next", TermDates(next,next.plusWeeks(12)))
            .upsert(course.copy(id = "copy",termId = "next"))
        assertEquals("copy",both.lessonsOn(next).single().course.id)
        assertEquals(both,PlannerData(emptyList(), emptyList(), both).records().toData().timetable)
        assertTrue(both.copy(holidayOverrides = mapOf(next.toString() to "off")).lessonsOn(next).isEmpty())
    }
    @Test fun adjacentEventsAreNotConflicts() {
        val a = ScheduledItem("a",1,10,"","","")
        assertFalse(a.overlaps(a.copy(key = "b", start = 10, end = 18)))
        assertTrue(a.overlaps(a.copy(key = "b", start = 9, end = 18)))
    }
    @Test fun routinePatternsAndHistory() {
        fun schedule(pattern: String, log: String = "{}") = Routine(mapOf(EntryField.REPEAT_RULE to pattern,
            EntryField.ROUTINE_START to monday.toString(), EntryField.ROUTINE_LOG to log))
        assertTrue(schedule("每周一、三").due(monday.plusDays(2)))
        assertFalse(schedule("每周一、三").due(monday.plusDays(1)))
        assertTrue(schedule("每月31日").due(LocalDate.of(2027,2,28)))
        assertFalse(schedule("每隔3天").due(monday.plusDays(1)))
        assertTrue(schedule("每隔3天").due(monday.plusDays(3)))
        val log = schedule("每周1次").record(monday, "完成")
        assertFalse(schedule("每周1次", log).due(monday.plusDays(2)))
        assertTrue(schedule("每周1次", log).due(monday.plusWeeks(1)))
        val two = schedule("每天",log).record(monday.plusDays(1), "完成")
        assertEquals(2, schedule("每天", two).streak(monday.plusDays(2)))
        val skip = schedule("每天",two).record(monday.plusDays(2),"跳过")
        assertFalse(schedule("每天",skip).due(monday.plusDays(2)))
        assertFalse(Routine(mapOf(EntryField.PAUSED to "是")).due(monday))
    }
    @Test fun parentSeesArchiveAndRemainingWork() {
        val project = entry(EntryProgress()).copy(type = EntryType.PROJECT)
        fun child() = entry(EntryProgress()).copy(properties = mapOf(EntryField.PROJECT to project.id.toString()))
        val a = child().archiveAs("已完成")
        val b = child()
        assertTrue(project.groupStatus(listOf(a,b),day).contains("1/2"))
        assertTrue(project.groupStatus(listOf(a,b.archiveAs("已完成")),day).contains("可确认完成"))
    }
    private fun entry(progress: EntryProgress) = PlannerEntry(UUID.randomUUID(), EntryType.TASK, "测试", "",
        mapOf(EntryField.SUBTASK_PROGRESS to progress.encode()), false)

    @Test fun homeworkAndReviewHaveIndependentDatesAndNoDeadline() {
        assertEquals(3, term.assignmentsOn(monday).size)
        val later = monday.plusWeeks(6)
        val backlog = term.assignmentsOn(later)
        assertEquals(4, backlog.size)
        assertEquals(4, backlog.map { it.key }.distinct().size)
        val checked = term.toggle(backlog.first().key, later)
        assertEquals(4, checked.assignmentsOn(later).size)
        assertEquals(3, checked.assignmentsOn(later.plusDays(1)).size)
        assertEquals(4, checked.toggle(backlog.first().key, later).assignmentsOn(later.plusDays(1)).size)
        val changed = checked.preserveBeforeEdit(later).remove(course)
        val data = PlannerData(emptyList(), emptyList(), changed).records()
        assertEquals(3, merge(data,data,data).records.toData().timetable.assignmentsOn(later.plusDays(1)).size)
    }
    @Test fun newSwitchDoesNotCreateRetroactiveWork() {
        val start = monday.plusDays(3).toString()
        val changed = term.copy(courses = listOf(course.copy(homeworkFrom = start, reviewFrom = start)))
        assertEquals(2, changed.assignmentsOn(monday.plusDays(10)).size)
    }
    @Test fun completeArchiveAndRestore() {
        val item = entry(EntryProgress(1,mapOf(0 to SubtaskProgress(SubtaskStatus.DONE, completedOn = day.key))))
        assertFalse(item.afterDay(day).isArchived)
        val old = item.afterDay(tomorrow)
        assertTrue(old.success)
        assertFalse(old.reopened().afterDay(tomorrow).isArchived)
        assertFalse(item.copy(type = EntryType.ROUTINE).afterDay(tomorrow).isArchived)
    }
    @Test fun twoDevicesStopDifferentSubtasks() {
        val item = entry(EntryProgress(2))
        fun data(index: Int): Records {
            val p = if (index < 0) EntryProgress(2) else EntryProgress(2).change(index, SubtaskProgress(SubtaskStatus.STOPPED), day)
            return PlannerData(listOf(item.copy(properties = mapOf(EntryField.SUBTASK_PROGRESS to p.encode()))), emptyList(), term).records()
        }
        val merged = merge(data(-1),data(0),data(1)).records.toData().entries.single().afterDay(day)
        assertTrue(merged.afterDay(tomorrow).isArchived)
        assertFalse(merged.afterDay(tomorrow).success)
    }
}
