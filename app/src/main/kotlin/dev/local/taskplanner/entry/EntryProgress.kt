package dev.local.taskplanner.entry

import dev.local.taskplanner.task.TaskTimeBlock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

internal data class PlannerDay(val key: Int, val start: Long, val end: Long) {
    fun contains(instant: Long) = instant >= start && instant < end

    companion object {
        fun current(now: Long = System.currentTimeMillis()): PlannerDay {
            val calendar = Calendar.getInstance().apply { timeInMillis = now }
            val key = calendar.get(Calendar.YEAR) * 10000 +
                (calendar.get(Calendar.MONTH) + 1) * 100 + calendar.get(Calendar.DAY_OF_MONTH)
            calendar.set(Calendar.HOUR_OF_DAY, 0)
            calendar.set(Calendar.MINUTE, 0)
            calendar.set(Calendar.SECOND, 0)
            calendar.set(Calendar.MILLISECOND, 0)
            val start = calendar.timeInMillis
            calendar.add(Calendar.DAY_OF_MONTH, 1)
            return PlannerDay(key, start, calendar.timeInMillis)
        }
    }
}

internal enum class SubtaskStatus(val label: String, val symbol: String) {
    OPEN("未完成", ""), DONE("已完成", "✓"), WAITING("等待", "…"), STOPPED("已停止", "×"),
}

internal data class SubtaskProgress(
    val status: SubtaskStatus = SubtaskStatus.OPEN,
    val condition: String = "",
    val completedOn: Int? = null,
    val completedAt: Long? = null,
    val name: String = "", val note: String = "", val depends: Int? = null, val remind: Long? = null,
    val taskId: String? = null, val deployed: Boolean = false,
) {
    fun toggleCompletion(now: Long): SubtaskProgress = when (status) {
        SubtaskStatus.STOPPED -> this
        SubtaskStatus.DONE -> reset()
        else -> copy(status = SubtaskStatus.DONE, condition = "", completedOn = PlannerDay.current(now).key,
            completedAt = now, remind = null)
    }

    fun reset() = SubtaskProgress(name = name, note = note, depends = depends, taskId = taskId, deployed = deployed)
}

internal data class EntryProgress(
    val count: Int = 1,
    val marked: Map<Int, SubtaskProgress> = emptyMap(),
    val stoppedOn: Int? = null,
) {
    fun forDay(day: PlannerDay, daily: Boolean): EntryProgress {
        if (!daily) return this
        return copy(marked = marked.mapValues { (_,s) ->
            if (s.status == SubtaskStatus.DONE && s.completedOn != day.key) s.reset() else s
        }.filterValues { it != SubtaskProgress() })
    }

    fun normalized(count: Int, day: PlannerDay): EntryProgress {
        val valid = marked.filterKeys { it in 0 until count }.mapValues { (_,s) ->
            if (s.depends != null && s.depends >= count) s.copy(depends = null) else s
        }.filterValues { it != SubtaskProgress() }
        val state = EntryProgress(count,valid)
        return state.copy(stoppedOn = if (state.stopped || state.partial) stoppedOn ?: day.key else null)
    }

    fun prerequisitesDone(index: Int): Boolean {
        var parent = marked[index]?.depends
        var steps = 0
        while (parent != null) {
            val prerequisite = marked[parent]
            if (prerequisite?.status != SubtaskStatus.DONE || ++steps > marked.size) return false
            parent = prerequisite.depends
        }
        return true
    }

    // Keep original indices for callbacks when completed or blocked boxes disappear.
    fun visibleProjectSubtasks(): List<Int> {
        val blocked = marked.keys.filter { index ->
            index in 0 until count && (marked[index]?.status == SubtaskStatus.DONE || !prerequisitesDone(index))
        }.sorted()
        // A sparse list avoids allocating one element per unnamed subtask.
        val gaps = blocked.mapIndexed { offset, index -> index - offset }
        return object : AbstractList<Int>() {
            override val size = count - gaps.size
            override fun get(index: Int): Int {
                if (index !in indices) throw IndexOutOfBoundsException()
                var low = 0
                var high = gaps.size
                while (low < high) {
                    val mid = (low + high) ushr 1
                    if (gaps[mid] <= index) low = mid + 1 else high = mid
                }
                return index + low
            }
        }
    }

    fun reset() = copy(marked = marked.mapValues { it.value.reset() }.filterValues { it != SubtaskProgress() }, stoppedOn = null)
    fun swap(a: Int,b: Int): EntryProgress {
        fun move(i: Int) = when(i) { a -> b; b -> a; else -> i }
        return copy(marked = marked.mapKeys { move(it.key) }.mapValues { (_,s) -> s.copy(depends = s.depends?.let(::move)) })
    }
    fun canDepend(index: Int, target: Int): Boolean {
        val visited = mutableSetOf(index)
        var next: Int? = target
        while (next != null) {
            if (!visited.add(next)) return false
            next = marked[next]?.depends
        }
        return true
    }

    fun change(index: Int, value: SubtaskProgress, day: PlannerDay): EntryProgress =
        copy(marked = marked + (index to value)).normalized(count, day)

    fun encode(): String {
        val updates = JSONObject()
        for ((index, state) in marked) {
            updates.put(index.toString(), JSONObject().put("status", state.status.name)
                .put("taskId",state.taskId).put("deployed",state.deployed.takeIf { it })
                .put("name", state.name).put("note", state.note).put("depends", state.depends).put("remind",state.remind)
                .put("condition", state.condition).put("completedOn", state.completedOn).put("completedAt", state.completedAt))
        }
        return JSONObject().put("count", count).put("marked", updates).put("stoppedOn", stoppedOn).toString()
    }

    companion object {
        fun decode(raw: String?): EntryProgress {
            if (raw.isNullOrBlank()) return EntryProgress()
            val payload = JSONObject(raw)
            val count = payload.optInt("count", 1).coerceAtLeast(1)
            val states = payload.optJSONObject("marked") ?: JSONObject()
            val byIndex = states.keys().asSequence().mapNotNull { key ->
                val index = key.toIntOrNull()?.takeIf { it in 0 until count } ?: return@mapNotNull null
                val item = states.optJSONObject(key) ?: return@mapNotNull null
                val status = SubtaskStatus.entries.firstOrNull { it.name == item.optString("status") }
                    ?: return@mapNotNull null
                index to SubtaskProgress(status, item.optString("condition"), item.optInt("completedOn").takeIf { it != 0 },
                    item.optLong("completedAt").takeIf { it > 0 }, item.optString("name"),item.optString("note"),
                    item.optInt("depends",-1).takeIf { it in 0 until count },item.optLong("remind").takeIf { it > 0 },
                    item.optString("taskId").takeIf { it.isNotBlank() },item.optBoolean("deployed"))
            }.toMap()
            return EntryProgress(count, byIndex, payload.optInt("stoppedOn").takeIf { it != 0 })
        }
    }
}

