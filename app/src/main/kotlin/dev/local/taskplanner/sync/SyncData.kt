package dev.local.taskplanner.sync

import dev.local.taskplanner.course.*
import dev.local.taskplanner.entry.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal typealias Fields = Map<String, String>
internal typealias Records = Map<String, Fields>

internal data class PlannerData(
    val entries: List<PlannerEntry>, val options: List<ManagedOption>, val timetable: Timetable,
) {
    fun records(): Records = buildMap {
        for (item in this@PlannerData.entries) {
            val row = item.properties.mapKeys { it.key.name }.toMutableMap()
            row["title"] = item.title
            row["desc"] = item.description
            row["type"] = item.type.name
            row["inbox"] = item.inInbox.toString()
            row.remove("ROUTINE_LOG")?.let { text ->
                val log = JSONObject(text)
                for (date in log.keys()) row["check/$date"] = log.getString(date)
            }
            row.remove("SUBTASK_PROGRESS")?.let { raw ->
                val state = JSONObject(raw)
                row["count"] = state.getInt("count").toString()
                if (state.has("stoppedOn")) row["stoppedOn"] = state.getInt("stoppedOn").toString()
                val marks = state.getJSONObject("marked")
                // Subtasks are append/truncate only. Each position has a stable key within the entry.
                for (i in marks.keys()) row["sub/$i"] = marks.getJSONObject(i).toString()
            }
            put("entry/${item.id}", row)
        }
        for (o in options) put("option/${o.id}", mapOf("kind" to o.kind.name, "label" to o.label, "active" to o.active.toString()))
        val table = timetable.toJson()
        for ((id, dates) in timetable.terms) put("semester/$id", mapOf("range" to "${dates.start}/${dates.end}"))
        for ((date, mode) in timetable.holidayOverrides) put("holiday/$date", mapOf("mode" to mode))
        put("term", mapOf("start" to timetable.start.toString(), "end" to timetable.end.toString()))
        for ((list, prefix, key) in listOf(Triple("courses","course/","id"), Triple("adjustments","change/","key"))) {
            val array = table.getJSONArray(list)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                put(prefix + obj.getString(key), obj.keys().asSequence().associateWith { obj.get(it).toString() })
            }
        }
        for ((key, title) in timetable.carried) put("carry/$key", mapOf("title" to title))
        for ((key, detail) in timetable.work) put("work/$key", mapOf("detail" to detail))
        for ((key, value) in timetable.extras) put("extra/$key",mapOf("value" to value))
        for (key in timetable.completed) put("done/$key", buildMap {
            put("done", "1")
            timetable.checkedOn[key]?.let { put("date", it) }
        })
    }
}

