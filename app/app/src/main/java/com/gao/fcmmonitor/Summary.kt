package com.gao.fcmmonitor

import org.json.JSONObject

enum class Level { OK, WARN, BAD }

data class Summary(val level: Level, val title: String, val detail: String)

fun dur(sec: Long): String = when {
    sec < 0 -> "-"
    sec < 60 -> "${sec}秒"
    sec < 3600 -> "${sec / 60}分"
    else -> "${sec / 3600}小时${(sec % 3600) / 60}分"
}

/**
 * 本次连接从什么时候开始。dumpsys 的事件里常有 Connected 记录，取不到时
 * 退回按 history 采样找最后一段连续在线的起点，这样守护进程重启也不会丢。
 */
internal fun connectedSince(s: JSONObject): Long {
    val g = s.optJSONObject("gcm") ?: return 0
    val direct = g.optLong("connected_at")
    if (direct > 0) return direct
    val samples = s.optJSONObject("history")?.optJSONArray("samples") ?: return 0
    var start = 0L
    var prevT = 0L
    for (i in samples.length() - 1 downTo 0) {
        val a = samples.optJSONArray(i) ?: continue
        if (a.optLong(1) == 0L) break
        val t = a.optLong(0)
        if (t <= 0) break
        if (prevT > 0 && prevT - t > 600) break
        start = t
        prevT = t
    }
    return start
}

/** 把快照归纳成一句话状态：红 = 没连上或守护进程没运行，黄 = 有延迟或三星拦截未解除。 */
fun summarize(s: JSONObject?, err: String): Summary {
    if (s == null) return Summary(Level.BAD, "无法读取状态", err)
    val now = s.optLong("time")
    val g = s.optJSONObject("gcm") ?: JSONObject()
    val sam = s.optJSONObject("samsung") ?: JSONObject()
    val pushes = s.optJSONArray("pushes")
    val since = connectedSince(s)
    val connFor = if (since > 0) dur(now - since) else "-"
    val route = if (g.optBoolean("vpn")) "代理" else "直连"
    var maxRecent = 0.0
    if (pushes != null) for (i in maxOf(0, pushes.length() - 5) until pushes.length()) {
        val p = pushes.getJSONObject(i)
        if (now - p.optLong("t") < 1800) maxRecent = maxOf(maxRecent, p.optDouble("delay_s"))
    }
    return when {
        !g.optBoolean("connected") -> Summary(Level.BAD, "FCM 未连接", g.optString("error", "正在重连"))
        !s.optBoolean("daemon_running") -> Summary(Level.BAD, "守护进程未运行", "FCM 已连接（$route），但没有保活")
        sam.optBoolean("limit") && !sam.optBoolean("gms_can_connect") && !g.optBoolean("vpn") ->
            Summary(Level.WARN, "三星拦截中", "等待下一轮自动放开 · 已连 $connFor")
        maxRecent > 60 -> Summary(Level.WARN, "推送有延迟", "最近最长 ${maxRecent.toInt()} 秒 · 已连 $connFor")
        else -> Summary(Level.OK, "FCM 正常", "$route · 已连 $connFor")
    }
}
