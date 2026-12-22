package dev.local.taskplanner.entry

internal fun validateEntryInput(
    type: EntryType, values: Map<String,String>, count: Int?, minimumCount: Int,
    inInbox: Boolean, archived: Boolean, plan: Boolean, weighted: Boolean, heart: Boolean,
    slots: List<ScheduleSlot>, drafts: Map<String,String>, now: Long,
): String? {
    if (plan && !inInbox && !archived &&
        (values[EntryField.EXPECTED_START.name]?.toLongOrNull() ?: 0L) <= now) {
        return "请选择未来的计划提醒时间。"
    }
    if(weighted && !values[EntryField.WEIGHT.name].isNullOrBlank() &&
        values[EntryField.WEIGHT.name]?.toDoubleOrNull()?.let { it.isFinite() && it>0 } != true) {
        return "项目内权重请填写正数，留空默认为 1。"
    }
    if(!inInbox && type==EntryType.GOAL && listOf(EntryField.TARGET,EntryField.AMOUNT).any { f->
        val v=values[f.name].orEmpty()
        v.isNotBlank() && v.toDoubleOrNull()?.let { it.isFinite() && (it>0 || it==0.0 && f==EntryField.AMOUNT) }!=true
    }) {
        return "目标值应大于零，当前值可从零开始"
    }
    if (type in listOf(EntryType.PROJECT,EntryType.TASK) && count != null && count > 10000) {
        return "单次拆分最多支持 10000 个直属子任务。"
    }
    if(!inInbox && propertiesInvalid(values,type.fields(),type)) {
        return "检查结束日期、提醒时间（08:00）和提前分钟（0～43200，逗号分隔）"
    }
    if (type.hasProgress && !heart && (count == null || count < minimumCount)) {
        return "子任务数至少为 $minimumCount。"
    }
    if (type.hasSchedule && slots.any { it.invalidInput(drafts) }) {
        return "请检查日程时间，年份填 4 位，其余填 1–2 位。"
    }
    return null
}
