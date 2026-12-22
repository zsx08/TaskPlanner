package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.task.TaskPriority

internal enum class FieldKind { TEXT, NOTES, DATE_TIME, CHOICE, GOAL, PROJECT }

internal data class FieldChoice(val value: String, val label: String)

private fun option(value: Enum<*>, label: String) = FieldChoice(value.name, label)

private fun options(vararg labels: String) = labels.map { FieldChoice(it, it) }

internal enum class EntryField(
    val label: String,
    val kind: FieldKind = FieldKind.TEXT,
    val choices: List<FieldChoice> = emptyList(),
    val advanced: Boolean = false,
    val managed: OptionKind? = null,
) {
    AREA("所属领域", FieldKind.CHOICE, managed = OptionKind.AREA),
    LOCATION("地点"),
    COURSE("关联课程"),
    AREA_MODE("项目领域来源"),
    SEQUENCE("顺承项目"),
    RETURN_AT("暂回想法库至"),
    INTEREST("兴趣 · 可自由跳过", FieldKind.CHOICE, options("是","否")),
    SUPER_GOAL("上属目标", FieldKind.GOAL),
    SUPER_PROJECT("上属项目", FieldKind.PROJECT),
    GOAL("关联目标", FieldKind.GOAL, advanced = true),
    PROJECT("关联项目", FieldKind.PROJECT, advanced = true),
    OUTCOME("预期成果", FieldKind.NOTES),
    COMPLETION_CRITERIA("完成标准", FieldKind.NOTES, advanced = true),
    NEXT_ACTION("下一步行动", advanced = true),
    MILESTONES("里程碑", FieldKind.NOTES,advanced=true),
    NATURE("旧版属性"), // Retain the key for older encrypted backups.
    IMPORTANCE("重要紧急性"),
    URGENCY("紧急性"),
    PRIORITY("优先级", FieldKind.CHOICE, TaskPriority.entries.map { option(it, it.name) }),
    COMMITMENT("阶段", FieldKind.CHOICE, IdeaStage.entries.map { option(it, it.label) }),
    VALUE("预期价值", FieldKind.NOTES, advanced = true),
    COST("所需资源与成本", FieldKind.NOTES, advanced = true),
    FEASIBILITY("可行性分析", FieldKind.NOTES, advanced = true),
    READY("启动条件已满足", FieldKind.CHOICE, options("是", "否"), advanced = true),
    QUICK("适合碎片时间", FieldKind.CHOICE, options("是", "否"), advanced = true),
    PLAN_DUE("计划已到期"),
    SOURCE_ID("来源条目"),
    RESULT_ID("转化结果"),
    ARCHIVE_REASON("归档原因"),
    EXECUTION("执行状态"),
    SCHEDULING("调度状态"),
    TIME_KIND("时间性质", FieldKind.CHOICE, options("固定时间", "截止期限", "灵活时间", "周期性")),
    EARLIEST_START("最早开始时间", FieldKind.DATE_TIME, advanced = true),
    DEADLINE("截止时间", FieldKind.DATE_TIME),
    PLAN_DATE("计划执行日期"),
    SILENT("关闭此条目提醒", FieldKind.CHOICE, options("是","否"),advanced=true),
    SLOT_ALERT("日程提前分钟（如 30,5）",advanced=true),
    DDL_ALERT("截止提前分钟（如 1440,120）",advanced=true),
    CUSTOM_ALERT("自定义提醒",FieldKind.DATE_TIME,advanced=true),
    ROUTINE_ALERT("例行提醒（如 08:00）",advanced=true),
    ROUTINE_END("结束日期"),
    EXCEPTIONS("例外日期"),
    START_CONDITION("启动条件"),
    ESTIMATED_MINUTES("预计耗时（分钟）"),
    REMAINING_MINUTES("剩余估时（分钟）"),
    ENERGY("消耗精力", FieldKind.CHOICE, options("极低", "低", "中", "高", "极高"), advanced = true),
    CONTEXT("执行情境", advanced = true),
    DEPENDENCIES("依赖关系", FieldKind.NOTES, advanced = true),
    REFERENCES("参考资料", FieldKind.NOTES, advanced = true),
    WILLINGNESS("执行意愿", FieldKind.CHOICE, options("高", "中", "低")),
    IDEA_REASON("产生原因", FieldKind.NOTES, advanced = true),
    EXPECTED_START("计划提醒时间", FieldKind.DATE_TIME),
    NEXT_REVIEW("下次审视", FieldKind.DATE_TIME, advanced = true),
    REPEAT_RULE("重复频率或条件"),
    ROUTINE_LOG("打卡记录"),
    ROUTINE_START("例行起始日"),
    PAUSED("暂停"),
    SUBTASK_PROGRESS("子任务"),
    TIME_BLOCKS("日程安排"),
    ARCHIVED_AT("归档时间"),
    HISTORY_LOG("历史记录"),
    ORDER("排列顺序"),
    BEGIN("起始日期",advanced=true),
    TARGET("目标数值",advanced=true),
    AMOUNT("当前数值",advanced=true),
    UNIT("单位",advanced=true),
    WEIGHT("项目内权重",advanced=true),
    JOURNAL("进度历史"),
    PROJECT_LOG("项目记录",FieldKind.NOTES,advanced=true),
    PROJECT_HOLD("暂停项目", FieldKind.CHOICE, options("是","否"),advanced=true),
    TOUCHED("最近推进"),
    HEART("从心",FieldKind.CHOICE,options("是","否")),
    HIDE_BOARD("在视图中隐藏项目"),
    HEART_LOG("从心每日记录"),
}

