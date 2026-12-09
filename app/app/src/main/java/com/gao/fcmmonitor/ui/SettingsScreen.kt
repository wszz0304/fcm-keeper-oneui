package com.gao.fcmmonitor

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 单选弹窗（提权方式 / 主题都用它），应用后交给调用方决定是否重建界面。 */
@Composable
private fun ChoiceDialog(
    title: String,
    options: List<String>,
    current: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit
) {
    val pal = LocalPal.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(pal.surface.cc(), RoundedCornerShape(20.dp))
                .padding(18.dp)
        ) {
            Text(title, color = pal.textPrimary.cc(), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.padding(top = 4.dp))
            options.forEachIndexed { i, o ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(i) }
                        .padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Dot(if (i == current) pal.mutedBlue else pal.neutral, if (i == current) 9 else 7)
                    Text(
                        o,
                        color = pal.textPrimary.cc(),
                        fontSize = 15.sp,
                        fontWeight = if (i == current) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 10.dp)
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                ToneChip("取消", pal.mutedSlate, onClick = onDismiss)
            }
        }
    }
}

/** 设置：分组列表，后续新功能往对应分组里加一行即可。 */
@Composable
fun SettingsScreen(
    st: UiState,
    appVer: String,
    code: Long,
    onBack: () -> Unit,
    onRecreate: () -> Unit,
    onToast: (String) -> Unit,
    onOpenApps: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val pal = LocalPal.current
    val scope = rememberCoroutineScope()
    var theme by remember { mutableStateOf(prefs.getString(MonitorService.KEY_THEME, MonitorService.THEME_SYSTEM) ?: MonitorService.THEME_SYSTEM) }
    var showBuild by remember { mutableStateOf(prefs.getBoolean(MonitorService.KEY_SHOW_BUILD, false)) }
    var autostart by remember { mutableStateOf(prefs.getBoolean(MonitorService.KEY_AUTOSTART, true)) }
    var eco by remember { mutableStateOf(prefs.getBoolean(MonitorService.KEY_ECO, true)) }
    var keep by remember { mutableStateOf(prefs.getBoolean(MonitorService.KEY_APPS_KEEP, true)) }
    var privPref by remember { mutableStateOf(Priv.preferred()) }
    var pickTheme by remember { mutableStateOf(false) }
    var wBg by remember { mutableStateOf(prefs.getString(Widget.KEY_BG, Widget.BG_AUTO) ?: Widget.BG_AUTO) }
    var wAlpha by remember { mutableStateOf(prefs.getString(Widget.KEY_ALPHA, Widget.ALPHA_AUTO) ?: Widget.ALPHA_AUTO) }
    var pickWBg by remember { mutableStateOf(false) }
    var pickWAlpha by remember { mutableStateOf(false) }
    var wText by remember { mutableStateOf(prefs.getString(Widget.KEY_TEXT, Widget.TEXT_AUTO) ?: Widget.TEXT_AUTO) }
    var pickWText by remember { mutableStateOf(false) }
    var pickPriv by remember { mutableStateOf(false) }
    var adapt by remember { mutableStateOf(prefs.getBoolean(Keeper.KEY_ADAPT, false)) }
    var adaptLight by remember { mutableStateOf(prefs.getBoolean(Keeper.KEY_ADAPT_LIGHT, true)) }
    var wDense by remember { mutableStateOf(prefs.getBoolean(Widget.KEY_DENSE, true)) }
    var checking by remember { mutableStateOf(false) }
    var newVer by remember { mutableStateOf<Update.Res.New?>(null) }
    var resetAsk by remember { mutableStateOf(false) }
    val ignored = remember(st.raw) { requestBatteryIgnored() }
    val fcmCount by androidx.compose.runtime.produceState<Int?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { Hygiene.scan(appContext).size }.getOrNull() }
    }

    val daemonVer = st.status?.optString("version").orEmpty().ifEmpty { "未运行" }
    val region = st.status?.optString("region").orEmpty()
    val ivl = st.status?.optInt("interval_s", 0) ?: 0
    val ecoDaemon = st.status?.optBoolean("eco") ?: false
    val adaptDaemon = st.status?.optBoolean("adaptive") ?: adapt
    val adaptRescue = st.status?.optBoolean("rescue") ?: false
    val adaptRisk = st.status?.optBoolean("adapt_risk_now") ?: false
    val lightDaemon = st.status?.optBoolean("light") ?: adaptLight
    val riskHours = st.status?.optJSONArray("risk_hours")?.let { arr ->
        (0 until arr.length()).map { arr.optInt(it) }
    } ?: emptyList()
    val ivlText = if (ivl > 0) "每 ${ivl / 60} 分钟" else "每 3 分钟"
    val mode = st.mode
    val loading = st.loading

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 20.dp)
    ) {
        item { ScreenTopBar("设置", onBack) }

        item {
            SettingsGroup("权限", first = true) {
                row(
                    "提权方式",
                    subtitle = when (privPref) {
                        MonitorService.PRIV_ROOT -> "只用 root；root 不可用时退回自动"
                        MonitorService.PRIV_SHIZUKU -> "只用 Shizuku；未授权时退回自动"
                        else -> "默认：root 优先，没有 root 时自动用 Shizuku"
                    },
                    value = when (privPref) {
                        MonitorService.PRIV_ROOT -> "仅 root"
                        MonitorService.PRIV_SHIZUKU -> "仅 Shizuku"
                        else -> "自动"
                    },
                    arrow = true
                ) { pickPriv = true }

                row(
                    "当前授权",
                    subtitle = if (loading) "正在读取当前授权…" else when {
                        mode == Priv.Mode.ROOT -> "root 可用，完整功能（防火墙 / hosts / 杀连接）"
                        mode == Priv.Mode.SHIZUKU && Priv.effectiveRoot() -> "Shizuku 授权，且服务端是 root，完整功能可用"
                        mode == Priv.Mode.SHIZUKU -> "Shizuku 模式：只能监控与重连，改防火墙 / hosts 需要 root"
                        else -> "未取得 root，也没有 Shizuku 授权"
                    },
                    value = if (loading) "…" else mode.label
                )

                when {
                    !Priv.shizukuRunning() -> row(
                        "Shizuku",
                        subtitle = "未检测到 Shizuku 服务，可先安装并启动 Shizuku",
                        value = "不可用"
                    )
                    !Priv.shizukuGranted() -> row(
                        "申请 Shizuku 授权",
                        subtitle = "没有 root 时用它降级运行",
                        arrow = true
                    ) {
                        val msg = Priv.requestShizuku()
                        onToast(msg.ifEmpty { "已提交给 Shizuku，请在弹出的窗口里允许" })
                    }
                    else -> row(
                        "Shizuku",
                        subtitle = if (Priv.effectiveRoot()) "已授权（服务端为 root，通道里等同 root）"
                        else "已授权（shell 身份，仅监控与重连）",
                        value = "已连接",
                        arrow = true
                    ) {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { Priv.shizukuSelfCheck() }
                            onToast(r)
                        }
                    }
                }
            }
        }

        item {
            SettingsGroup("外观") {
                row(
                    "主题",
                    subtitle = "跟随系统时随系统深色模式自动切换",
                    value = when (theme) {
                        MonitorService.THEME_LIGHT -> "浅色"
                        MonitorService.THEME_DARK -> "深色"
                        else -> "跟随系统"
                    },
                    arrow = true
                ) { pickTheme = true }

                toggle(
                    "显示包名与版本信息",
                    subtitle = "开启后在设置里多出一块信息：包名、版本号、守护进程版本、设备与系统",
                    checked = { showBuild }
                ) {
                    showBuild = it
                    prefs.edit().putBoolean(MonitorService.KEY_SHOW_BUILD, it).apply()
                }
            }
        }

        item {
            SettingsGroup("运行") {
                toggle(
                    "自动启动守护进程",
                    subtitle = "取得 root 或 Shizuku 后自动拉起；主页点「停止」后本次开机内不再自动启动",
                    checked = { autostart }
                ) {
                    autostart = it
                    prefs.edit().putBoolean(MonitorService.KEY_AUTOSTART, it).apply()
                }

                if (region == "HK") {
                    toggle(
                        "自适应保活",
                        subtitle = buildString {
                            append("空闲 15 分钟只瞄一眼连接，靠 FCM 自己保活；失活后转 60 秒一轮保活")
                            if (riskHours.isNotEmpty()) append("；已学习 ${riskHours.size} 个易失活时段")
                            if (adaptRescue) append("；当前保活中")
                            else if (adaptRisk) append("；当前处于易失活时段")
                        },
                        checked = { adapt }
                    ) { v ->
                        adapt = v
                        prefs.edit().putBoolean(Keeper.KEY_ADAPT, v).apply()
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { Keeper.setAdaptive(v) }
                            onToast(
                                if (r.code == 0) (if (v) "自适应已开启" else "自适应已关闭")
                                else "切换失败：${r.out.take(80)}"
                            )
                        }
                    }

                    if (adapt) {
                        toggle(
                            "空闲轻巡检",
                            subtitle = "开：空闲只读一次连接状态，不修防火墙、不扫应用；关：空闲也走完整巡检，更稳但更费",
                            checked = { adaptLight }
                        ) { v ->
                            adaptLight = v
                            prefs.edit().putBoolean(Keeper.KEY_ADAPT_LIGHT, v).apply()
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { Keeper.setLight(v) }
                                onToast(
                                    if (r.code == 0) (if (v) "空闲轻巡检已打开" else "空闲轻巡检已关闭")
                                    else "切换失败：${r.out.take(80)}"
                                )
                            }
                        }
                    }
                }

                toggle(
                    "后台省电",
                    subtitle = "界面切到后台后轮询从 1 分钟放宽到 3 分钟；守护进程照旧巡检，假在线判定不受影响",
                    checked = { eco }
                ) {
                    eco = it
                    prefs.edit().putBoolean(MonitorService.KEY_ECO, it).apply()
                }

                row(
                    "守护进程",
                    subtitle = buildString {
                        append(if (region == "HK") "$ivlText 检查一次（港版已放宽，避免误判假在线）"
                        else "$ivlText 检查一次 GCM 状态；受 root / Shizuku 托管常驻")
                        if (ecoDaemon) append("；当前空闲，已降到低功耗周期")
                        if (adaptDaemon) append(if (adaptRescue) "；自适应保活中（60 秒一轮）"
                        else if (lightDaemon) "；自适应空闲（只瞄连接）"
                        else "；自适应空闲（完整巡检）")
                    },
                    value = if (loading) "…" else daemonVer
                )
            }
        }

        item {
            SettingsGroup("桌面小组件") {
                toggle(
                    "详细内容",
                    subtitle = "开：多显示巡检/心跳、最近推送与超时、上次断线（两行信息 + 分隔线）；关：回到简洁版，只留状态、今日推送和更新时间",
                    checked = { wDense }
                ) { v ->
                    wDense = v
                    prefs.edit().putBoolean(Widget.KEY_DENSE, v).apply()
                    // 先用缓存快照重画一次，立刻能看出两档差别；再去取新数据（取数要 su，可能慢或被挡）
                    Widget.repaint(appContext)
                    Widget.refresh(appContext)
                    onToast(if (v) "小组件已切到详细版" else "小组件已切回简洁版")
                }

                row(
                    "添加 2×2",
                    subtitle = "状态点 + 一句话状态 + 今日推送，塞在角落看",
                    value = "添加",
                    arrow = true
                ) {
                    if (!BaseWidget.requestPin(appContext, WidgetSmallProvider::class.java)) {
                        onToast("当前启动器不支持一键添加，请在桌面长按空白处 → 小组件 → FCM 监控")
                    }
                }

                row(
                    "添加 4×2",
                    subtitle = "再多两列：今日断线 / 放开拦截；App 在跑时约 1 分钟刷一次，否则 5 分钟兜底",
                    value = "添加",
                    arrow = true
                ) {
                    if (!BaseWidget.requestPin(appContext, WidgetWideProvider::class.java)) {
                        onToast("当前启动器不支持一键添加，请在桌面长按空白处 → 小组件 → FCM 监控")
                    }
                }

                row(
                    "背景",
                    subtitle = when (wBg) {
                        Widget.BG_NONE -> "全透明，只留文字和阴影"
                        Widget.BG_GLASS -> "白色玻璃，铺满整块，圆角跟随 OneUI 桌面"
                        else -> Widget.autoSummary(appContext)
                    },
                    value = when (wBg) {
                        Widget.BG_NONE -> "全透明"
                        Widget.BG_GLASS -> "白玻璃"
                        else -> "自动"
                    },
                    arrow = true
                ) { pickWBg = true }

                row(
                    "玻璃透明度",
                    subtitle = if (wBg == Widget.BG_GLASS) "白玻璃的不透明度；改完立刻重画"
                    else "只在「背景 = 白玻璃」时生效（自动模式按壁纸深浅取 60% 或全透明）",
                    value = when (wAlpha) {
                        Widget.ALPHA_AUTO -> "自动"
                        else -> "$wAlpha%"
                    },
                    arrow = true
                ) { pickWAlpha = true }

                row(
                    "文字颜色",
                    subtitle = "自动＝按背景深浅决定；看不清时也可以强制白色或深色字",
                    value = when (wText) {
                        Widget.TEXT_WHITE -> "白色字"
                        Widget.TEXT_BLACK -> "深色字"
                        else -> "自适应"
                    },
                    arrow = true
                ) { pickWText = true }

                row(
                    "立即刷新",
                    subtitle = "平时跟着 App 轮询和亮屏自动刷，这里强制拉一次",
                    value = "刷新",
                    arrow = true
                ) {
                    Widget.refresh(appContext)
                    onToast("已请求刷新小组件")
                }
            }
        }

        item {
            SettingsGroup("电池与后台") {
                row(
                    "本应用的电池优化",
                    subtitle = if (ignored) "已在白名单，Doze 时不会被掐掉；点一下可取消"
                    else "未加白名单，深度休眠时可能收不到监控通知",
                    value = if (ignored) "已忽略" else "未设置",
                    arrow = true
                ) {
                    if (ignored) {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { Hygiene.unwhitelist(appContext.packageName) }
                            onToast(if (ok) "已移出电池白名单" else "失败，检查 root / Shizuku")
                        }
                    } else requestIgnoreBattery()
                }

                row(
                    "FCM 应用",
                    subtitle = "支持 FCM 的应用，可一键加白名单 / 设为活跃",
                    value = "${fcmCount ?: "…"} 个",
                    arrow = true
                ) { onOpenApps() }

                toggle(
                    "自动维持电池白名单",
                    subtitle = "守护程序每轮按清单复检，被三星降级就再改回来；关掉后只留一次性优化",
                    checked = { keep }
                ) { on ->
                    keep = on
                    prefs.edit().putBoolean(MonitorService.KEY_APPS_KEEP, on).apply()
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            if (on) Keeper.syncApps(Hygiene.scan(appContext).map { it.pkg })
                            else Keeper.clearApps()
                        }
                        onToast(
                            if (ok) (if (on) "已开启自动维持" else "已关闭自动维持")
                            else "写入失败，检查 root / Shizuku"
                        )
                    }
                }

                val fix = remember { Hygiene.fcmfixInstalled(appContext) }
                row(
                    "fcmfix 模块",
                    subtitle = if (fix) "已安装：LSPosed 模块，放行发给已停止应用的 FCM 广播"
                    else "未安装：系统仍会丢弃发给已停止应用的 FCM 广播",
                    value = if (fix) "已安装" else "未安装",
                    arrow = true
                ) {
                    if (fix) runCatching {
                        appContext.packageManager.getLaunchIntentForPackage(Hygiene.FCMFIX_PKG)?.let {
                            appContext.startActivity(it)
                        }
                    } else onToast("可从 GitHub kooritea/fcmfix 获取")
                }
            }
        }

        item {
            // 条件判断放在 item 里面：LazyColumn 的 content 是普通 lambda，
            // 在外面写 if 的话分组一旦被跳过就不会重新收集，开关点了信息块不出现。
            if (showBuild) SettingsGroup("信息") {
                row("包名", value = appContext.packageName)
                row("版本", value = "$appVer（$code）")
                row("守护进程", value = daemonVer)
                row("设备", value = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                row("系统", value = "Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}）")
                row(
                    "提权通道",
                    subtitle = if (Priv.effectiveRoot()) "当前通道具备 root 能力" else "当前通道为 shell 身份",
                    value = mode.label
                )
            }
        }

        item {
            SettingsGroup("关于") {
                row(
                    "检查更新",
                    subtitle = "手动检查，查到新版本会打开浏览器去 GitHub 下载；不强制、不后台轮询",
                    value = if (checking) "检查中…" else "版本 $appVer",
                    arrow = true
                ) {
                    if (checking) return@row
                    checking = true
                    scope.launch {
                        val r = Update.check(appContext)
                        checking = false
                        when (r) {
                            is Update.Res.New -> newVer = r
                            is Update.Res.Latest -> onToast("已是最新版本 ${r.tag}")
                            Update.Res.Unreachable -> onToast("连不上 GitHub，这次不检查更新")
                            is Update.Res.Failed -> onToast(r.msg)
                        }
                    }
                }

                row(
                    "关于 FCM 监控",
                    subtitle = "项目说明、致谢与开发者",
                    value = "版本 $appVer",
                    arrow = true
                ) { onOpenAbout() }

                row(
                    "恢复默认设置",
                    subtitle = "主题跟随系统、自动启动开、自动维持开、提权自动、隐藏版本信息",
                    value = "重置",
                    arrow = true
                ) { resetAsk = true }
            }
        }
    }

    newVer?.let { v ->
        AlertDialog(
            onDismissRequest = { newVer = null },
            title = { Text("发现新版本 ${v.tag}") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "当前 $appVer · 新版 ${v.tag}",
                        color = pal.textSecondary.cc(),
                        fontSize = 13.sp
                    )
                    if (v.notes.isNotEmpty()) {
                        Text(
                            v.notes,
                            color = pal.textPrimary.cc(),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 10.dp)
                        )
                    }
                    Text(
                        "点「去下载」会用系统浏览器打开，装不装、什么时候装由你决定。",
                        color = pal.textSecondary.cc(),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = v.url
                    newVer = null
                    Update.open(appContext, url)
                }) { Text("去下载") }
            },
            dismissButton = {
                TextButton(onClick = { newVer = null }) { Text("以后再说") }
            }
        )
    }

    if (pickTheme) {
        val keys = arrayOf(MonitorService.THEME_SYSTEM, MonitorService.THEME_LIGHT, MonitorService.THEME_DARK)
        val cur = keys.indexOf(theme).coerceAtLeast(0)
        ChoiceDialog("主题", listOf("跟随系统", "浅色", "深色"), cur, { pickTheme = false }) { i ->
            pickTheme = false
            if (keys[i] != theme) {
                prefs.edit().putString(MonitorService.KEY_THEME, keys[i]).apply()
                theme = keys[i]
                onRecreate()
            }
        }
    }
    if (pickWBg) {
        val vals = listOf(Widget.BG_AUTO, Widget.BG_NONE, Widget.BG_GLASS)
        val cur = vals.indexOf(wBg).coerceAtLeast(0)
        ChoiceDialog(
            "小组件背景",
            listOf("自动（按壁纸深浅）", "全透明（只留文字）", "白色玻璃"),
            cur,
            { pickWBg = false }
        ) { i ->
            pickWBg = false
            wBg = vals[i]
            prefs.edit().putString(Widget.KEY_BG, wBg).apply()
            Widget.repaint(appContext)
        }
    }

    if (pickWAlpha) {
        val vals = listOf(Widget.ALPHA_AUTO, "20", "40", "60", "80", "100")
        val cur = vals.indexOf(wAlpha).coerceAtLeast(0)
        ChoiceDialog(
            "玻璃透明度",
            listOf("自动（60%）", "20%（很淡）", "40%", "60%（默认）", "80%", "100%（实心）"),
            cur,
            { pickWAlpha = false }
        ) { i ->
            pickWAlpha = false
            wAlpha = vals[i]
            prefs.edit().putString(Widget.KEY_ALPHA, wAlpha).apply()
            Widget.repaint(appContext)
        }
    }

    if (pickWText) {
        val vals = listOf(Widget.TEXT_AUTO, Widget.TEXT_WHITE, Widget.TEXT_BLACK)
        val cur = vals.indexOf(wText).coerceAtLeast(0)
        ChoiceDialog(
            "小组件文字颜色",
            listOf("自动（按背景深浅）", "浅色字（深色壁纸）", "深色字（浅色壁纸）"),
            cur,
            { pickWText = false }
        ) { i ->
            pickWText = false
            wText = vals[i]
            prefs.edit().putString(Widget.KEY_TEXT, wText).apply()
            Widget.repaint(appContext)
        }
    }

    if (pickPriv) {
        val keys = arrayOf(MonitorService.PRIV_AUTO, MonitorService.PRIV_ROOT, MonitorService.PRIV_SHIZUKU)
        val cur = keys.indexOf(privPref).coerceAtLeast(0)
        ChoiceDialog("提权方式", listOf("自动（root 优先）", "仅 root", "仅 Shizuku"), cur, { pickPriv = false }) { i ->
            pickPriv = false
            if (keys[i] != privPref) {
                Priv.setPreferred(keys[i])
                privPref = keys[i]
                onRecreate()
            }
        }
    }
    if (resetAsk) {
        AlertDialog(
            onDismissRequest = { resetAsk = false },
            title = { Text("恢复默认设置") },
            text = { Text("会把上面所有选项改回默认值，不会卸载或停止守护进程。") },
            confirmButton = {
                TextButton(onClick = {
                    resetAsk = false
                    prefs.edit()
                        .putString(MonitorService.KEY_THEME, MonitorService.THEME_SYSTEM)
                        .putBoolean(MonitorService.KEY_AUTOSTART, true)
                        .putBoolean(MonitorService.KEY_APPS_KEEP, true)
                        .putBoolean(MonitorService.KEY_SHOW_BUILD, false)
                        .putString(MonitorService.KEY_PRIV, MonitorService.PRIV_AUTO)
                        .apply()
                    scope.launch {
                        withContext(Dispatchers.IO) { Keeper.syncApps(Hygiene.scan(appContext).map { it.pkg }) }
                        onToast("已恢复默认设置")
                        onRecreate()
                    }
                }) { Text("恢复") }
            },
            dismissButton = { TextButton(onClick = { resetAsk = false }) { Text("取消") } }
        )
    }
}

