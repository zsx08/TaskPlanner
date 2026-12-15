package dev.local.taskplanner.entry

import java.util.UUID

internal enum class OptionKind(val label: String) {
    NATURE("旧版选项"),
    AREA("所属领域"),
}

internal data class ManagedOption(
    val id: String,
    val kind: OptionKind,
    val label: String,
    val active: Boolean = true,
) {
    companion object {
        fun create(kind: OptionKind, label: String) = ManagedOption(UUID.randomUUID().toString(), kind, label)
    }
}

internal fun defaultManagedOptions(): List<ManagedOption> = listOf("学习与成长", "工作", "健康", "家庭", "人际", "财务", "日常生活")
        .map { ManagedOption.create(OptionKind.AREA, it) }
