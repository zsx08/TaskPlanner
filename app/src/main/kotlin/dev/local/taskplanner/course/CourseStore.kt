package dev.local.taskplanner.course

import android.content.Context
import android.util.AtomicFile
import dev.local.taskplanner.entry.EntryStore
import dev.local.taskplanner.entry.PlannerEntry
import dev.local.taskplanner.entry.atMinute
import dev.local.taskplanner.entry.reconcileTasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

internal class CourseStore(private val context: Context) {
    private val file = AtomicFile(File(context.filesDir, "timetable.json"))

    fun read(): Timetable = EntryStore(context).use { read(it) }

    fun read(store: EntryStore): Timetable {
        val live = store.syncValue("timetable")
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists())
            return live?.let { decodeTimetable(JSONObject(it)) } ?: Timetable()
        val raw = file.readFully().toString(Charsets.UTF_8)
        val decoded = decodeTimetable(JSONObject(live ?: raw))
        if (!store.writableDatabase.inTransaction()) {
            store.transaction {
                if (store.syncValue("timetable") == null) store.setSyncValue("timetable", raw)
                store.setSyncValue("legacy-timetable",raw)
            }
            if (store.syncValue("legacy-timetable") == raw) file.delete()
        }
        return decoded
    }

    // Save the occurrence marker and its entire task tree in one transaction. A marker
    // stays after a direct deletion so refreshing the schedule cannot recreate the task.
    fun refresh(value: Timetable? = null, today: LocalDate = LocalDate.now()): Pair<Timetable,List<PlannerEntry>?> {
        fun rows(table: Timetable) = dev.local.taskplanner.sync.PlannerData(emptyList(), emptyList(), table).records()
        return EntryStore(context).use { store ->
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) read(store)
            store.transaction {
                val before = read(store)
                val (table, tasks) = (value ?: before).issueCourseTasks(today,before)
                if (table != before) {
                    val old = rows(before)
                    val next = rows(table)
                    store.markChanged((old.keys + next.keys).filter { old[it] != next[it] })
                    store.setSyncValue("timetable", table.toJson().toString())
                }
                if (tasks.isEmpty()) return@transaction table to null
                val existing = store.entries().mapTo(hashSetOf()) { it.id }
                val fresh = tasks.filterNot { it.id in existing }
                val tree = reconcileTasks(emptyList(),fresh,today.atMinute(0)).filterNot { it.id in existing }
                store.saveAll(tree,track=false)
                // Both devices can create the same task offline. An untouched copy
                // must always lose to an actual edit or deletion on the other device.
                store.markChanged(tree.map { "entry/${it.id}" },time=COURSE_TASK_CREATED)
                table to store.entries()
            }
        }
    }
}

internal const val COURSE_TASK_CREATED = 1L


internal fun decodeTimetable(json: JSONObject): Timetable {
    fun strings(key: String): Map<String, String> {
        val values = json.optJSONObject(key) ?: return emptyMap()
        return values.keys().asSequence().associateWith { values.getString(it) }
    }
    val marks = json.getJSONArray("completed")
    val adjustments = json.optJSONArray("adjustments") ?: JSONArray()
    return Timetable(
        start = LocalDate.parse(json.getString("start")),
        end = LocalDate.parse(json.getString("end")),
        courses = json.getJSONArray("courses").objects().map { it.toCourse() },
        carried = strings("carried"), checkedOn = strings("checkedOn"),
        work = strings("work"),
        extras = strings("extras"),
        terms = strings("terms").mapValues { (_, range) ->
            TermDates(LocalDate.parse(range.substringBefore('/')), LocalDate.parse(range.substringAfter('/')))
        },
        holidayOverrides = strings("holidayOverrides"),
        completed = (0 until marks.length()).mapTo(mutableSetOf()) { marks.getString(it) },
        adjustments = adjustments.objects().associate {
            it.getString("key") to LessonChange(it.getString("name"), it.optString("location"),
                it.getString("start"), it.getString("end"), it.optString("target"))
        },
    )
}