internal fun Records.toData(): PlannerData {
    val entries = mutableListOf<PlannerEntry>()
    val options = mutableListOf<ManagedOption>()
    val courses = JSONArray()
    val adjustments = JSONArray()
    val marks = JSONArray()
    val carried = JSONObject()
    val work = JSONObject()
    val extras = JSONObject()
    val checked = JSONObject()
    val terms = JSONObject()
    val holidays = JSONObject()
    for ((key, row) in this) {
        val id = key.substringAfter('/')
        when (key.substringBefore('/')) {
            "entry" -> {
                val fields = row.filterKeys { it !in setOf("title","desc","type","inbox","count","stoppedOn") && !it.startsWith("sub/") && !it.startsWith("check/") }
                    .mapKeys { EntryField.valueOf(it.key) }.toMutableMap()
                val checks = row.filterKeys { it.startsWith("check/") }.mapKeys { it.key.substringAfter('/') }
                if (checks.isNotEmpty()) fields[EntryField.ROUTINE_LOG] = JSONObject(checks).toString()
                row["count"]?.let { raw ->
                    val count = raw.toInt().also { require(it > 0) }
                    val marked = JSONObject()
                    for ((name, text) in row) if (name.startsWith("sub/")) {
                        val index = name.substringAfter('/').toInt()
                        require(index in 0 until count)
                        marked.put(index.toString(), JSONObject(text))
                    }
                    val progress = JSONObject().put("count", count).put("marked", marked)
                        .put("stoppedOn", row["stoppedOn"]?.toInt())
                    fields[EntryField.SUBTASK_PROGRESS] = progress.toString()
                }
                val entry = PlannerEntry(UUID.fromString(id), EntryType.valueOf(row.getValue("type")),
                    row.getValue("title"), row.getValue("desc"), fields, row.getValue("inbox").toBooleanStrict())
                require(entry.title.isNotBlank())
                entry.timeBlocks()
                entries.add(entry)
            }
            "option" -> options.add(ManagedOption(id, OptionKind.valueOf(row.getValue("kind")),
                row.getValue("label"), row.getValue("active").toBooleanStrict()))
            "course" -> {
                require(row["id"] == id)
                val obj = JSONObject(row)
                for (name in listOf("weekday", "section", "first", "count")) obj.put(name, row.getValue(name).toInt())
                for (name in listOf("homework", "review")) obj.put(name, row.getValue(name).toBooleanStrict())
                courses.put(obj.put("tasks", JSONArray(row.getValue("tasks"))))
            }
            "change" -> adjustments.put(JSONObject(row))
            "carry" -> carried.put(id, row.getValue("title"))
            "work" -> work.put(id,row.getValue("detail"))
            "extra" -> extras.put(id,row.getValue("value"))
            "semester" -> terms.put(id, row.getValue("range"))
            "holiday" -> holidays.put(id, row.getValue("mode"))
            "done" -> {
                marks.put(id)
                row["date"]?.let { checked.put(id, it) }
            }
            "term" -> Unit
            else -> error("Unknown data version")
        }
    }
    val table = decodeTimetable(JSONObject(getValue("term")).put("courses", courses)
        .put("adjustments", adjustments).put("completed", marks).put("work",work).put("extras",extras)
        .put("carried", carried).put("checkedOn", checked).put("terms", terms).put("holidayOverrides", holidays))
    require(table.end >= table.start)
    table.courses.forEach { parseWeeks(it.weeks); require(it.start < it.end) }
    return PlannerData(entries, options, table)
}

internal fun Records.encode(): String = JSONObject(this).toString()
internal fun String.decodeRecords(): Records {
    val json = JSONObject(this)
    return json.keys().asSequence().associateWith { key ->
        val obj = json.getJSONObject(key)
        obj.keys().asSequence().associateWith { obj.getString(it) }
    }
}

internal data class Difference(val key: String, val field: String?, val title: String, val here: String?, val there: String?,
                               val branch: Int = 0)
internal data class Merge(val records: Records, val conflicts: List<Difference>)

