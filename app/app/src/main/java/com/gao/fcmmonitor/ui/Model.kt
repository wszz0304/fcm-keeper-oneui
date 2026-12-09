package com.gao.fcmmonitor

import org.json.JSONObject
import java.util.Calendar

/** 快照解析后的界面数据；所有界面都只看这一份，不再各自 opt 原始 JSON。 */
data class UiState(
    val raw: JSONObject? = null,
    val err: String = "",
    val loading: Boolean = true,
    val daemonRunning: Boolean = false,
    val status: JSONObject? = null,
    val pushes: List<PushPt> = emptyList(),
    val samples: List<Sample> = emptyList(),
    val closes: List<Long> = emptyList(),
    val unblocks: List<Long> = emptyList(),
    val summary: Summary = Summary(Level.WARN, "读取中", "正在读取状态…"),
    val mode: Priv.Mode = Priv.Mode.NONE
) {
    val today: Long get() = startOfToday()
    val pushToday: Int get() = pushes.count { it.t >= today }
    val closeToday: Int get() = closes.count { it >= today }
    val unblockToday: Int get() = unblocks.count { it >= today }
    val timeoutCount: Int get() = pushes.count { it.delay > 60 || it.dropped }
}

fun startOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis / 1000

/** 把快照里的几段数组摊平成界面数据；历史推送与实时推送合并去重。 */
fun parseState(s: JSONObject?, err: String): UiState {
    if (s == null) {
        return UiState(raw = null, err = err, loading = false,
            summary = summarize(null, err), mode = Priv.resolve())
    }
    val h = s.optJSONObject("history") ?: JSONObject()
    val pushes = mutableListOf<PushPt>()
    h.optJSONArray("pushes")?.let { a ->
        for (i in 0 until a.length()) {
            val p = a.getJSONArray(i)
            pushes += PushPt(p.getLong(0), p.getString(1), p.getDouble(2), p.getBoolean(3))
        }
    }
    s.optJSONArray("pushes")?.let { a ->
        val seen = pushes.mapTo(HashSet()) { "${it.t}|${it.pkg}" }
        for (i in 0 until a.length()) {
            val p = a.getJSONObject(i)
            val pt = PushPt(p.optLong("t"), p.optString("pkg"), p.optDouble("delay_s"), p.optBoolean("dropped"))
            if (seen.add("${pt.t}|${pt.pkg}")) pushes += pt
        }
        pushes.sortBy { it.t }
    }
    val samples = mutableListOf<Sample>()
    h.optJSONArray("samples")?.let { a ->
        for (i in 0 until a.length()) {
            val r = a.getJSONArray(i)
            samples += Sample(
                r.getLong(0), r.getInt(1) == 1, r.getInt(2) == 1, r.getInt(3) == 1, r.getInt(4) == 1
            )
        }
    }
    val closes = mutableListOf<Long>()
    h.optJSONArray("closes")?.let { a -> for (i in 0 until a.length()) closes += a.getLong(i) }
    val unblocks = mutableListOf<Long>()
    h.optJSONArray("unblocks")?.let { a -> for (i in 0 until a.length()) unblocks += a.getLong(i) }

    return UiState(
        raw = s, err = err, loading = false,
        daemonRunning = s.optBoolean("daemon_running"),
        status = s.optJSONObject("status"),
        pushes = pushes, samples = samples, closes = closes, unblocks = unblocks,
        summary = summarize(s, err),
        mode = Priv.resolve()
    )
}

/** dumpsys 给的是 {100 Cell(0)} 这种原始串，换成看得懂的说法 */
fun prettyNetwork(raw: String): String {
    val t = raw.removePrefix("GcmNetwork").trim()
    if (t.isEmpty()) return "未知"
    val low = t.lowercase()
    return when {
        low.contains("wifi") -> "Wi-Fi"
        low.contains("cell") || low.contains("mobile") -> "蜂窝网络"
        else -> t.replace("{", "").replace("}", "").trim().ifEmpty { "未知" }
    }
}

/** 守护进程写的 last_check 是英文状态码，翻成中文顺带统一单位 */
fun prettyCheck(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return "—"
    val body = when {
        t.startsWith("alive: ") -> "存活 · " + t.removePrefix("alive: ")
        t.startsWith("skip: ") -> "跳过 · " + t.removePrefix("skip: ")
        t.startsWith("error: ") -> "错误 · " + t.removePrefix("error: ")
        t.startsWith("reconnected(") -> "重连成功 · " + t.removePrefix("reconnected(").removeSuffix(")")
        t == "disabled" -> "已暂停"
        else -> t
    }
    return body.replace(Regex("(\\d+)s\\b"), "$1 秒")
        .replace("秒 前", "秒前").replace(Regex("\\s+"), " ")
}

/**
 * 页面路由。
 *
 * 加新页面：这里加一项，再去 `MainActivity.App()` 的 `when (route)` 里挂一个 `@Composable` 分支；
 * 需要额外参数（比如统计页的 kind）就在 MainActivity 里补一个 `mutableStateOf` 字段。
 */
internal enum class Route { HOME, DETAIL, LOG, APPS, SETTINGS, ABOUT, CHART, STATS }