/** 关于：子级页，正文来自 About.kt */
@Composable
fun AboutScreen(appVer: String, onBack: () -> Unit) {
    val pal = LocalPal.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
    ) {
        ScreenTopBar("关于", onBack)
        CardBox(Modifier.weight(1f), padH = 18, padV = 16) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                Text("FCM 监控", color = pal.textPrimary.cc(), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("版本 $appVer", color = pal.textSecondary.cc(), fontSize = 13.sp)
                Text(
                    ABOUT_TEXT,
                    color = pal.textPrimary.cc(),
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier.padding(top = 14.dp)
                )
                Text(
                    "项目开发：Sl11p <renzhengfei@msn.com>\n" +
                        "上游仓库：Laiqingde/fcm-keeper\n" +
                        "致谢：kooritea（fcmfix）、Rikka（Shizuku）、LSPosed / KernelSU / Magisk\n" +
                        "功能改动：XqFeng",
                    color = pal.textSecondary.cc(),
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 16.dp, bottom = 10.dp)
                )
            }
        }
        Spacer(Modifier.padding(bottom = 10.dp))
    }
}

/** 首次启动：说明压短、按钮钉在底部，读完 + 倒计时 10 秒后才能点。 */
@Composable
fun WelcomeScreen(appVer: String, onDone: () -> Unit) {
    val pal = LocalPal.current
    val scroll = rememberScrollState()
    var left by remember { mutableIntStateOf(10) }
    val atEnd by remember { derivedStateOf { !scroll.canScrollForward } }
    LaunchedEffect(Unit) {
        while (left > 0) {
            delay(1000)
            left -= 1
        }
    }
    val ready = left == 0 && atEnd

    Column(
        Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp)
    ) {
        Text("FCM 监控", color = pal.textPrimary.cc(), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "让三星在不开代理的情况下也能及时收到 Google 推送",
            color = pal.textSecondary.cc(),
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
        Text("版本 $appVer · XqFeng 分支", color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))

        Column(
            Modifier
                .weight(1f)
                .padding(top = 6.dp)
                .verticalScroll(scroll)
        ) {
            Block(
                "它解决的问题",
                "三星在「没充电、又连不上 Google」时会掐掉 Google Play 服务的联网，推送于是中断或积压；" +
                    "移动网络下的长连接还容易「假在线」——看着连着，实际收不到。"
            )
            Block(
                "应用怎么处理",
                "内置的守护程序每 3 分钟巡检一次（港版 5 分钟）：被掐就放开，假在线就重推心跳，" +
                    "必要时换一个能直连的推送服务器。它跑在 root 或 Shizuku 里，App 被杀后台也不影响保活。"
            )
            Block(
                "现在能做什么",
                "· 首页看状态、今日推送 / 断线 / 放开拦截，点数字卡可看明细，点图表进详细模式可缩放\n" +
                    "· 推送列表 100 条一页、20 条一组折叠；日志按时间轴排列，可只看异常\n" +
                    "· 应用页管理所有支持 FCM 的应用：按用户/系统切换、按电池与通知筛选、搜索、一键优化\n" +
                    "· root 与 Shizuku 双通道，默认 root 优先；设置里可手动指定，失效时自动退回\n" +
                    "· 浅色 / 深色 / 跟随系统，状态栏与底部导航都会自己适配"
            )
            Block(
                "致谢",
                "原作：Sl11p（fcm-keeper）\n" +
                    "上游仓库：Laiqingde/fcm-keeper\n" +
                    "kooritea：fcmfix，「放行发给已停止应用的 FCM 广播」的思路来自它\n" +
                    "Rikka：Shizuku；LSPosed / KernelSU / Magisk：模块与 root 生态"
            )
            Text(
                "以上说明随时可以在「设置 › 关于」里重新查看。",
                color = pal.textSecondary.cc(),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 16.dp, bottom = 12.dp)
            )
        }

        Spacer(Modifier.padding(top = 8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(if (ready) pal.series.cc() else pal.neutral.cc())
                .then(if (ready) Modifier.clickable { onDone() } else Modifier)
                .padding(vertical = 13.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                when {
                    left > 0 -> "开始使用（${left}s）"
                    !atEnd -> "看完下面的说明再开始"
                    else -> "开始使用"
                },
                color = if (ready) androidx.compose.ui.graphics.Color.White else pal.textSecondary.cc(),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun Block(title: String, body: String) {
    val pal = LocalPal.current
    Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .width(3.dp)
                .height(13.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(pal.mutedBlue.cc())
        )
        Text(
            title,
            color = pal.textPrimary.cc(),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
    Text(
        body,
        color = pal.textSecondary.cc(),
        fontSize = 13.sp,
        lineHeight = 21.sp,
        modifier = Modifier.padding(top = 7.dp, start = 11.dp)
    )
}
