package com.gao.fcmmonitor

import androidx.compose.runtime.Composable

/**
 * 一组设置行。
 *
 * 加一项 = 在 `build` 里多写一行 `row(...)` 或 `toggle(...)`，行间的分隔线由这里自动插，
 * 不用再手写 `HRule(startIndent = 16)`；行数、顺序改了也不用回头补/删分隔线。
 *
 * `build` 本身是 `@Composable` 的，所以行里要用 `remember`、`produceState` 之类的状态也能直接写。
 *
 * 需要特殊内容（自定义行、三态判断、多控件拼一行）时用 `custom { ... }`。
 */
class SettingsGroupScope internal constructor() {
    internal val slots = ArrayList<@Composable () -> Unit>(6)

    fun row(
        title: String,
        subtitle: String? = null,
        value: String? = null,
        arrow: Boolean = false,
        onClick: (() -> Unit)? = null
    ) {
        slots += { SettingsRow(title, subtitle, value, arrow, onClick) }
    }

    fun toggle(
        title: String,
        subtitle: String? = null,
        checked: () -> Boolean,
        onChange: (Boolean) -> Unit
    ) {
        slots += { SettingsSwitch(title, subtitle, checked, onChange) }
    }

    fun custom(content: @Composable () -> Unit) {
        slots += content
    }
}

/**
 * 设置页的一个分组：可选的小标题 + 一张圆角卡片，卡片里的行自动带分隔线。
 *
 * ```
 * SettingsGroup("权限") {
 *     row("提权方式", subtitle = "...", value = "自动", arrow = true) { pickPriv = true }
 *     toggle("自动启动", checked = autostart) { autostart = it }
 * }
 * ```
 */
@Composable
fun SettingsGroup(
    title: String? = null,
    first: Boolean = false,
    build: @Composable SettingsGroupScope.() -> Unit
) {
    if (title != null) GroupTitle(title, first = first)
    CardBox(padH = 0, padV = 0) {
        // build 必须在这里执行：toggle 的 checked 是在 build 里读的状态，
        // 读取点必须落在卡片内容这个会重绘的作用域里，否则开关点了只有状态变、界面不跟着变。
        val scope = SettingsGroupScope()
        scope.build()
        scope.slots.forEachIndexed { i, slot ->
            if (i > 0) HRule(startIndent = 16)
            slot()
        }
    }
}