internal val EntryType.hasProgress: Boolean
    get() = hasSchedule || this == EntryType.PROJECT

internal val EntryType.hasSchedule: Boolean
    get() = this == EntryType.TASK || this == EntryType.ROUTINE || this == EntryType.EVENT

internal val PlannerEntry.isDaily: Boolean
    get() = type == EntryType.ROUTINE

internal val PlannerEntry.isArchived: Boolean
    get() = properties.containsKey(EntryField.ARCHIVED_AT)

internal val PlannerEntry.fromHeart get() = type==EntryType.PROJECT && properties[EntryField.HEART]=="是"

// Today's check belongs to the dated record, never to the project's completion state.
internal data class ProjectDay(val done:Boolean=false,val summary:String="")

internal fun projectDays(raw:String?):Map<String,ProjectDay> {
    if(raw.isNullOrBlank()) return emptyMap()
    val json=JSONObject(raw)
    return json.keys().asSequence().associateWith { key ->
        val record=json.getJSONObject(key)
        ProjectDay(record.optBoolean("done"),record.optString("summary"))
    }
}

internal fun writeProjectDay(raw:String?,date:String,record:ProjectDay):String {
    val json=if(raw.isNullOrBlank()) JSONObject() else JSONObject(raw)
    if(record==ProjectDay()) json.remove(date)
    else json.put(date,JSONObject().put("done",record.done).put("summary",record.summary))
    return if(json.length()==0) "" else json.toString()
}

internal fun PlannerEntry.todayProgress(day:PlannerDay):EntryProgress {
    if(!fromHeart) return progress(day)
    val record=projectDays(properties[EntryField.HEART_LOG])[day.start.localDate().toString()]
    return if(record?.done==true) EntryProgress(marked=mapOf(0 to SubtaskProgress(SubtaskStatus.DONE,completedOn=day.key)))
        else EntryProgress()
}

internal fun PlannerEntry.toggleProjectDay(day:PlannerDay):PlannerEntry {
    require(fromHeart && !isArchived && !inInbox)
    val key=day.start.localDate().toString()
    val raw=properties[EntryField.HEART_LOG]
    val old=projectDays(raw)[key] ?: ProjectDay()
    val log=writeProjectDay(raw,key,old.copy(done=!old.done))
    val next=properties.toMutableMap()
    if(log.isEmpty()) next.remove(EntryField.HEART_LOG) else next[EntryField.HEART_LOG]=log
    next[EntryField.TOUCHED]=System.currentTimeMillis().toString()
    return copy(properties=next)
}

// Omit the progress field for empty projects. Stored task counters always stay positive.
internal fun PlannerEntry.progress(day: PlannerDay): EntryProgress = when {
    fromHeart -> EntryProgress()
    type==EntryType.PROJECT && properties[EntryField.SUBTASK_PROGRESS].isNullOrBlank() -> EntryProgress(0)
    else -> EntryProgress.decode(properties[EntryField.SUBTASK_PROGRESS]).forDay(day, isDaily)
}

internal fun PlannerEntry.timeBlocks(): List<TaskTimeBlock> = readSchedule(properties[EntryField.TIME_BLOCKS])
    .mapNotNull { it.toTimeBlock(id) }

internal data class ScheduleSlot(
    val id: UUID = UUID.randomUUID(),
    val start: Long? = null,
    val end: Long? = null,
    val result: String = "", val note: String = "",
) {
    val empty: Boolean get() = start == null && end == null

    fun toTimeBlock(entryId: UUID): TaskTimeBlock? {
        val from = start ?: return null
        if (end != null && end <= from) return null
        return TaskTimeBlock(id, entryId, from, end)
    }
}

internal fun readSchedule(raw: String?): List<ScheduleSlot> {
    if (raw.isNullOrBlank()) return emptyList()
    val array = JSONArray(raw)
    return List(array.length()) { index ->
        val item = array.getJSONObject(index)
        ScheduleSlot(
            UUID.fromString(item.getString("id")),
            item.optString("start").toLongOrNull(), item.optString("end").toLongOrNull(),
            item.optString("result"),item.optString("note"),
        )
    }
}

internal fun List<ScheduleSlot>.encodeSchedule(): String {
    val array = JSONArray()
    for (slot in this) array.put(JSONObject().put("id", slot.id.toString()).put("start", slot.start).put("end", slot.end)
        .put("result",slot.result).put("note",slot.note))
    return array.toString()
}