internal fun EntryType.fields(): List<EntryField> =
    when (this) {
        EntryType.EVENT -> listOf(LOCATION, AREA, PROJECT, REFERENCES)
        EntryType.TASK -> listOf(
            AREA, WILLINGNESS, IMPORTANCE, URGENCY, PRIORITY,
            TIME_KIND, DEADLINE, PLAN_DATE, EARLIEST_START, START_CONDITION, READY, QUICK,
            ENERGY, CONTEXT, DEPENDENCIES,
            REFERENCES, NEXT_ACTION, COMPLETION_CRITERIA,
        )
        EntryType.IDEA -> listOf(
            COMMITMENT, EXPECTED_START, WILLINGNESS, AREA,
            IDEA_REASON, START_CONDITION, READY, VALUE, COST, FEASIBILITY,
        )
        EntryType.GOAL -> listOf(SUPER_GOAL, AREA, WILLINGNESS, OUTCOME, COMPLETION_CRITERIA, DEADLINE, BEGIN,TARGET,AMOUNT,UNIT,MILESTONES)
        EntryType.PROJECT -> listOf(
            HEART, SUPER_PROJECT, GOAL, AREA, WILLINGNESS, OUTCOME, MILESTONES, NEXT_ACTION, COMPLETION_CRITERIA,
            DEADLINE, REFERENCES,BEGIN,PROJECT_LOG,PROJECT_HOLD,
        )
        EntryType.ROUTINE -> listOf(
            AREA, REPEAT_RULE, INTEREST, ENERGY, CONTEXT,
            NEXT_ACTION, COMPLETION_CRITERIA,
        )
    } + buildList {
        if(this@fields==EntryType.TASK || this@fields==EntryType.PROJECT) add(COURSE)
        if(this@fields in listOf(EntryType.GOAL,EntryType.ROUTINE,EntryType.IDEA)) add(REFERENCES)
        if(this@fields.hasSchedule) add(SLOT_ALERT)
        if(this@fields==EntryType.ROUTINE) add(ROUTINE_ALERT)
        if(this@fields in listOf(EntryType.TASK,EntryType.GOAL,EntryType.PROJECT)) add(DDL_ALERT)
        if(this@fields!=EntryType.IDEA) { add(CUSTOM_ALERT);add(SILENT) }
    }