// Compare each endpoint to the last acknowledged state. Never infer an edit from a device clock.
internal fun merge(base: Records, local: Records, remote: Records, choices: Map<Difference, Boolean> = emptyMap(), newer: ((String) -> Boolean)? = null): Merge {
    val conflicts = mutableListOf<Difference>()
    val output = linkedMapOf<String, Fields>()
    for (key in local.keys + remote.keys + base.keys) {
        val a = local[key]
        val b = remote[key]
        val old = base[key]
        val name = (a ?: b ?: old).orEmpty().let { it["title"] ?: it["name"] ?: it["label"] ?: if (key == "term") "学期时间" else key }
        fun choose(field: String?, left: String?, right: String?): Boolean {
            val diff = Difference(key, field, name, left, right)
            return choices[diff] ?: newer?.invoke(key) ?: run { conflicts.add(diff); true }
        }
        val row = when {
            a == b || b == old -> a
            a == old -> b
            old == null && newer != null -> if (newer(key)) a else b
            a == null || b == null -> if (choose(null, a?.let { "保留修改" }, b?.let { "保留修改" })) a else b
            a["type"] != b["type"] || a["count"] != b["count"] || key == "term" ||
                a["ARCHIVED_AT"] != b["ARCHIVED_AT"] || a["COMMITMENT"] != b["COMMITMENT"] ->
                if (choose(null, JSONObject(a).toString(), JSONObject(b).toString())) a else b
            else -> buildMap {
                for (f in a.keys + b.keys) {
                    val left = a[f]
                    val right = b[f]
                    val value = when {
                        left == right || right == old?.get(f) -> left
                        left == old?.get(f) -> right
                        f == "TOUCHED" && left != null && right != null ->
                            if ((left.toLongOrNull() ?: 0L) > (right.toLongOrNull() ?: 0L)) left else right
                        f == "HEART_LOG" && newer != null -> {
                            val prior = projectDays(old?.get(f))
                            val localDays = projectDays(left)
                            val cloudDays = projectDays(right)
                            val log = JSONObject()
                            for (day in localDays.keys + cloudDays.keys) {
                                val l = localDays[day]
                                val r = cloudDays[day]
                                val kept = when {
                                    l == r || r == prior[day] -> l
                                    l == prior[day] -> r
                                    newer(key) -> l
                                    else -> r
                                } ?: continue
                                log.put(day, JSONObject().put("done", kept.done).put("summary", kept.summary))
                            }
                            log.takeIf { it.length() > 0 }?.toString()
                        }
                        choose(f, left, right) -> left
                        else -> right
                    }
                    if (value != null) put(f, value)
                }
            }
        }
        if (row != null) output[key] = row
    }
    // Independently installed apps create different IDs for default areas and imported courses.
    val aliases = mutableMapOf<String, String>()
    val active = mutableMapOf<Pair<String?,String>, String>()
    val sources = mutableMapOf<String, String>()
    for (key in remote.keys + output.keys) {
        val row = output[key] ?: continue
        val id = key.substringAfter('/')
        if (key.startsWith("option/") && row["active"] == "true") {
            val unique = row["kind"] to row.getValue("label").lowercase()
            val kept = active.getOrPut(unique) { id }
            if (kept != id) {
                aliases[id] = kept
                output.remove(key)
            }
        }
        if (key.startsWith("course/") && !row["source"].isNullOrBlank()) {
            val kept = sources.getOrPut((row["termId"] ?: "main") + "/" + row.getValue("source")) { id }
            if (kept != id) {
                val other = output.getValue("course/$kept")
                if (row - "id" != other - "id") {
                    val diff = Difference(key, "course", row.getValue("name"), JSONObject(row).toString(), JSONObject(other).toString())
                    val keep = choices[diff] ?: newer?.invoke(key)
                    if (keep == null) conflicts.add(diff)
                    if (keep == true) output["course/$kept"] = row + ("id" to kept)
                }
                aliases[id] = kept
                output.remove(key)
            }
        }
    }
    for ((key, row) in output.toMap()) {
        if (key.startsWith("entry/")) {
            val changed = row.toMutableMap()
            for (field in listOf("AREA", "NATURE", "COURSE")) row[field]?.let { aliases[it] }?.let { changed[field] = it }
            for (field in listOf("GOAL", "PROJECT")) {
                val parent = row[field] ?: continue
                if ("entry/$parent" in base && "entry/$parent" !in output) changed.remove(field)
            }
            output[key] = changed
        }
        if (key.startsWith("extra/") && (key.endsWith("/homework") || key.endsWith("/issued") || key.endsWith("/taskFrom"))) {
            val id = key.substringAfter('/').substringBefore('/')
            aliases[id]?.let { kept ->
                output.remove(key)
                output.putIfAbsent("extra/$kept/" + key.substringAfter("extra/$id/"), row)
            }
        }
        if (key.startsWith("done/") || key.startsWith("change/") || key.startsWith("carry/") || key.startsWith("work/")) {
            val lesson = key.substringAfter('/')
            val course = lesson.substringBefore('/')
            // Weekly tasks and exams have stable keys independent of any one course.
            if (course == "weekly" || course == "exam") continue
            val kept = aliases[course] ?: course
            if ("course/$kept" !in output && "carry/$lesson" !in output) output.remove(key)
            else if (course != kept) {
                output.remove(key)
                val updated = kept + lesson.removePrefix(course)
                output[key.substringBefore('/') + "/" + updated] = if ("key" in row) row + ("key" to updated) else row
            }
        }
    }
    return Merge(output, conflicts)
}
