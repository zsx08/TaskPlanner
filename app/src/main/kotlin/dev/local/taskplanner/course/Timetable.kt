package dev.local.taskplanner.course

import android.icu.util.ChineseCalendar
import java.io.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

internal val weekdays = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
private val starts = listOf("08:00", "08:50", "09:50", "10:40", "11:30", "13:30", "14:20", "15:20", "16:10", "19:20", "20:10", "21:00", "17:05", "17:55")
// Period IDs 10–12 already belong to evening classes in saved timetables.
internal val sections = mapOf(1 to 1..2, 2 to 3..5, 3 to 6..7, 4 to 8..9, 5 to 13..14, 6 to 10..12)
internal fun startTime(period: Int) = LocalTime.parse(starts[period - 1])
internal fun endTime(period: Int) = startTime(period).plusMinutes(45)
internal fun IntRange.times() = "${startTime(first)}–${endTime(last)}"

internal data class CourseDeadline(val days:Int, val time:String, val from:String) : Serializable {
    fun on(date:LocalDate):Long? = if(date.toString()<from) null else
        date.plusDays(days.toLong()).atTime(LocalTime.parse(time)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}

internal data class CourseTask(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val time: String = "",
    val offsetDays: Int = 0,
    val fixedWeekday: Int = 0,
    val deadline:CourseDeadline? = null,
) : Serializable {
    val isHomework get() = id=="homework"
    fun dateFor(lessonDate:LocalDate):LocalDate =
        if(fixedWeekday in 1..7) lessonDate.plusDays(fixedWeekday.toLong()-lessonDate.dayOfWeek.value)
        else lessonDate.plusDays(offsetDays.toLong())

    val startTime get() = if(time.isBlank()) LocalTime.MIDNIGHT else LocalTime.parse(time)
    fun title(courseName:String) = (if(time.isBlank()) "" else "$time ") + "$courseName · $name"
}

internal data class CourseExam(
    val id:String = "exam/"+UUID.randomUUID(),
    val name:String = "考试",
    val date:String = "",
    val start:String = "09:00",
    val end:String = "11:00",
    val room:String = "",
) : Serializable {
    val valid get() = name.isNotBlank() && date.isNotBlank() && start < end
}

internal data class Course(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val weekday: Int = 1,
    val section: Int = 1,
    val first: Int = sections.getValue(section).first,
    val count: Int = sections.getValue(section).count(),
    val weeks: String = "全周",
    val location: String = "",
    val details: String = "",
    val review: Boolean = false,
    val homework: Boolean = false,
    val tasks: List<CourseTask> = emptyList(),
    val customStart: String = "",
    val customEnd: String = "",
    val source: String = "",
    val homeworkFrom: String = "",
    val reviewFrom: String = "",
    val spacing: String = "",
    val resources: String = "",
    val termId: String = "main",
    val exams: List<CourseExam> = emptyList(),
    val settingsId: String = "",
    val mergedIds: String = "",
    val alias: String = "",
    val homeworkDeadline:CourseDeadline? = null,
) : Serializable {
    // Keep the original per-lesson key for progress, overrides and older timetables.
    val homeworkTask get() = tasks.firstOrNull { it.isHomework }
        ?: CourseTask("homework","作业",deadline=homeworkDeadline)

    fun withHomework(enabled:Boolean):Course {
        val task=homeworkTask
        val next=when {
            !enabled -> tasks.filterNot { it.isHomework }
            tasks.none { it.isHomework } -> listOf(task)+tasks
            else -> tasks
        }
        return copy(homework=enabled,tasks=next,homeworkDeadline=task.deadline)
    }

    val shortName get() = alias.trim().ifEmpty { name }
    fun owns(id: String?) = !id.isNullOrBlank() && (this.id == id || id in mergedIds.split(','))
    val custom get() = customStart.isNotEmpty()
    val start get() = if (custom) LocalTime.parse(customStart) else startTime(first)
    val end get() = if (custom) LocalTime.parse(customEnd) else endTime(first + count - 1)
    val merged get() = !custom && section == 3 && count == 4
    val row get() = if (custom) sections.keys.lastOrNull {
        start >= startTime(sections.getValue(it).first)
    } ?: 1 else section
}

internal fun parseWeeks(text: String): Set<Int> {
    val normalized = text.replace(Regex("""[\s第周]"""), "").replace('，', ',')
        .replace('、', ',').replace('～', '-').replace('~', '-').replace('—', '-')
    if (normalized == "全" || normalized == "每") return (1..54).toSet()
    val weeks = mutableSetOf<Int>()
    for (part in normalized.split(',')) {
        val odd = part.endsWith("单")
        val even = part.endsWith("双")
        val numbers = part.removeSuffix("单").removeSuffix("双")
        val bounds = if (numbers.isEmpty() && (odd || even)) listOf("1", "54") else numbers.split('-')
        require(bounds.size in 1..2)
        val first = bounds.first().toInt()
        val last = bounds.last().toInt()
        require(first in 1..54 && last in first..54)
        weeks += (first..last).filter { (!odd || it % 2 == 1) && (!even || it % 2 == 0) }
    }
    require(weeks.isNotEmpty())
    return weeks
}

internal data class Timetable(
    val start: LocalDate = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
    val end: LocalDate = start.plusWeeks(16).minusDays(1),
    val courses: List<Course> = emptyList(),
    val completed: Set<String> = emptySet(),
    val adjustments: Map<String, LessonChange> = emptyMap(),
    val carried: Map<String, String> = emptyMap(),
    val work: Map<String,String> = emptyMap(),
    val extras: Map<String,String> = emptyMap(),
    val checkedOn: Map<String, String> = emptyMap(),
    val terms: Map<String, TermDates> = emptyMap(),
    val holidayOverrides: Map<String, String> = emptyMap(),
) {
    private val termRanges by lazy { mapOf("main" to TermDates(start,end)) + terms }
    private val weekSets by lazy { courses.map { it.weeks }.distinct().associateWith(::parseWeeks) }
    private val byWeekday by lazy {
        (1..7).associateWith { day -> courses.filter { it.weekday == day || it.exams.isNotEmpty() } }
    }
    fun ranges() = termRanges
    fun setTerm(id: String, dates: TermDates) = if (id == "main") copy(start = dates.start, end = dates.end)
        else copy(terms = terms + (id to dates))
    fun toggle(key: String, today: LocalDate): Timetable {
        val done=key !in completed
        val state=work[key]?.let { WorkState.decode(it) }
        return copy(completed=if(done) completed+key else completed-key,
            checkedOn=if(done) checkedOn+(key to today.toString()) else checkedOn-key,
            work=if(state==null) work else work+(key to state.copy(
                checked=if(done) state.parts.indices.toSet() else emptySet()).encode()))
    }

    fun hasHomework(lesson: Lesson): Boolean {
        if (lesson.exam) return false
        val key = "${lesson.key}/homework"
        if (WorkState.decode(work[key]).cancelled) return false
        return extras[key]?.toBooleanStrictOrNull() ?: (lesson.course.homework &&
            lesson.date.toString() >= lesson.course.homeworkFrom)
    }

    fun setHomework(lesson: Lesson, enabled: Boolean): Timetable {
        require(!lesson.exam)
        val key = "${lesson.key}/homework"
        if (enabled == hasHomework(lesson)) return this
        return copy(extras = extras + (key to enabled.toString()), carried = carried - key,
            work = work - key, completed = completed - key, checkedOn = checkedOn - key)
    }

    // Retain already assigned work when editing a schedule or switching terms.
    fun preserveBeforeEdit(today: LocalDate): Timetable {
        val pending = assignmentsOn(today).filter { it.date < today }
        val dated=pending.filter { it.deadline!=null && WorkState.decode(work[it.key]).deadline==null }
        return copy(carried = carried + pending.associate { it.key to it.title },
            work=work+dated.associate { it.key to WorkState.decode(work[it.key]).copy(deadline=it.deadline).encode() })
    }

    fun workLabel(item:AssignedWork):String {
        val id=item.key.substringBefore('/')
        val taskId=item.key.substringAfterLast('/')
        val course=if(id=="weekly") courses.find { c->c.tasks.any { it.id==taskId } }
            else courses.find { it.owns(id) }
        val name=course?.shortName ?: item.title.substringBefore(" · ")
        val task=when {
            item.isReview -> "复习"
            taskId=="homework" -> course?.tasks?.find { it.isHomework }?.name ?: item.title.substringAfter(" · ")
            else -> course?.tasks?.find { it.id==taskId }?.name ?: item.title.substringAfter(" · ")
        }
        return "$name：$task"
    }

    fun assignmentsOn(today: LocalDate, forTaskGeneration: Boolean = false): List<AssignedWork> {
        val result = linkedMapOf<String, AssignedWork>()
        fun include(item: AssignedWork) {
            if (forTaskGeneration && !item.isCustomTask) return
            if(item.date>today || "${item.key}/issued" in extras) return
            if (item.isCustomTask && item.courseId != null && item.key !in work && item.key !in carried) {
                val from = extras["${item.courseId}/${item.key.substringAfterLast('/')}/taskFrom"]
                if (from != null && item.date.toString() < from) return
            }
            val deadline=(WorkState.decode(work[item.key]).deadline ?: item.deadline)?.takeIf { it>0 }
            result[item.key]=item.copy(deadline=deadline)
        }
        for ((key, title) in carried) {
            if (extras[key] == "false") continue
            val origin = key.substringBeforeLast('/')
            val target = adjustments[origin]?.target.orEmpty()
            if (target != "cancel") include(AssignedWork(key, LocalDate.parse(target.ifBlank { origin.substringAfter('/') }), title))
        }
        for(course in courses) {
            val range=termRanges[course.termId] ?: continue
            val monday=range.start.minusDays(range.start.dayOfWeek.value-1L)
            for(task in course.tasks.filter { !it.isHomework && it.fixedWeekday in 1..7 }) {
                val weeks=weekSets.getValue(course.weeks)
                var day=monday.plusDays(task.fixedWeekday-1L)
                for(week in 1..54) {
                    if(day>today || day>range.end) break
                    if(day>=range.start && week in weeks) {
                        val key="weekly/$day/${task.id}"
                        if(forTaskGeneration || day==today || task.deadline!=null || key in work)
                            include(AssignedWork(key,day,task.title(course.name),task.deadline?.on(day),course.id))
                    }
                    day=day.plusWeeks(1)
                }
            }
        }
        val dates = sortedSetOf<LocalDate>()
        val horizon = today.plusDays(courses.flatMap { it.tasks }.maxOfOrNull {
            if(it.isHomework && it.fixedWeekday in 1..7) 6L else (-it.offsetDays.toLong()).coerceAtLeast(0)
        } ?: 0L)
        for (range in ranges().values) {
            var d = range.start
            while (d <= minOf(horizon, range.end, range.start.plusWeeks(54))) {
                dates.add(d)
                d = d.plusDays(1)
            }
        }
        for (date in dates) {
            for (lesson in lessonsOn(date)) {
                if (lesson.exam) continue
                val tasks = if (forTaskGeneration) lesson.course.tasks
                    .filter { !it.isHomework && it.fixedWeekday == 0 }.sortedBy { it.startTime }
                    else lesson.assignments(hasHomework(lesson))
                for (task in tasks) {
                    val due = task.dateFor(date)
                    val from = when (task.id) {
                        "review" -> lesson.course.reviewFrom
                        "homework" -> ""
                        else -> if (forTaskGeneration || due == today || task.deadline!=null || "${lesson.key}/${task.id}" in work) "" else continue
                    }
                    if (from.isNotEmpty() && date < LocalDate.parse(from)) continue
                    include(AssignedWork("${lesson.key}/${task.id}", due, task.title(lesson.course.name),task.deadline?.on(due),lesson.course.id))
                }
            }
        }
        for (item in result.values.toList()) {
            if (!item.key.endsWith("/review")) continue
            val course=courses.find { it.id==item.key.substringBefore('/') } ?: continue
            var previous=item.key
            for ((i,interval) in course.intervals().withIndex()) {
                val last=checkedOn[previous]?.let(LocalDate::parse) ?: break
                val state=WorkState.decode(work[previous])
                if(state.rating=="掌握" || state.cancelled) break
                val next=last.plusDays(if(state.rating=="困难") 1L else interval.toLong())
                if(next>today) break
                previous="${item.key}~${i+1}"
                include(AssignedWork(previous,next,"${course.name} · 第${i+2}次复习"))
            }
        }
        return result.values.filter { forTaskGeneration || it.date==today || it.isReview || it.key.endsWith("/homework") || it.deadline!=null || it.key in carried }
            .filter { it.date==today || it.key !in completed || checkedOn[it.key]==today.toString() }
            .filterNot { WorkState.decode(work[it.key]).cancelled }
            .sortedWith(compareBy<AssignedWork> { it.key in completed }.thenBy { it.date })
    }

    fun importCourses(rows: List<Course>): Timetable {
        val existing = courses.mapTo(hashSetOf()) { it.termId to it.source }
        return rows.filter { existing.add(it.termId to it.source) }.fold(this) { table, course -> table.upsert(course) }
    }

    fun peers(course:Course) = courses.filter {
        it.id!=course.id && it.termId==course.termId && it.name.trim()==course.name.trim()
    }

    fun saveCourse(course:Course,today:LocalDate,sync:Boolean):Timetable {
        val old=courses.find { it.id==course.id }
        val adjusted=course.withHomework(course.homework).copy(
            reviewFrom=if(course.review && old?.review!=true) today.toString() else course.reviewFrom,
            homeworkFrom=if(course.homework && old?.homework!=true) today.toString() else course.homeworkFrom)
        val table=preserveBeforeEdit(today).upsert(adjusted)
        if(!sync) return table
        val source=table.courses.first { it.id==course.id }
        val group=source.settingsId.ifBlank { source.id }
        val matching=table.peers(source)+source
        val exams=matching.flatMap { it.exams }.distinctBy { it.id }
        return table.copy(courses=table.courses.map { target ->
            if(target !in matching) target else target.copy(
                settingsId=group,alias=source.alias,details=source.details,resources=source.resources,
                homework=source.homework,homeworkDeadline=source.homeworkDeadline,review=source.review,spacing=source.spacing,
                homeworkFrom=if(source.homework && !target.homework) today.toString() else target.homeworkFrom,
                reviewFrom=if(source.review && !target.review) today.toString() else target.reviewFrom,
                tasks=source.tasks,exams=exams)
        })
    }

    fun upsert(course: Course): Timetable {
        val old=courses.find { it.id==course.id }
        val shared=old?.exams.orEmpty().map { it.id }.toSet()
        val exams=course.exams.associateBy { it.id }
        val updated=if(shared.isEmpty()) this else copy(courses=courses.map { peer ->
            if(peer.id==course.id || peer.exams.none { it.id in shared }) peer
            else peer.copy(exams=peer.exams.mapNotNull { if(it.id in shared) exams[it.id] else it })
        })
        return updated.mergeCourse(course)
    }

    private fun mergeCourse(course: Course): Timetable {
        val other = if (course.custom || course.section !in 3..4) null else courses.firstOrNull {
            it.termId == course.termId && it.id != course.id && !it.custom && it.section + course.section == 7 &&
                it.weekday == course.weekday && it.name == course.name && parseWeeks(it.weeks) == parseWeeks(course.weeks)
        }
        if (other == null) return copy(courses = courses.filterNot { it.id == course.id } + course)
        fun firstEnabled(a: Boolean, fromA: String, b: Boolean, fromB: String) = when {
            a && b -> minOf(fromA, fromB)
            a -> fromA
            b -> fromB
            else -> ""
        }
        val merged = course.copy(
            mergedIds = listOf(course.mergedIds, other.id, other.mergedIds).filter(String::isNotBlank).joinToString(","),
            alias = course.alias.ifBlank { other.alias },
            exams = (course.exams + other.exams).distinctBy { it.id },
            settingsId = course.settingsId.ifBlank { other.settingsId },
            section = 3, first = sections.getValue(3).first, count = 4,
            homeworkDeadline=course.homeworkDeadline ?: other.homeworkDeadline,
            review = course.review || other.review, homework = course.homework || other.homework,
            reviewFrom = firstEnabled(course.review, course.reviewFrom, other.review, other.reviewFrom),
            homeworkFrom = firstEnabled(course.homework, course.homeworkFrom, other.homework, other.homeworkFrom),
            tasks = (course.tasks + other.tasks).distinctBy { it.id },
            details = course.details.ifBlank { other.details },
            spacing=course.spacing.ifBlank { other.spacing },
            resources=listOf(course.resources,other.resources).filter(String::isNotBlank).distinct().joinToString("\n"),
            location = listOf(course.location, other.location).filter { it.isNotBlank() }.distinct().joinToString(" / "),
            source = other.source.ifEmpty { course.source },
        )
        fun mergedKey(key: String) =
            if (key.startsWith(other.id + "/") && !key.startsWith(other.id+"/exam-")) course.id + key.removePrefix(other.id) else key
        val checks = checkedOn.entries.groupBy { mergedKey(it.key) }
            .mapValues { (_, dates) -> dates.maxOf { it.value } }
        return copy(courses = courses.filterNot { it.id == other.id || it.id == course.id } + merged,
            completed = completed.mapTo(mutableSetOf(), ::mergedKey), checkedOn = checks,
            carried = carried.mapKeys { mergedKey(it.key) },
            extras = extras.mapKeys { mergedKey(it.key) },
            work = work.mapKeys { mergedKey(it.key) },
            adjustments = adjustments.mapKeys { mergedKey(it.key) })
    }

    fun remove(course: Course) = copy(
        courses = courses.filterNot { it.id == course.id },
        completed = completed.filterNot { it.startsWith(course.id + "/") && it !in carried }.toSet(),
        adjustments = adjustments.filterKeys { !it.startsWith(course.id + "/") },
    )

    fun lessonsOn(date: LocalDate): List<Lesson> {
        if (courses.isEmpty()) return emptyList()
        val ranges = ranges()
        val holiday = when (holidayOverrides[date.toString()]) {
            "off" -> true
            "on" -> false
            else -> date.isHoliday()
        }
        val shown=hashSetOf<String>()
        return buildList {
            for (course in byWeekday.getValue(date.dayOfWeek.value)) {
                for(exam in course.exams) if(exam.date==date.toString() && shown.add(exam.id)) {
                    add(Lesson(course.copy(name = "${course.name} · ${exam.name}", location = exam.room,
                        customStart = exam.start, customEnd = exam.end), date, examId = exam.id))
                }
                val range = ranges[course.termId] ?: continue
                if (date !in range.start..range.end || course.weekday != date.dayOfWeek.value || holiday) continue
                val monday = range.start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val week = ((date.toEpochDay() - monday.toEpochDay()) / 7).toInt() + 1
                if (week !in weekSets.getValue(course.weeks)) continue
                val lesson = Lesson(course, date)
                val change = adjustments[lesson.key]
                if (change == null) add(lesson)
                else if (change.target.isBlank()) add(lesson.copy(course = change.applyTo(course)))
            }
            for ((key, change) in adjustments) if (change.target == date.toString()) {
                val course = courses.find { it.id == key.substringBefore('/') } ?: continue
                add(Lesson(change.applyTo(course), date, LocalDate.parse(key.substringAfter('/'))))
            }
        }.sortedBy { it.course.start }
    }
}

internal data class AssignedWork(val key: String, val date: LocalDate, val title: String, val deadline:Long?=null,
                                val courseId:String?=null) {
    val isReview get() = key.substringAfterLast('/').substringBefore('~')=="review"
    val isCustomTask get() = !isReview && !key.endsWith("/homework")
}
internal data class TermDates(val start: LocalDate, val end: LocalDate)
internal data class LessonChange(val name: String, val location: String, val start: String, val end: String,
                                val target: String = "") {
    fun applyTo(course: Course) = course.copy(name = name, location = location, customStart = start, customEnd = end)
}

internal data class Lesson(val course: Course, val date: LocalDate, val origin: LocalDate = date, val examId: String? = null) {
    val exam get() = examId!=null
    val key get() = examId ?: "${course.id}/$origin"
    val startMillis get() = date.atTime(course.start).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    fun assignments(homework: Boolean = course.homework) = buildList {
        if (exam) return@buildList
        if (course.review) add(CourseTask("review", "复习", ""))
        addAll(course.withHomework(homework).tasks.filter { it.isHomework || it.fixedWeekday==0 }
            .sortedBy { it.startTime })
    }
}

// 国务院办公厅公布的放假调休区间。未收录年份按固定日期及农历节日推算。
private val holidaysByYear = mapOf(
    2026 to listOf(101..103, 215..223, 404..406, 501..505, 619..621, 925..927, 1001..1007),
    2027 to listOf(101..103, 205..213, 403..405, 501..505, 609..609, 915..915, 1001..1007),
)

private fun LocalDate.isHoliday(): Boolean {
    val day = monthValue * 100 + dayOfMonth
    holidaysByYear[year]?.let { ranges -> return ranges.any { day in it } }
    val qingming = ((year % 100) * 0.2422 + 4.81).toInt() - (year % 100) / 4
    if (day == 101 || day == 400 + qingming || day in 501..502 || day in 1001..1003) return true
    val lunar = ChineseCalendar()
    lunar.timeInMillis = atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    if (lunar.get(ChineseCalendar.IS_LEAP_MONTH) != 0) return false
    val lunarDay = (lunar.get(ChineseCalendar.MONTH) + 1) * 100 + lunar.get(ChineseCalendar.DAY_OF_MONTH)
    return lunarDay in 101..103 || lunarDay == 505 || lunarDay == 815 ||
        (lunarDay >= 1229 && lunar.getActualMaximum(ChineseCalendar.DAY_OF_MONTH) == lunarDay % 100)
}
