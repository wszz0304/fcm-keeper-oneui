package com.gao.fcmmonitor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

private data class Row2(val k: String, val v: String, val tone: Int = 0)

/** 详情：连接 / 三星拦截 / 推送 / 守护进程 四组，顶部摘要，右上复制。 */
@Composable
fun DetailScreen(st: UiState, onCopy: (String) -> Unit, onBack: () -> Unit) {
    val pal = LocalPal.current
    val s = st.status
    val now = st.raw?.optLong("time") ?: 0L
    val g = st.raw?.optJSONObject("gcm") ?: JSONObject()
    val sam = st.raw?.optJSONObject("samsung") ?: JSONObject()
    val sum = st.summary

    val conn = mutableListOf<Row2>()
    if (g.optBoolean("connected")) {
        conn += Row2("服务器", "${g.optString("host")}:${g.optInt("port")}")
        conn += Row2("IP", g.optString("ip"))
        conn += Row2("连接方式", if (g.optBoolean("vpn")) "经代理" else "直连")
        conn += Row2("网络", prettyNetwork(g.optString("network")))
        val since = st.raw?.let { connectedSince(it) } ?: 0L
        if (since > 0) conn += Row2("本次连接", dur(now - since), 1)
    } else {
        val e = g.optString("error")
        conn += Row2("状态", if (e.isEmpty()) "未连接" else "未连接：$e", 3)
    }
    if (g.optLong("last_server_rx") > 0) conn += Row2("最近服务器数据", dur(now - g.optLong("last_server_rx")) + "前")
    if (g.optString("last_close").isNotEmpty()) conn += Row2("上次断开", g.optString("last_close"))

    val sec = mutableListOf<Row2>()
    if (!sam.optBoolean("present")) {
        sec += Row2("模块", "本机没有该三星模块")
    } else {
        val limit = sam.optBoolean("limit")
        sec += Row2("三星判定", if (limit) "谷歌不可用，限制中" else "谷歌可用，未限制", if (limit) 2 else 1)
        sec += Row2("三星充电状态", if (sam.optBoolean("charging")) "充电中" else "未充电")
        val ok = sam.optBoolean("gms_can_connect")
        sec += Row2("GMS 联网", if (ok) "正常" else "被拦截", if (ok) 1 else 3)
        val fw = st.raw?.optInt("fw_rules") ?: 0
        when {
            fw < 0 -> sec += Row2("端口放行", "不适用（Shizuku shell 模式）")
            fw >= 6 -> sec += Row2("端口放行", "$fw/6", 1)
            else -> sec += Row2("端口放行", "$fw/6", 2)
        }
    }

    val ds = st.pushes.map { it.delay }.sorted()
    val push = mutableListOf<Row2>()
    push += Row2("今日推送", "${st.pushToday} 条")
    push += Row2("今日断线", "${st.closeToday} 次", if (st.closeToday > 0) 2 else 0)
    push += Row2("今日放开拦截", "${st.unblockToday} 次")
    if (ds.isNotEmpty()) {
        push += Row2("近 24 小时", "${st.pushes.size} 条")
        push += Row2("中位延迟", "${ds[ds.size / 2]} 秒")
        push += Row2("最长延迟", dur(ds.last().toLong()))
        push += Row2(
            "超时", "${st.timeoutCount} 条（超过 60 秒或被丢弃）",
            if (st.timeoutCount > 0) 2 else 0
        )
    }

    val dae = mutableListOf<Row2>()
    dae += Row2(
        "状态",
        if (st.daemonRunning) "运行中 · pid ${st.raw?.optInt("daemon_pid")}" else "未运行",
        if (st.daemonRunning) 1 else 3
    )
    if (st.raw?.optBoolean("disabled") == true) dae += Row2("检查", "已暂停（存在 disable 文件）", 2)
    if (s != null) {
        val region = s.optString("region")
        dae += Row2("版本", s.optString("version") + (if (region.isEmpty()) "" else " · $region" + if (region == "HK") "（港版）" else ""))
        val ivl = s.optInt("interval_s", 0)
        if (ivl > 0) dae += Row2(
            "检测周期",
            "每 ${ivl / 60} 分钟一次" +
                if (s.optBoolean("adaptive")) buildString {
                    append(if (s.optBoolean("rescue")) "（自适应：保活中，失活后高频巡检）"
                    else if (s.optBoolean("light")) "（自适应：空闲只瞄连接）"
                    else "（自适应：空闲也走完整巡检）")
                    val risk = s.optJSONArray("risk_hours")
                    if (risk != null && risk.length() > 0) {
                        append("·易失活 ${(0 until risk.length()).joinToString("/") { risk.optInt(it).toString() }} 点")
                    }
                }
                else if (s.optBoolean("eco")) "（空闲低功耗，出问题立刻回到常规）" else ""
        )
        dae += Row2("已检查", "${s.optInt("checks")} 轮")
        dae += Row2("主动心跳", "${s.optInt("heartbeats")} 次")
        if (s.optBoolean("adaptive")) {
            dae += Row2(
                "自适应学习",
                "已记录 ${s.optInt("adapt_events")} 次失活" +
                    if (s.optBoolean("rescue")) " · 当前保活中" else ""
            )
        }
        dae += Row2("假在线", "${s.optInt("zombies")} 次", if (s.optInt("zombies") > 0) 2 else 0)
        val fail = s.optInt("reconnect_fail")
        dae += Row2("强制重连", "${s.optInt("reconnects")} 次" + if (fail > 0) "（失败 $fail）" else "", if (fail > 0) 2 else 0)
        dae += Row2("补防火墙规则", "${s.optInt("firewall_fixes")} 条")
        dae += Row2("累计放开三星拦截", "${s.optInt("samsung_unblocks")} 次")
        val lastCheck = s.optString("last_check")
        dae += Row2("上次检查", prettyCheck(lastCheck), if (lastCheck.startsWith("error")) 3 else 0)
        dae += Row2("熄屏唤醒", if (s.optBoolean("wakeable_timer")) "可用" else "不可用", if (s.optBoolean("wakeable_timer")) 0 else 2)
    }

    val plain = remember(st.raw) {
        buildString {
            append(sum.title).append(' ').append(sum.detail).append('\n')
            fun dump(title: String, rows: List<Row2>) {
                if (rows.isEmpty()) return
                append("\n[").append(title).append("]\n")
                rows.forEach { append(it.k).append('：').append(it.v).append('\n') }
            }
            dump("连接", conn); dump("三星拦截", sec); dump("推送", push); dump("守护进程", dae)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
    ) {
        ScreenTopBar("详情", onBack) {
            ToneChip("复制", pal.mutedBlue) { onCopy(plain) }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                CardBox(padH = 16, padV = 14) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(pal.level(sum.level), 10)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(sum.title, color = pal.textPrimary.cc(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text(sum.detail, color = pal.textSecondary.cc(), fontSize = 13.sp)
                        }
                    }
                }
            }
            item { GroupCard("连接", conn) }
            item { GroupCard("三星拦截", sec) }
            item { GroupCard("推送", push) }
            item { GroupCard("守护进程", dae) }
        }
    }
}

