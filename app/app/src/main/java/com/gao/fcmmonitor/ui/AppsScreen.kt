package com.gao.fcmmonitor

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 通用子级弹层：标题 + 内容 + 一排低饱和按钮。 */
@Composable
fun SheetDialog(
    title: String,
    onDismiss: () -> Unit,
    actions: List<Pair<String, () -> Unit>> = emptyList(),
    content: @Composable () -> Unit
) {
    val pal = LocalPal.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(pal.surface.cc())
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(title, color = pal.textPrimary.cc(), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            content()
            if (actions.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    actions.forEachIndexed { i, (label, run) ->
                        val tone = when (i) {
                            0 -> pal.mutedBlue
                            1 -> pal.mutedTeal
                            2 -> pal.mutedOlive
                            3 -> pal.mutedClay
                            else -> pal.mutedPlum
                        }
                        ToneChip(label, tone, onClick = run)
                    }
                }
            }
        }
    }
}

private fun Drawable.toBitmapOrNull(size: Int = 96): Bitmap? = runCatching {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    setBounds(0, 0, size, size)
    draw(c)
    bmp
}.getOrNull()

private enum class Scope(val label: String) { ALL("全部"), USER("用户"), SYSTEM("系统") }
private enum class Filter(val label: String) {
    NONE("全部状态"), BATT("电池未优化"), BG("后台非活跃"), NOTIF("通知关闭")
}

