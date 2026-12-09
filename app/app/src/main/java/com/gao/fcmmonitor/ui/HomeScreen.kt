package com.gao.fcmmonitor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

private const val GROUP_SIZE = 20
private const val PAGE_GROUPS = 5
private const val PUSH_LIMIT = 800

/** 首页：状态卡 + 数字卡 + 两张图 + 最近推送，整页一个 LazyColumn，滑动时可驱动底栏收起。 */
@Composable
fun HomeScreen(
    st: UiState,
    listState: LazyListState,
    labelOf: (String) -> String,
    onToggle: () -> Unit,
    onCheck: () -> Unit,
    onOpenChart: () -> Unit,
    onOpenStats: (String) -> Unit
) {
    val pal = LocalPal.current
    var delayPick by remember { mutableStateOf("点按或左右拖动查看每条推送") }
    var timePick by remember { mutableStateOf("点按或左右拖动时间带查看当时的状态") }
    var page by remember { mutableStateOf(0) }
    var expanded by remember { mutableStateOf(-1) }

    val sum = st.summary
    val pushes = st.pushes
    val ds = remember(pushes) { pushes.map { it.delay }.sorted() }
    val from = (st.raw?.optLong("time") ?: 0L) - 24 * 3600
    val to = st.raw?.optLong("time") ?: 0L

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 14.dp, end = 14.dp, top = 4.dp, bottom = 108.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            CardBox(padH = 18, padV = 18) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(50))
                            .background(pal.level(sum.level).cc()),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            when (sum.level) {
                                Level.OK -> "✓"
                                Level.WARN -> "!"
                                Level.BAD -> "✕"
                            },
                            color = androidx.compose.ui.graphics.Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(sum.title, color = pal.textPrimary.cc(), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (st.mode == Priv.Mode.NONE) sum.detail else "${sum.detail} · ${st.mode.label}",
                            color = pal.textSecondary.cc(),
                            fontSize = 14.sp
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    Pill(
                        if (st.daemonRunning) "停止" else "启动",
                        pal.textPrimary.cc(), pal.neutral.cc(), onToggle
                    )
                    Pill("立即检查", androidx.compose.ui.graphics.Color.White, pal.series.cc(), onCheck)
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("今日推送", st.pushToday, Modifier.weight(1f)) { onOpenStats("push") }
                Tile("今日断线", st.closeToday, Modifier.weight(1f)) { onOpenStats("close") }
                Tile("自动放开拦截", st.unblockToday, Modifier.weight(1f)) { onOpenStats("unblock") }
            }
        }

        item {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "推送延迟 · 24 小时",
                        color = pal.textPrimary.cc(),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (ds.isEmpty()) "暂无数据" else
                            "中位 ${ds[ds.size / 2].toInt()}秒 · 最长 ${ds.last().toInt()}秒 · 超时 ${st.timeoutCount}",
                        color = pal.textSecondary.cc(),
                        fontSize = 12.sp
                    )
                }
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp),
                    factory = { ctx ->
                        DelayChart(ctx, pal, labelOf).apply {
                            chartHeightDp = 150f
                            onPick = { s -> delayPick = s ?: "点按或左右拖动查看每条推送" }
                        }
                    },
                    update = { v ->
                        v.from = from
                        v.to = to
                        v.points = pushes
                        v.chartHeightDp = 150f
                        v.onPick = { s -> delayPick = s ?: "点按或左右拖动查看每条推送" }
                    }
                )
                Text(delayPick, color = pal.textPrimary.cc(), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Legend(pal.series, "推送")
                    Legend(pal.critical, "超过 60 秒或被丢弃")
                    Spacer(Modifier.weight(1f))
                    ToneChip("详情 ›", pal.mutedBlue, onClick = onOpenChart)
                }
            }
        }

        item {
            CardBox {
                Text(
                    "连接 · 24 小时",
                    color = pal.textPrimary.cc(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(76.dp),
                    factory = { ctx ->
                        TimelineChart(ctx, pal).apply {
                            onPick = { s -> if (!s.isNullOrEmpty()) timePick = s }
                        }
                    },
                    update = { v ->
                        v.from = from
                        v.to = to
                        v.closes = st.closes
                        v.samples = st.samples
                        v.onPick = { s -> if (!s.isNullOrEmpty()) timePick = s }
                    }
                )
                Text(timePick, color = pal.textPrimary.cc(), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                Column(Modifier.padding(top = 8.dp)) {
                    Row {
                        Legend(pal.good, "已连接")
                        Legend(pal.warning, "三星拦截·已放开")
                        Legend(pal.critical, "断开 / 被断网")
                    }
                    Row(Modifier.padding(top = 4.dp)) {
                        Legend(pal.neutral, "无数据 / 未拦截")
                    }
                }
            }
        }

        item {
            RecentBlock(
                all = pushes,
                page = page,
                expanded = expanded,
                onPage = { page = it; expanded = -1 },
                onExpand = { expanded = if (expanded == it) -1 else it },
                labelOf = labelOf
            )
        }
    }
}