internal fun Timetable.toJson(): JSONObject =
    JSONObject().put("start", start.toString()).put("end", end.toString())
            .put("courses", JSONArray(courses.map { it.toJson() }))
            .put("adjustments", JSONArray(adjustments.map { (key, change) ->
                JSONObject().put("key", key).put("name", change.name).put("location", change.location)
                    .put("start", change.start).put("end", change.end).put("target",change.target)
            }))
            .put("completed", JSONArray(completed))
            .put("work",JSONObject(work))
            .put("extras",JSONObject(extras))
            .put("carried", JSONObject(carried)).put("checkedOn", JSONObject(checkedOn))
            .put("terms", JSONObject(terms.mapValues { "${it.value.start}/${it.value.end}" }))
            .put("holidayOverrides", JSONObject(holidayOverrides))

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun Course.toJson(): JSONObject = JSONObject()
    .put("id", id).put("name", name).put("weekday", weekday).put("section", section)
    .put("first", first).put("count", count).put("weeks", weeks).put("location", location)
    .put("details", details).put("review", review).put("homework", homework)
    .put("spacing",spacing).put("resources",resources)
    .put("reviewFrom", reviewFrom).put("homeworkFrom", homeworkFrom).put("termId", termId)
    .put("customStart", customStart).put("customEnd", customEnd).put("source", source)
    .put("exams",JSONArray(exams.map {
        JSONObject().put("id",it.id).put("name",it.name).put("date",it.date)
            .put("start",it.start).put("end",it.end).put("room",it.room)
    }))
    .put("homeworkDeadline",homeworkDeadline?.jsonRule())
    .put("alias",alias).put("settingsId",settingsId).put("mergedIds",mergedIds)
    .put("tasks", JSONArray(tasks.map {
        JSONObject().put("id", it.id).put("name", it.name).put("time", it.time).put("offsetDays", it.offsetDays).put("fixedWeekday",it.fixedWeekday).put("deadline",it.deadline?.jsonRule())
    }))

private fun CourseDeadline.jsonRule()=JSONObject().put("days",days).put("time",time).put("from",from)
private fun JSONObject.rule(key:String)=optString(key).takeIf { it.startsWith("{") }?.let {
    val data=JSONObject(it)
    CourseDeadline(data.getInt("days"),data.getString("time"),data.optString("from"))
}

private fun JSONObject.toCourse() = Course(
    id = getString("id"), name = getString("name"), weekday = getInt("weekday"),
    section = getInt("section"), first = getInt("first"), count = getInt("count"),
    weeks = getString("weeks"), location = optString("location"), details = optString("details"),
    review = optBoolean("review"), homework = optBoolean("homework"),
    spacing=optString("spacing"),resources=optString("resources"),
    reviewFrom = optString("reviewFrom"), homeworkFrom = optString("homeworkFrom"),
    termId = optString("termId","main"),
    customStart = optString("customStart"), customEnd = optString("customEnd"), source = optString("source"),
    homeworkDeadline=rule("homeworkDeadline"),alias=optString("alias"),settingsId=optString("settingsId"),mergedIds=optString("mergedIds"),
    exams=if(has("exams")) JSONArray(optString("exams")).objects().map {
        CourseExam(it.getString("id"),it.getString("name"),it.getString("date"),it.getString("start"),
            it.getString("end"),it.optString("room"))
    } else optString("examDate").takeIf { it.isNotBlank() }?.let { date ->
        listOf(CourseExam(id=getString("id")+"/exam-"+date,date=date,start=optString("examStart","09:00"),
            end=optString("examEnd","11:00"),room=optString("examRoom")))
    }.orEmpty(),
    tasks = getJSONArray("tasks").objects().map {
        CourseTask(it.getString("id"), it.getString("name"), it.getString("time"), it.optInt("offsetDays"),it.optInt("fixedWeekday"),it.rule("deadline"))
    },
)
