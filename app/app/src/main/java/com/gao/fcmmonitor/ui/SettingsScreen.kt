package com.gao.fcmmonitor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    var keep by remember { mutableStateOf(prefs.getBoolean(MonitorService.KEY_APPS_KEEP, true)) }
    var privPref by remember { mutableStateOf(Priv.preferred()) }
    var pickTheme by remember { mutableStateOf(false) }
    var pickPriv by remember { mutableStateOf(false) }
    var resetAsk by remember { mutableStateOf(false) }
    val ignored = remember(st.raw) { requestBatteryIgnored() }
    val fcmCount by androidx.compose.runtime.produceState<Int?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { Hygiene.scan(appContext).size }.getOrNull() }
    }

    val daemonVer = st.status?.optString("version").orEmpty().ifEmpty { "未运行" }
    val region = st.status?.optString("region").orEmpty()
    val ivl = st.status?.optInt("interval_s", 0) ?: 0
    val ivlText = if (ivl > 0) "每 ${ivl / 60} 分钟" else "每 3 分钟"
    val mode = st.mode

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 20.dp)
    ) {
        item {
            ScreenTopBar("设置", onBack)
        }
        item { GroupTitle("权限", first = true) }
        item {
            CardBox(padH = 0, padV = 0) {
                SettingsRow(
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
                HRule(startIndent = 16)
                SettingsRow(
                    "当前授权",
                    subtitle = when {
                        mode == Priv.Mode.ROOT -> "root 可用，完整功能（防火墙 / hosts / 杀连接）"
                        mode == Priv.Mode.SHIZUKU && Priv.effectiveRoot() -> "Shizuku 授权，且服务端是 root，完整功能可用"
                        mode == Priv.Mode.SHIZUKU -> "Shizuku 模式：只能监控与重连，改防火墙 / hosts 需要 root"
                        else -> "未取得 root，也没有 Shizuku 授权"
                    },
                    value = mode.label
                )
                HRule(startIndent = 16)
                val shRun = Priv.shizukuRunning()
                val shGranted = Priv.shizukuGranted()
                when {
                    !shRun -> SettingsRow("Shizuku", "未检测到 Shizuku 服务，可先安装并启动 Shizuku", value = "不可用")
                    !shGranted -> SettingsRow("申请 Shizuku 授权", "没有 root 时用它降级运行", arrow = true) {
                        val msg = Priv.requestShizuku()
                        onToast(msg.ifEmpty { "已提交给 Shizuku，请在弹出的窗口里允许" })
                    }
                    else -> SettingsRow(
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

        item { GroupTitle("外观") }
        item {
            CardBox(padH = 0, padV = 0) {
                SettingsRow(
                    "主题",
                    subtitle = "跟随系统时随系统深色模式自动切换",
                    value = when (theme) {
                        MonitorService.THEME_LIGHT -> "浅色"
                        MonitorService.THEME_DARK -> "深色"
                        else -> "跟随系统"
                    },
                    arrow = true
                ) { pickTheme = true }
                HRule(startIndent = 16)
                SettingsSwitch(
                    "显示包名与版本信息",
                    "开启后在设置里多出一块信息：包名、版本号、守护进程版本、设备与系统",
                    showBuild
                ) {
                    showBuild = it
                    prefs.edit().putBoolean(MonitorService.KEY_SHOW_BUILD, it).apply()
                }
            }
        }

        item { GroupTitle("运行") }
        item {
            CardBox(padH = 0, padV = 0) {
                SettingsSwitch(
                    "自动启动守护进程",
                    "取得 root 或 Shizuku 后自动拉起；主页点「停止」后本次开机内不再自动启动",
                    autostart
                ) {
                    autostart = it
                    prefs.edit().putBoolean(MonitorService.KEY_AUTOSTART, it).apply()
                }
                HRule(startIndent = 16)
                SettingsRow(
                    "守护进程",
                    subtitle = if (region == "HK") "$ivlText 检查一次（港版已放宽，避免误判假在线）"
                    else "$ivlText 检查一次 GCM 状态；受 root / Shizuku 托管常驻",
                    value = daemonVer
                )
            }
        }

        item { GroupTitle("电池与后台") }
        item {
            CardBox(padH = 0, padV = 0) {
                SettingsRow(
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
                HRule(startIndent = 16)
                SettingsRow(
                    "FCM 应用",
                    subtitle = "支持 FCM 的应用，可一键加白名单 / 设为活跃",
                    value = "${fcmCount ?: "…"} 个",
                    arrow = true
                ) { onOpenApps() }
                HRule(startIndent = 16)
                SettingsSwitch(
                    "自动维持电池白名单",
                    "守护程序每轮按清单复检，被三星降级就再改回来；关掉后只留一次性优化",
                    keep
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
                HRule(startIndent = 16)
                val fix = remember { Hygiene.fcmfixInstalled(appContext) }
                SettingsRow(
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

        if (showBuild) {
            item { GroupTitle("信息") }
            item {
                CardBox(padH = 0, padV = 0) {
                    SettingsRow("包名", value = appContext.packageName)
                    HRule(startIndent = 16)
                    SettingsRow("版本", value = "$appVer（$code）")
                    HRule(startIndent = 16)
                    SettingsRow("守护进程", value = daemonVer)
                    HRule(startIndent = 16)
                    SettingsRow("设备", value = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                    HRule(startIndent = 16)
                    SettingsRow(
                        "系统",
                        value = "Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}）"
                    )
                    HRule(startIndent = 16)
                    SettingsRow(
                        "提权通道",
                        subtitle = if (Priv.effectiveRoot()) "当前通道具备 root 能力" else "当前通道为 shell 身份",
                        value = mode.label
                    )
                }
            }
        }

        item { GroupTitle("关于") }
        item {
            CardBox(padH = 0, padV = 0) {
                SettingsRow(
                    "关于 FCM 监控",
                    subtitle = "项目说明、致谢与开发者",
                    value = "版本 $appVer",
                    arrow = true
                ) { onOpenAbout() }
                HRule(startIndent = 16)
                SettingsRow(
                    "恢复默认设置",
                    subtitle = "主题跟随系统、自动启动开、自动维持开、提权自动、隐藏版本信息",
                    value = "重置",
                    arrow = true
                ) { resetAsk = true }
            }
        }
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

/** 首次启动：三块说明 + 致谢，确认后不再出现。 */
@Composable
fun WelcomeScreen(appVer: String, onDone: () -> Unit) {
    val pal = LocalPal.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("欢迎使用 FCM 监控", color = pal.textPrimary.cc(), fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Text("版本 $appVer", color = pal.textSecondary.cc(), fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            Block(
                "它解决的问题",
                "国行 / 港版三星会在「没充电、访问不了 Google」时切断 Google Play 服务的联网，" +
                    "推送于是中断或积压；移动网络下的长连接还容易假在线。本应用内置一个守护程序，" +
                    "发现被拦截就放开，替 Google Play 服务发心跳，假在线就强制重连，必要时换一个能直连的推送服务器。"
            )
            Block(
                "现在能做什么",
                "· 首页显示推送是否正常、延迟散点图、连接与拦截时间带，点图表进详细模式可缩放\n" +
                    "· 推送列表 100 条一页、可折叠分组；日志页按时间轴排列，可只看异常\n" +
                    "· 「应用」页列出所有支持 FCM 的应用：按用户/系统切换、按电池与通知状态筛选、搜索、一键优化，" +
                    "单个应用可强停、启动、加/移出白名单\n" +
                    "· 守护程序按清单自动维持电池白名单、活跃分组，并把被强停的应用恢复正常\n" +
                    "· root 与 Shizuku 双通道，优先 root；设置里可手动指定，失效时自动退回\n" +
                    "· 深色 / 浅色 / 跟随系统，状态栏与底部导航都会自己适配"
            )
            Block(
                "致谢",
                "原作：Sl11p（fcm-keeper，项目开发 <renzhengfei@msn.com>）\n" +
                    "上游仓库：Laiqingde/fcm-keeper\n" +
                    "kooritea：fcmfix，「放行发给已停止应用的 FCM 广播」的思路来自它\n" +
                    "Rikka：Shizuku，没有 root 时的执行通道\n" +
                    "LSPosed / KernelSU / Magisk：模块与 root 生态，也是测试环境\n" +
                    "本分支的界面与功能改动：XqFeng"
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.End
        ) {
            Pill("开始使用", androidx.compose.ui.graphics.Color.White, pal.series.cc(), onDone)
        }
    }
}

@Composable
private fun Block(title: String, body: String) {
    val pal = LocalPal.current
    Text(
        title,
        color = pal.textPrimary.cc(),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 14.dp)
    )
    Text(
        body,
        color = pal.textSecondary.cc(),
        fontSize = 13.sp,
        lineHeight = 21.sp,
        modifier = Modifier.padding(top = 6.dp)
    )
}