/** 应用管理：范围（全部/用户/系统）+ 状态筛选 + 搜索，点一行给出 8 个快捷操作。 */
@Composable
fun AppsScreen(onToast: (String) -> Unit, onBack: () -> Unit) {
    val pal = LocalPal.current
    val scope = rememberCoroutineScope()
    var range by remember { mutableStateOf(Scope.USER) }
    var filter by remember { mutableStateOf(Filter.NONE) }
    var query by remember { mutableStateOf("") }
    var version by remember { mutableStateOf(0) }
    var picked by remember { mutableStateOf<Hygiene.App?>(null) }
    var busy by remember { mutableStateOf(false) }

    val data by produceState(Pair(emptyList<Hygiene.App>(), emptyMap<String, Hygiene.State>()) to true, version) {
        value = withContext(Dispatchers.IO) {
            val apps = runCatching { Hygiene.scan(appContext) }.getOrDefault(emptyList())
            val states = runCatching { Hygiene.states(apps.map { it.pkg }) }.getOrDefault(emptyMap())
            apps to states
        } to false
    }
    val apps = data.first.first
    val states = data.first.second
    val loading = data.second

    val shown = remember(apps, states, range, filter, query) {
        apps.asSequence()
            .filter { when (range) {
                Scope.ALL -> true
                Scope.USER -> !it.system
                Scope.SYSTEM -> it.system
            } }
            .filter {
                val st = states[it.pkg] ?: return@filter filter == Filter.NONE
                when (filter) {
                    Filter.NONE -> true
                    Filter.BATT -> !st.whitelisted
                    Filter.BG -> st.bucket != 5 && st.bucket != 10
                    Filter.NOTIF -> st.notif != "allow"
                }
            }
            .filter {
                query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true)
            }
            .toList()
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
    ) {
        ScreenTopBar("应用管理", onBack) {
            ToneChip("一键优化", pal.mutedOlive, enabled = !busy) {
                busy = true
                val pkgs = shown.map { it.pkg }
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { Hygiene.optimize(pkgs) }
                    onToast(if (ok) "已优化 ${pkgs.size} 个应用" else "优化失败：没有提权")
                    version++
                    busy = false
                }
            }
            ToneChip("刷新", pal.mutedTeal) { version++ }
        }

        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Scope.values().forEach { s ->
                ToneChip(
                    s.label,
                    if (range == s) pal.mutedBlue else pal.mutedSlate,
                    onClick = { range = s }
                )
            }
            Spacer(Modifier.width(2.dp))
            Text(
                when {
                    loading -> "扫描中…"
                    else -> "${shown.size} 个"
                },
                color = pal.textSecondary.cc(),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 5.dp)
            )
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(pal.neutral.cc())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = pal.textPrimary.cc(),
                    fontSize = 14.sp
                ),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (query.isEmpty()) Text(
                        "搜索应用名或包名",
                        color = pal.textSecondary.cc(),
                        fontSize = 14.sp
                    )
                    inner()
                }
            )
            if (query.isNotEmpty()) ToneChip("清空", pal.mutedSlate) { query = "" }
        }

        Row(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Filter.values().forEach { f ->
                ToneChip(
                    f.label,
                    if (filter == f) pal.mutedClay else pal.mutedSlate,
                    onClick = { filter = f }
                )
            }
        }

        CardBox(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 8.dp),
            padH = 0, padV = 0
        ) {
            if (shown.isEmpty()) {
                Text(
                    if (loading) "正在读取应用与电池状态…" else "没有符合条件的应用",
                    color = pal.textSecondary.cc(),
                    fontSize = 14.sp,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 6.dp)
                ) {
                    items(shown, key = { it.pkg }) { app ->
                        val st = states[app.pkg]
                        AppRow(app, st) { picked = app }
                        HRule(startIndent = 60)
                    }
                }
            }
        }

        Text(
            "自动维持：${if (Priv.effectiveRoot()) "白名单 / 分组 / 强停标志" else "需要 root 才能维持"} · ${if (prefs.getBoolean(MonitorService.KEY_APPS_KEEP, true)) "已开启" else "已关闭"}",
            color = pal.textSecondary.cc(),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp)
        )
    }

    picked?.let { app ->
        val st = states[app.pkg]
        SheetDialog(
            title = app.label,
            onDismiss = { picked = null },
            actions = listOf("关闭" to { picked = null })
        ) {
            Text(app.pkg, color = pal.textSecondary.cc(), fontSize = 11.sp)
            if (st != null) {
                Text(
                    "电池：${if (st.whitelisted) "已放行" else "受限"} · 分组：${Hygiene.bucketLabel(st.bucket)} · 通知：${
                        when (st.notif) { "allow" -> "开启"; "ignore" -> "关闭"; else -> "默认" }
                    }",
                    color = pal.textSecondary.cc(),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            val actions = listOf(
                "加入电池白名单" to {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.optimize(listOf(app.pkg)) }
                        onToast(if (ok) "已加入电池白名单" else "失败：没有提权")
                        version++
                    }
                    true
                },
                "设为活跃分组" to {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.relax(app.pkg) }
                        onToast(if (ok) "已设为活跃分组" else "失败：没有提权")
                        version++
                    }
                    true
                },
                "允许后台运行" to {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.optimize(listOf(app.pkg)) }
                        onToast(if (ok) "已允许后台运行" else "失败：没有提权")
                        version++
                    }
                    true
                },
                "强行停止" to {
                    onToast("正在强行停止…")
                    scope.launch {
                        withContext(Dispatchers.IO) { Hygiene.forceStop(app.pkg) }
                        onToast("已强行停止 ${app.label}")
                        version++
                    }
                    true
                },
                "启动应用" to {
                    val ok = Hygiene.launch(app.pkg)
                    onToast(if (ok) "已启动 ${app.label}" else "启动失败")
                    true
                },
                "移出白名单" to {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.unwhitelist(app.pkg) }
                        onToast(if (ok) "已移出白名单" else "失败：没有提权")
                        version++
                    }
                    true
                },
                "通知设置" to {
                    openNotificationSettings(app.pkg)
                    false
                },
                "应用信息" to {
                    openAppInfo(app.pkg)
                    false
                }
            )
            actions.chunked(2).forEach { pair ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { (label, run) ->
                        val tone = when (label) {
                            "强行停止" -> pal.mutedClay
                            "启动应用" -> pal.mutedTeal
                            "移出白名单" -> pal.mutedPlum
                            else -> pal.mutedBlue
                        }
                        Box(Modifier.weight(1f)) {
                            ToneChip(label, tone, onClick = {
                                val close = run()
                                if (close) picked = null
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRow(app: Hygiene.App, st: Hygiene.State?, onClick: () -> Unit) {
    val pal = LocalPal.current
    val icon = remember(app.pkg) { app.icon?.toBitmapOrNull()?.asImageBitmap() }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Image(
                icon,
                contentDescription = null,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
            )
        } else {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.neutral.cc())
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    app.label,
                    color = pal.textPrimary.cc(),
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (app.system) {
                    Spacer(Modifier.width(6.dp))
                    Text("系统", color = pal.textSecondary.cc(), fontSize = 10.sp)
                }
            }
            Text(
                app.pkg,
                color = pal.textSecondary.cc(),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (st != null) {
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Badge(
                        if (st.whitelisted) "电池已放行" else "电池受限",
                        if (st.whitelisted) pal.good else pal.warning
                    )
                    Badge(Hygiene.bucketLabel(st.bucket), if (st.bucket <= 10) pal.good else pal.warning)
                    if (st.notif != "allow") Badge("通知关闭", pal.critical)
                }
            }
        }
        Text("›", color = pal.textSecondary.cc(), fontSize = 18.sp, textAlign = TextAlign.End)
    }
}

@Composable
private fun Badge(text: String, color: Int) {
    val pal = LocalPal.current
    Text(
        text,
        color = color.cc(),
        fontSize = 10.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(pal.chipBg(color).cc())
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
}
