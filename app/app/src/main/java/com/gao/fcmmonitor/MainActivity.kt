package com.gao.fcmmonitor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

internal lateinit var appContext: Context
    private set
internal lateinit var prefs: SharedPreferences
    private set

class MainActivity : ComponentActivity() {

    companion object {
        const val STATE_ROUTE = "route"
        // 界面是否在前台：MonitorService 据此决定轮询快慢（关掉界面后降频省电）
        @Volatile
        var visible = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var refreshJob: Job? = null
    private var state by mutableStateOf(UiState())
    private var route by mutableStateOf(Route.HOME)
    private var showWelcome by mutableStateOf(false)
    private var statsKind by mutableStateOf("push")

    private val palette by lazy { Palette(this) }
    private val nameCache = HashMap<String, String>()

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { code, grant ->
        if (code == Priv.SHIZUKU_REQ) {
            Priv.reset()
            runOnUiThread {
                toast(
                    if (grant == android.content.pm.PackageManager.PERMISSION_GRANTED) "Shizuku 已授权"
                    else "Shizuku 授权被拒绝"
                )
                recreate()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appContext = applicationContext
        prefs = getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)
        actionBar?.hide()
        applySystemBars()

        showWelcome = !prefs.getBoolean(MonitorService.KEY_WELCOME, false)
        // 切换主题会 recreate()，这里把页面带回来，别每次切完都掉回首页。
        route = savedInstanceState?.getString(STATE_ROUTE)
            ?.let { runCatching { Route.valueOf(it) }.getOrNull() } ?: Route.HOME

        setContent { App() }

        MonitorService.ensureRunning(this)
        if (Priv.shizukuRunning()) {
            runCatching { Shizuku.addRequestPermissionResultListener(shizukuListener) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ROUTE, route.name)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        refreshJob = scope.launch {
            while (isActive) {
                var (s, err) = withContext(Dispatchers.IO) { Keeper.snapshot() }
                // recreate（切主题）或刚启动时 su 偶尔会抢一次，失败就补一次，免得界面短暂显示「未授权」。
                if (s == null) {
                    delay(700)
                    val again = withContext(Dispatchers.IO) { Keeper.snapshot() }
                    s = again.first
                    err = again.second
                }
                val st = parseState(s, err)
                state = st
                Widget.push(this@MainActivity, st)
                delay(10_000)
            }
        }
    }

    override fun onPause() {
        visible = false
        refreshJob?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        scope.cancel()
        super.onDestroy()
    }

    @Composable
    private fun App() {
        val pal = palette
        val listState = rememberLazyListState()
        var navVisible by remember { mutableStateOf(true) }

        LaunchedEffect(listState) {
            var prev = 0
            snapshotFlow { listState.firstVisibleItemIndex * 4000 + listState.firstVisibleItemScrollOffset }
                .collect { y ->
                    when {
                        y > prev + 24 && y > 160 -> navVisible = false
                        y < prev - 12 -> navVisible = true
                    }
                    prev = y
                }
        }

        FcmTheme(pal) {
            BackHandler(enabled = route != Route.HOME) {
                route = if (route == Route.ABOUT) Route.SETTINGS else Route.HOME
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(pal.page.cc())
            ) {
                when (route) {
                    Route.HOME -> HomeScreen(
                        st = state,
                        listState = listState,
                        labelOf = { labelOf(it) },
                        onToggle = { onToggle() },
                        onCheck = { onCheckNow() },
                        onOpenChart = { route = Route.CHART },
                        onOpenStats = { kind -> statsKind = kind; route = Route.STATS }
                    )
                    Route.CHART -> ChartDetailScreen(state, { labelOf(it) }) { route = Route.HOME }
                    Route.STATS -> StatsScreen(state, statsKind, { labelOf(it) }) { route = Route.HOME }
                    Route.DETAIL -> DetailScreen(state, { copyToClipboard(it, "详情已复制") }) { route = Route.HOME }
                    Route.LOG -> LogScreen({ Keeper.log(300) }, { copyToClipboard(it, "日志已复制") }) { route = Route.HOME }
                    Route.APPS -> AppsScreen({ toast(it) }) { route = Route.HOME }
                    Route.SETTINGS -> SettingsScreen(
                        st = state,
                        appVer = appVersion(),
                        code = appVersionCode(),
                        onBack = { route = Route.HOME },
                        onRecreate = { recreate() },
                        onToast = { toast(it) },
                        onOpenApps = { route = Route.APPS },
                        onOpenAbout = { route = Route.ABOUT }
                    )
                    Route.ABOUT -> AboutScreen(appVersion()) { route = Route.SETTINGS }
                }

                if (route == Route.HOME) BottomNav(navVisible = navVisible) { route = it }

                if (showWelcome) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(pal.page.cc())
                    ) {
                        WelcomeScreen(appVersion()) {
                            prefs.edit().putBoolean(MonitorService.KEY_WELCOME, true).apply()
                            showWelcome = false
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BottomNav(navVisible: Boolean, onPick: (Route) -> Unit) {
        val pal = LocalPal.current
        val shift by animateFloatAsState(if (navVisible) 0f else 1f, label = "nav")
        val items = listOf(
            Route.DETAIL to "详情",
            Route.LOG to "日志",
            Route.APPS to "应用",
            Route.SETTINGS to "设置"
        )
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = shift * 120.dp.toPx()
                    alpha = 1f - shift
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Row(
                Modifier
                    .padding(bottom = 20.dp)
                    .shadow(12.dp, RoundedCornerShape(24.dp))
                    .clip(RoundedCornerShape(24.dp))
                    .background(pal.surface.cc())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEach { (key, label) ->
                    Text(
                        label,
                        color = pal.textPrimary.cc(),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { onPick(key) }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    )
                }
            }
        }
    }

    private fun appVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    private fun appVersionCode(): Long = runCatching {
        packageManager.getPackageInfo(packageName, 0).let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
        }
    }.getOrDefault(0L)

    private fun labelOf(pkg: String): String = nameCache.getOrPut(pkg) {
        runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun copyToClipboard(t: String, tip: String) {
        runCatching {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("fcm-monitor", t))
        }
        toast(tip)
    }

    private fun runAction(label: String, block: () -> Keeper.Result) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { block() }
            if (r.code != 0) toast("$label 失败：${r.out.ifEmpty { "退出码 ${r.code}" }}")
            delay(1200)
            val (s, err) = withContext(Dispatchers.IO) { Keeper.snapshot() }
            state = parseState(s, err)
        }
    }

    private fun onToggle() {
        if (state.daemonRunning) {
            prefs.edit().putBoolean(MonitorService.KEY_USER_STOPPED, true).apply()
            runAction("停止") { Keeper.stop() }
        } else {
            prefs.edit().putBoolean(MonitorService.KEY_USER_STOPPED, false).apply()
            runAction("启动") { Keeper.start(this) }
        }
    }

    private fun onCheckNow() {
        toast("正在检查…")
        runAction("立即检查") { Keeper.checkNow() }
    }

    private fun applySystemBars() = styleBars(window)

    private fun styleBars(w: Window?) {
        if (w == null) return
        val pal = palette
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        w.statusBarColor = pal.page
        w.navigationBarColor = pal.page
        if (Build.VERSION.SDK_INT >= 29) {
            w.isStatusBarContrastEnforced = false
            w.isNavigationBarContrastEnforced = false
        }
        val darkBackground = Color.luminance(pal.page) < 0.5f
        if (Build.VERSION.SDK_INT >= 30) {
            val c = w.insetsController ?: return
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            c.setSystemBarsAppearance(if (darkBackground) 0 else mask, mask)
        } else {
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = if (darkBackground) 0 else
                android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /** 外观默认跟随系统；只有在 App 内强制指定时才改写 uiMode。 */
    override fun attachBaseContext(newBase: Context) {
        val mode = newBase.getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)
            .getString(MonitorService.KEY_THEME, MonitorService.THEME_SYSTEM)
            ?: MonitorService.THEME_SYSTEM
        if (mode != MonitorService.THEME_LIGHT && mode != MonitorService.THEME_DARK) {
            super.attachBaseContext(newBase)
            return
        }
        val cfg = Configuration(newBase.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (mode == MonitorService.THEME_DARK) Configuration.UI_MODE_NIGHT_YES
                else Configuration.UI_MODE_NIGHT_NO
        }
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }
}

internal fun openNotificationSettings(pkg: String) {
    val i = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (!runCatching { appContext.startActivity(i) }.isSuccess) openAppInfo(pkg)
}

internal fun openAppInfo(pkg: String) {
    runCatching {
        appContext.startActivity(
            Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$pkg")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** 本应用是否已在电池白名单里 */
internal fun requestBatteryIgnored(): Boolean {
    val pm = appContext.getSystemService(android.os.PowerManager::class.java)
    return runCatching { pm.isIgnoringBatteryOptimizations(appContext.packageName) }.getOrDefault(false)
}

/** 申请忽略电池优化：优先走系统弹窗，拿不到就退回 root 直接加白名单。 */
internal fun requestIgnoreBattery() {
    if (requestBatteryIgnored()) {
        Toast.makeText(appContext, "已经在白名单里了", Toast.LENGTH_SHORT).show()
        return
    }
    val i = Intent(
        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        android.net.Uri.parse("package:${appContext.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { appContext.startActivity(i) }.isSuccess) return
    Thread {
        val ok = runCatching { Hygiene.optimize(listOf(appContext.packageName)) }.getOrDefault(false)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(
                appContext,
                if (ok) "已通过 root 加入白名单" else "失败，检查 root / Shizuku",
                Toast.LENGTH_SHORT
            ).show()
        }
    }.start()
}