/** 卡片化分组：标题在卡内顶部，行间 1dp 分隔线，整体贴边 */
@Composable
private fun GroupCard(title: String, rows: List<Row2>) {
    val pal = LocalPal.current
    CardBox(padH = 0, padV = 0) {
        Text(
            title,
            color = pal.textSecondary.cc(),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp)
        )
        rows.forEachIndexed { i, r ->
            if (i > 0) HRule(startIndent = 16)
            KVRow(r.k, r.v, r.tone)
        }
        Spacer(Modifier.height(6.dp))
    }
}

/** 日志：时间轴列表 + 只看异常 / 复制 / 刷新 */
@Composable
fun LogScreen(
    loadLines: () -> String,
    onCopy: (String) -> Unit,
    onBack: () -> Unit
) {
    val pal = LocalPal.current
    var onlyBad by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    val text by produceState("", tick) {
        value = withContext(Dispatchers.IO) { runCatching { loadLines() }.getOrElse { "" } }
    }
    val lines = remember(text) { text.lines().filter { it.isNotBlank() } }
    val recent = remember(lines) { lines.asReversed().take(300) }
    val shown = remember(recent, onlyBad) {
        if (onlyBad) recent.filter { logTone(it.substring(minOf(20, it.length))) >= 2 } else recent
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
    ) {
        ScreenTopBar("事件日志", onBack) {
            ToneChip(if (onlyBad) "显示全部" else "只看异常", pal.mutedOlive) { onlyBad = !onlyBad }
            ToneChip("复制", pal.mutedBlue) { onCopy(shown.joinToString("\n")) }
            ToneChip("刷新", pal.mutedTeal) { tick++ }
        }
        CardBox(modifier = Modifier.fillMaxSize().weight(1f), padH = 0, padV = 0) {
            if (shown.isEmpty()) {
                Text(
                    if (onlyBad) "最近 ${recent.size} 行里没有异常事件" else "日志为空，守护进程还没写过事件",
                    color = pal.textSecondary.cc(),
                    fontSize = 14.sp,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(shown) { idx, line ->
                        val date = if (line.length >= 10) line.substring(0, 10) else ""
                        val time = if (line.length >= 19) line.substring(11, 19) else ""
                        val msg = if (line.length >= 20) line.substring(20) else line
                        val prevDate = if (idx > 0 && shown[idx - 1].length >= 10) shown[idx - 1].substring(0, 10) else ""
                        if (date.isNotEmpty() && date != prevDate) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(pal.page.cc())
                                    .padding(start = 16.dp, top = 10.dp, bottom = 4.dp)
                            ) {
                                Text(date, color = pal.textSecondary.cc(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else if (idx > 0) {
                            HRule(startIndent = 16)
                        }
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp)) {
                            Text(
                                time,
                                color = pal.textSecondary.cc(),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.width(58.dp)
                            )
                            Text(
                                prettyLogMsg(msg),
                                color = toneColor(pal, logTone(msg)).cc(),
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        }
        Text(
            when {
                onlyBad -> "只看异常 · 命中 ${shown.size} 行（最近 ${recent.size} 行里）"
                lines.size > shown.size -> "共 ${lines.size} 行 · 显示最新 ${shown.size} 行"
                else -> "共 ${lines.size} 行"
            },
            color = pal.textSecondary.cc(),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp)
        )
    }
}

fun toneColor(pal: Palette, tone: Int): Int = when (tone) {
    1 -> pal.good
    2 -> pal.warning
    3 -> pal.critical
    else -> pal.textPrimary
}

fun prettyLogMsg(m: String): String = m
    .replace(Regex("网络\\s*GcmNetwork\\{[^}]*\\}"), "网络不可用")
    .replace("not-connected", "未连上")
    .replace("hosts-switched", "已换服务器地址")
    .replace("zombie", "假在线")
    .replace("个 socket", "个连接")
    .replace("Socket", "连接")

fun logTone(msg: String): Int = when {
    msg.contains("ERROR") -> 3
    msg.contains("假在线") || msg.contains("未连接") || msg.contains("失败") -> 2
    msg.contains("启动") || msg.contains("重连成功") || msg.contains("补上") -> 1
    else -> 0
}

/** 图表详细：上下贴边、中间图表撑满，支持双击/双指缩放，可点开单条查看 */
@Composable
fun ChartDetailScreen(st: UiState, labelOf: (String) -> String, onBack: () -> Unit) {
    val pal = LocalPal.current
    var pick by remember { mutableStateOf("点按查看单条 · 双指捏合或双击放大") }
    var chart by remember { mutableStateOf<DelayChart?>(null) }
    val ds = st.pushes.map { it.delay }.sorted()
    val from = (st.raw?.optLong("time") ?: 0L) - 24 * 3600
    val to = st.raw?.optLong("time") ?: 0L

    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        ScreenTopBar("推送延迟", onBack) {
            ToneChip("重置", pal.mutedTeal) { chart?.resetZoom() }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    DelayChart(ctx, pal, labelOf).apply {
                        chartHeightDp = 0f
                        zoomable = true
                        onPick = { s -> pick = s ?: "点按查看单条 · 双指捏合或双击放大" }
                    }.also { chart = it }
                },
                update = { v ->
                    v.from = from
                    v.to = to
                    v.points = st.pushes
                    v.chartHeightDp = 0f
                    v.zoomable = true
                    chart = v
                }
            )
        }
        CardBox(padH = 14, padV = 12) {
            Text(pick, color = pal.textPrimary.cc(), fontSize = 13.sp)
            if (ds.isNotEmpty()) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    Text("中位 ${ds[ds.size / 2]}秒", color = pal.textSecondary.cc(), fontSize = 12.sp)
                    Text("最长 ${ds.last().toInt()}秒", color = pal.textSecondary.cc(), fontSize = 12.sp)
                    Text(
                        "超时 ${st.timeoutCount}",
                        color = if (st.timeoutCount > 0) pal.critical.cc() else pal.textSecondary.cc(),
                        fontSize = 12.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
/** 今日推送 / 今日断线 / 自动放开拦截 的明细：从首页数字卡点进来。 */
@Composable
fun StatsScreen(st: UiState, kind: String, labelOf: (String) -> String, onBack: () -> Unit) {
    val pal = LocalPal.current
    val today = st.today
    val title = when (kind) {
        "push" -> "今日推送"
        "close" -> "今日断线"
        else -> "自动放开拦截"
    }
    val pushes = remember(st.pushes, today) { st.pushes.filter { it.t >= today }.sortedByDescending { it.t } }
    val closes = remember(st.closes, today) { st.closes.filter { it >= today }.sortedByDescending { it } }
    val unblocks = remember(st.unblocks, today) { st.unblocks.filter { it >= today }.sortedByDescending { it } }

    val count = when (kind) {
        "push" -> pushes.size
        "close" -> closes.size
        else -> unblocks.size
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
    ) {
        ScreenTopBar(title, onBack)
        CardBox(Modifier.fillMaxWidth(), padH = 16, padV = 14) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("$count", color = pal.textPrimary.cc(), fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when (kind) {
                        "push" -> " 条"
                        else -> " 次"
                    },
                    color = pal.textSecondary.cc(),
                    fontSize = 14.sp,
                    modifier = Modifier.padding(bottom = 5.dp)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    when (kind) {
                        "push" -> {
                            if (pushes.isEmpty()) "今天还没有推送" else {
                                val ds = pushes.map { it.delay }.sorted()
                                val bad = pushes.count { it.delay > 60 || it.dropped }
                                "中位 ${ds[ds.size / 2].toInt()}秒 · 超时 $bad"
                            }
                        }
                        "close" -> if (closes.isEmpty()) "今天没有断线" else "最近 ${hm(closes.first())}"
                        else -> if (unblocks.isEmpty()) "今天没有放开" else "最近 ${hm(unblocks.first())}"
                    },
                    color = pal.textSecondary.cc(),
                    fontSize = 12.sp
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        val empty = when (kind) {
            "push" -> "今天还没有 FCM 推送"
            "close" -> "今天没有断线记录，连接一直在线"
            else -> "今天没有需要放开的拦截"
        }
        val hasData = if (kind == "push") pushes.isNotEmpty() else if (kind == "close") closes.isNotEmpty() else unblocks.isNotEmpty()
        CardBox(
            if (hasData) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth(),
            padH = 0,
            padV = if (hasData) 0 else 22
        ) {
            if (!hasData) {
                Text(
                    empty,
                    color = pal.textSecondary.cc(),
                    fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    when (kind) {
                        "push" -> itemsIndexed(pushes) { i, p ->
                            if (i > 0) HRule(startIndent = 16)
                            val late = p.delay > 60 || p.dropped
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(hm(p.t), color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.width(52.dp))
                                Text(
                                    labelOf(p.pkg),
                                    color = pal.textPrimary.cc(),
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(start = 6.dp)
                                )
                                Text(
                                    if (p.dropped) "被丢弃" else "${p.delay.toInt()}秒",
                                    color = if (late) pal.critical.cc() else pal.textPrimary.cc(),
                                    fontSize = 13.sp,
                                    fontWeight = if (late) FontWeight.Medium else FontWeight.Normal
                                )
                            }
                        }
                        "close" -> itemsIndexed(closes) { i, t ->
                            if (i > 0) HRule(startIndent = 16)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(hm(t), color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.width(52.dp))
                                Text(
                                    "与 FCM 的连接断开",
                                    color = pal.textPrimary.cc(),
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f).padding(start = 6.dp)
                                )
                                Text("已重连", color = pal.textSecondary.cc(), fontSize = 12.sp)
                            }
                        }
                        else -> itemsIndexed(unblocks) { i, t ->
                            if (i > 0) HRule(startIndent = 16)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(hm(t), color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.width(52.dp))
                                Text(
                                    "放开三星的联网拦截",
                                    color = pal.textPrimary.cc(),
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f).padding(start = 6.dp)
                                )
                                Text("已放行", color = pal.good.cc(), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        Text(
            when (kind) {
                "push" -> "只统计今天 00:00 之后记录到的推送，数字与首页卡片一致"
                "close" -> "断线指守护程序检测到 GCM 长连接失效并重连的次数"
                else -> "放开指守护程序改回 Google Play 服务的联网权限，Samsung 拦截被解除"
            },
            color = pal.textSecondary.cc(),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp)
        )
    }
}