@Composable
private fun Tile(label: String, value: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val pal = LocalPal.current
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(pal.surface.cc())
            .border(1.dp, pal.grid.cc(), RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text("$value", color = pal.textPrimary.cc(), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text("›", color = pal.textSecondary.cc(), fontSize = 14.sp)
        }
    }
}

@Composable
private fun Legend(color: Int, label: String) {
    val pal = LocalPal.current
    Row(
        Modifier.padding(end = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Dot(color, 8)
        Spacer(Modifier.width(5.dp))
        Text(label, color = pal.textSecondary.cc(), fontSize = 12.sp)
    }
}

@Composable
private fun RecentBlock(
    all: List<PushPt>,
    page: Int,
    expanded: Int,
    onPage: (Int) -> Unit,
    onExpand: (Int) -> Unit,
    labelOf: (String) -> String
) {
    val pal = LocalPal.current
    val list = remember(all) { all.takeLast(PUSH_LIMIT).reversed() }
    val groups = remember(list) { list.chunked(GROUP_SIZE) }
    val pages = maxOf(1, (groups.size + PAGE_GROUPS - 1) / PAGE_GROUPS)
    val safePage = page.coerceIn(0, pages - 1)
    val start = safePage * PAGE_GROUPS
    val end = minOf(start + PAGE_GROUPS, groups.size)

    CardBox(padV = 14) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最近推送",
                color = pal.textPrimary.cc(),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            if (list.isNotEmpty()) Text(
                "共 ${all.size} 条 · 每页 ${PAGE_GROUPS * GROUP_SIZE}",
                color = pal.textSecondary.cc(), fontSize = 12.sp
            )
        }
        if (list.isEmpty()) {
            Text("暂无", color = pal.textSecondary.cc(), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
        for (gi in start until end) {
            val g = groups[gi]
            val open = gi == expanded
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onExpand(gi) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "最近 ${gi * GROUP_SIZE + 1}–${gi * GROUP_SIZE + g.size} 条",
                    color = pal.textPrimary.cc(), fontSize = 14.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "${hm(g.last().t)} – ${hm(g.first().t)}",
                    color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.weight(1f)
                )
                ToneChip(if (open) "收起 ▴" else "展开 ▾", pal.mutedTeal, onClick = { onExpand(gi) })
            }
            if (open) g.forEach { PushRow(it, labelOf) }
            if (gi < end - 1) HRule()
        }
        if (pages > 1) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ToneChip(
                    "‹ 上一页",
                    if (safePage == 0) pal.mutedSlate else pal.mutedBlue,
                    enabled = safePage > 0,
                    onClick = { onPage(safePage - 1) }
                )
                Text(
                    "第 ${safePage + 1}/$pages 页 · 共 ${list.size} 条",
                    color = pal.textSecondary.cc(),
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                ToneChip(
                    "下一页 ›",
                    if (safePage >= pages - 1) pal.mutedSlate else pal.mutedTeal,
                    enabled = safePage < pages - 1,
                    onClick = { onPage(safePage + 1) }
                )
            }
        }
    }
}

@Composable
private fun PushRow(p: PushPt, labelOf: (String) -> String) {
    val pal = LocalPal.current
    val late = p.delay > 60 || p.dropped
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            labelOf(p.pkg),
            color = pal.textPrimary.cc(),
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(hm(p.t), color = pal.textSecondary.cc(), fontSize = 13.sp, modifier = Modifier.padding(end = 12.dp))
        if (late) {
            Dot(pal.critical, 8)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            if (p.dropped) "被丢弃" else if (p.delay < 1) "${p.delay}秒" else "${p.delay.toInt()}秒",
            color = if (late) pal.critical.cc() else pal.textPrimary.cc(),
            fontSize = 14.sp,
            fontWeight = if (late) FontWeight.Medium else FontWeight.Normal
        )
    }
}