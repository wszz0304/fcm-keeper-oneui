package com.gao.fcmmonitor

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import rikka.shizuku.Shizuku
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var refreshJob: Job? = null
    private var last: JSONObject? = null
    private var daemonRunning = false

    private lateinit var pal: Palette
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()
    private val prefs by lazy { getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE) }

    // 状态卡
    private lateinit var badge: TextView
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var toggle: TextView
    // 数字卡
    private lateinit var tilePush: TextView
    private lateinit var tileClose: TextView
    private lateinit var tileUnblock: TextView
    // 图表
    private lateinit var delayChart: DelayChart
    private lateinit var delaySummary: TextView
    private lateinit var delayPick: TextView
    private lateinit var timeline: TimelineChart
    private lateinit var timelinePick: TextView
    private lateinit var recent: LinearLayout
    private lateinit var recentHeader: TextView

    // 推送列表：按 20 条一组折叠，每页 5 组（100 条），同一时间只展开一组
    private var recentData: List<PushPt> = emptyList()
    private var expandedGroup = -1
    private var recentPage = 0
    private var recentSig: Pair<Int, Long>? = null

    // 悬浮导航：下滑时收起，上滑时出现
    private lateinit var navBar: LinearLayout
    private var settingsDlg: AlertDialog? = null

    // 过渡动画：首屏卡片只入场一次，之后刷新不再重复播
    private var pageRoot: LinearLayout? = null
    private var firstPaint = true

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { code, grant ->
        if (code == Priv.SHIZUKU_REQ) {
            Priv.reset()
            runOnUiThread {
                if (grant == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    settingsDlg?.dismiss()
                    recreate()
                } else {
                    android.widget.Toast.makeText(
                        this@MainActivity, "Shizuku 授权被拒绝", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }
    private var navHidden = false
    private var lastScrollY = 0

    // 详细模式用的最近一次数据
    private var lastPushes: List<PushPt> = emptyList()
    private var lastFrom = 0L
    private var lastTo = 0L

    private val nameCache = HashMap<String, Pair<String, Drawable?>>()

    private fun appInfo(pkg: String): Pair<String, Drawable?> = nameCache.getOrPut(pkg) {
        try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString() to packageManager.getApplicationIcon(ai)
        } catch (e: Exception) {
            pkg.substringAfterLast('.') to null
        }
    }

    private fun rounded(color: Int, radius: Int = 16) = GradientDrawable().apply {
        cornerRadius = px(radius).toFloat(); setColor(color)
    }

    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create(typeface, Typeface.BOLD)
    }

    private fun card(parent: LinearLayout, padV: Int = 16): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(pal.surface)
            setPadding(px(16), px(padV), px(16), px(padV))
        }
        parent.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
        return c
    }

    private fun header(parent: LinearLayout, name: String): TextView {
        val right = text(12f, pal.textSecondary).apply { gravity = Gravity.END }
        parent.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(15f, pal.textPrimary, true).apply { text = name },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(right)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
        return right
    }

    private fun pill(label: String, fg: Int, bg: Int, onClick: () -> Unit) = text(14f, fg, true).apply {
        Motion.press(this)
        text = label
        gravity = Gravity.CENTER
        background = rounded(bg, 20)
        setPadding(px(18), px(9), px(18), px(9))
        setOnClickListener { onClick() }
    }

    /** 文字链统一做成按钮样式：淡色圆角底 + 同色描边，比纯蓝字更像可点 */
    /** 短提示，省掉到处写 Toast.makeText */
    private fun toast(msg: String) =
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    private fun linkChip(label: String, color: Int = 0, size: Float = 13f) =
        text(size, 0, true).apply {
            Motion.press(this)
            val c = if (color == 0) pal.mutedBlue else color
            text = label
            setTextColor(pal.chipFg(c))
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(px(11), px(5), px(11), px(5))
            background = GradientDrawable().apply {
                cornerRadius = px(15).toFloat()
                setColor(pal.chipBg(c))
                setStroke(px(1), pal.chipBorder(c))
            }
        }

    private fun legendItem(color: Int, label: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(View(this@MainActivity).apply { background = rounded(color, 3) },
            LinearLayout.LayoutParams(px(12), px(12)).apply { marginEnd = px(5) })
        addView(text(12f, pal.textSecondary).apply { text = label })
        setPadding(0, 0, px(14), 0)
    }

    /**
     * 状态栏 / 导航栏跟随页面底色：浅色底用深色图标，深色底用浅色图标。
     * 平台主题 DeviceDefault.DayNight 在三星上不会自动切换图标颜色，浅色底会出现白字看不清。
     */
    private fun applySystemBars() = styleBars(window)

    /** 弹窗也要跟着改，否则深色下弹窗底部是一条黑边、图标也看不清 */
    private fun styleBars(w: Window?) {
        if (w == null) return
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
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun AlertDialog.Builder.styledShow(): AlertDialog {
        val d = create()
        d.show()
        styleBars(d.window)
        d.window?.setGravity(Gravity.CENTER)
        d.window?.decorView?.let { dec ->
            val card = (dec as? android.view.ViewGroup)?.getChildAt(0) ?: dec
            card.post { Motion.enterDialog(card) }
        }
        return d
    }

    /** 外观默认跟随系统；只有在 App 内强制指定时才改写 uiMode，弹窗、对话框也会一起变。 */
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Palette(this)
        actionBar?.hide()
        applySystemBars()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(4), px(14), px(16))
        }
        pageRoot = root

        // ── 状态卡 ──
        val status = card(root, 18)
        badge = text(22f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.CENTER }
        title = text(22f, pal.textPrimary, true)
        detail = text(14f, pal.textSecondary)
        status.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(badge, LinearLayout.LayoutParams(px(46), px(46)).apply { marginEnd = px(14) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(title); addView(detail)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        toggle = pill("启动", pal.textPrimary, pal.neutral) { onToggle() }
        status.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            addView(toggle)
            addView(pill("立即检查", 0xFFFFFFFF.toInt(), pal.series) { onCheckNow() },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })

        // ── 今日数字 ──
        val tiles = LinearLayout(this)
        fun tile(label: String): TextView {
            val num = text(26f, pal.textPrimary, true).apply { text = "–" }
            tiles.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(pal.surface)
                setPadding(px(14), px(12), px(14), px(12))
                addView(num)
                addView(text(12f, pal.textSecondary).apply { text = label })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (tiles.childCount > 0) marginStart = px(10)
            })
            return num
        }
        tilePush = tile("今日推送")
        tileClose = tile("今日断线")
        tileUnblock = tile("自动放开拦截")
        root.addView(tiles, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })

        // ── 推送延迟 ──
        val dc = card(root)
        delaySummary = header(dc, "推送延迟 · 24 小时")
        delayChart = DelayChart(this, pal) { appInfo(it).first }
        dc.addView(delayChart)
        delayPick = text(13f, pal.textPrimary).apply { text = "点按或左右拖动查看每条推送"; setPadding(0, px(6), 0, 0) }
        dc.addView(delayPick)
        dc.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(8), 0, 0)
            addView(legendItem(pal.series, "推送"))
            addView(legendItem(pal.critical, "超过 60 秒或被丢弃"))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f))
            addView(linkChip("详情 ›", size = 12f).apply {
                setOnClickListener { showChartDetail() }
            })
        })
        delayChart.onPick = { s -> delayPick.text = s ?: "点按或左右拖动查看每条推送" }

        // ── 连接时间带 ──
        val tc = card(root)
        header(tc, "连接 · 24 小时")
        timeline = TimelineChart(this, pal)
        tc.addView(timeline)
        timelinePick = text(13f, pal.textPrimary).apply { text = "点按或左右拖动时间带查看当时的状态"; setPadding(0, px(6), 0, 0) }
        tc.addView(timelinePick)
        tc.addView(LinearLayout(this).apply {
            setPadding(0, px(8), 0, 0)
            addView(legendItem(pal.good, "已连接"))
            addView(legendItem(pal.warning, "三星拦截·已放开"))
            addView(legendItem(pal.critical, "断开 / 被断网"))
        })
        tc.addView(LinearLayout(this).apply {
            setPadding(0, px(4), 0, 0)
            addView(legendItem(pal.neutral, "无数据 / 未拦截"))
        })
        timeline.onPick = { s -> timelinePick.text = s ?: "" }

        // ── 最近推送 ──
        val rc = card(root)
        recentHeader = header(rc, "最近推送")
        recent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rc.addView(recent)

        // ── 悬浮底部导航 ──
        val scroll = ScrollView(this).apply {
            setBackgroundColor(pal.page)
            clipToPadding = false
            setPadding(0, 0, 0, px(94))
            addView(root)
            setOnScrollChangeListener { _, _, y, _, _ ->
                val dy = y - lastScrollY
                lastScrollY = y
                if (dy > 6 && y > 160) hideNav() else if (dy < -6) showNav()
            }
        }
        val shell = FrameLayout(this).apply { setBackgroundColor(pal.page) }
        shell.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(pal.surface, 26).apply {
                setStroke(px(1), if (pal.dark) 0x33FFFFFF else 0x1F000000)
            }
            elevation = px(12).toFloat()
            setPadding(px(6), px(6), px(6), px(6))
        }
        navBar = nav
        for ((label, fn) in listOf<Pair<String, () -> Unit>>(
            "详情" to ::showDetails, "日志" to { showLog() }, "应用" to ::showApps,
            "设置" to ::showSettings
        )) nav.addView(text(14f, pal.textPrimary, true).apply {
            text = label; gravity = Gravity.CENTER
            setPadding(0, px(11), 0, px(11))
            setOnClickListener { fn() }
            Motion.press(this)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        shell.addView(nav, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = px(14); rightMargin = px(14); bottomMargin = px(16)
        })
        setContentView(shell)
        Motion.enterFromBottom(nav, distance = px(28), delay = 120)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Priv.attach(this)
        val reverted = Priv.normalizeOnStart()
        if (reverted != null) {
            val name = if (reverted == MonitorService.PRIV_SHIZUKU) "Shizuku" else "root"
            android.widget.Toast.makeText(
                this, "选定的 $name 当前不可用，已切回自动（root 优先）", android.widget.Toast.LENGTH_LONG
            ).show()
        }
        if (!prefs.getBoolean(MonitorService.KEY_WELCOME, false)) {
            showWelcome()
        }
        MonitorService.ensureRunning(this)
        if (Priv.shizukuRunning()) {
            runCatching { Shizuku.addRequestPermissionResultListener(shizukuListener) }
        }
        render(null, "正在读取…")
    }

    override fun onResume() {
        super.onResume()
        refreshJob = scope.launch {
            while (isActive) {
                val (s, err) = withContext(Dispatchers.IO) { Keeper.snapshot() }
                render(s, err)
                delay(10_000)
            }
        }
    }

    override fun onPause() {
        refreshJob?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        scope.cancel()
        super.onDestroy()
    }

    private fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
    }.timeInMillis / 1000

    private fun render(s: JSONObject?, err: String) {
        last = s
        val sum = summarize(s, err)
        badge.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.level(sum.level)) }
        badge.text = when (sum.level) { Level.OK -> "✓"; Level.WARN -> "!"; Level.BAD -> "✕" }
        title.text = sum.title
        val pm = Priv.mode
        detail.text = if (pm == Priv.Mode.NONE) sum.detail else "${sum.detail} · ${pm.label}"
        if (s == null) {
            detail.text = "${sum.detail}\n请确认已取得 root，并在 KernelSU 里给「FCM 监控」授权"
            return
        }
        daemonRunning = s.optBoolean("daemon_running")
        toggle.text = if (daemonRunning) "停止" else "启动"

        val now = s.optLong("time")
        val h = s.optJSONObject("history") ?: JSONObject()
        val pushes = mutableListOf<PushPt>()
        h.optJSONArray("pushes")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.getJSONArray(i)
                pushes += PushPt(p.getLong(0), p.getString(1), p.getDouble(2), p.getBoolean(3))
            }
        }
        // 历史记录每 3 分钟才落盘一次；把快照里 GMS 的实时推送合并进来，列表和图表就能跟上 10 秒刷新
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
                samples += Sample(r.getLong(0), r.getInt(1) == 1, r.getInt(2) == 1, r.getInt(3) == 1, r.getInt(4) == 1)
            }
        }
        val closes = mutableListOf<Long>()
        h.optJSONArray("closes")?.let { a -> for (i in 0 until a.length()) closes += a.getLong(i) }
        val unblocks = mutableListOf<Long>()
        h.optJSONArray("unblocks")?.let { a -> for (i in 0 until a.length()) unblocks += a.getLong(i) }

        val today = startOfToday()
        fun setTile(v: TextView, value: Int) {
            val t = value.toString()
            if (v.text.toString() == t) return
            v.text = t
            if (!firstPaint) Motion.pop(v)
        }
        setTile(tilePush, pushes.count { it.t >= today })
        setTile(tileClose, closes.count { it >= today })
        setTile(tileUnblock, unblocks.count { it >= today })

        // 首屏只播一次：卡片自上而下错开淡入，之后的定时刷新不再动，免得每次刷新都在闪
        if (firstPaint) {
            firstPaint = false
            pageRoot?.let { r -> Motion.stagger((0 until r.childCount).map { r.getChildAt(it) }, step = 45, max = 6, dy = px(22).toFloat()) }
        }

        val from = now - 24 * 3600
        delayChart.from = from; delayChart.to = now
        lastPushes = pushes; lastFrom = from; lastTo = now
        delayChart.points = pushes
        val ds = pushes.map { it.delay }.sorted()
        delaySummary.text = if (ds.isEmpty()) "暂无数据" else
            "中位 ${ds[ds.size / 2]}秒 · 最长 ${ds.last().toInt()}秒 · 超时 ${pushes.count { it.delay > 60 || it.dropped }}"

        timeline.from = from; timeline.to = now
        timeline.closes = closes
        timeline.samples = samples
        if (samples.isNotEmpty() && timelinePick.text.startsWith("点按")) {
            timelinePick.text = "点按或左右拖动时间带查看当时的状态（已记录 ${dur(now - samples.first().t)}）"
        }

        renderRecent(pushes)
    }

    /** 最近推送：最近 800 条，每 20 条一组、每页 5 组，点组头展开（同时只展开一组）。 */
    private fun renderRecent(all: List<PushPt>) {
        val list = all.takeLast(PUSH_LIMIT).reversed()
        recentHeader.text = if (list.isEmpty()) "暂无" else
            "共 ${all.size} 条 · 每页 ${PAGE_GROUPS * GROUP_SIZE}"
        val sig = list.size to (list.firstOrNull()?.t ?: 0L)
        if (sig == recentSig && recent.childCount > 0) return
        recentSig = sig
        recentData = list
        expandedGroup = -1
        rebuildRecent()
    }

    private fun rebuildRecent() {
        recent.removeAllViews()
        if (recentData.isEmpty()) {
            recent.addView(text(13f, pal.textSecondary).apply { text = "暂无" })
            return
        }
        val groups = recentData.chunked(GROUP_SIZE)
        val pages = maxOf(1, (groups.size + PAGE_GROUPS - 1) / PAGE_GROUPS)
        recentPage = recentPage.coerceIn(0, pages - 1)
        val start = recentPage * PAGE_GROUPS
        val end = minOf(start + PAGE_GROUPS, groups.size)

        for (gi in start until end) {
            val g = groups[gi]
            val open = gi == expandedGroup
            recent.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, px(10), 0, px(10))
                isClickable = true
                setOnClickListener {
                    expandedGroup = if (open) -1 else gi
                    rebuildRecent()
                }
                Motion.press(this)
                addView(text(14f, pal.textPrimary, true).apply {
                    text = "最近 ${gi * GROUP_SIZE + 1}–${gi * GROUP_SIZE + g.size} 条"
                })
                addView(text(12f, pal.textSecondary).apply {
                    text = "${hm(g.last().t)} – ${hm(g.first().t)}"
                    setPadding(px(10), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(linkChip(if (open) "收起 ▴" else "展开 ▾", size = 12f))
            })
            if (open) for (p in g) recent.addView(pushRow(p))
            if (gi < end - 1) recent.addView(View(this).apply { setBackgroundColor(pal.grid) },
                LinearLayout.LayoutParams(-1, px(1)))
        }

        Motion.stagger((0 until recent.childCount).map { recent.getChildAt(it) }, step = 16, max = 10, dy = px(10).toFloat())

        if (pages > 1) recent.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(12), 0, px(2))
            addView(linkChip("‹ 上一页", if (recentPage == 0) pal.textSecondary else pal.series).apply {
                isEnabled = recentPage > 0
                setOnClickListener {
                    if (recentPage > 0) { recentPage--; expandedGroup = -1; rebuildRecent() }
                }
            })
            addView(text(12f, pal.textSecondary).apply {
                text = "第 ${recentPage + 1}/${pages} 页 · 共 ${recentData.size} 条"
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(linkChip("下一页 ›", if (recentPage >= pages - 1) pal.textSecondary else pal.series).apply {
                isEnabled = recentPage < pages - 1
                setOnClickListener {
                    if (recentPage < pages - 1) { recentPage++; expandedGroup = -1; rebuildRecent() }
                }
            })
        })
    }

    /** 图表详细模式：整屏放大散点图，仍然可以拖动查看单条。 */
    private fun showChartDetail() {
        if (lastPushes.isEmpty()) return
        val dlg = Dialog(this)
        val tipDefault = "点按看单条 · 双击或双指放大 · 放大后单指拖动"
        val tip = text(12f, pal.textSecondary).apply { text = tipDefault }
        val big = DelayChart(this, pal) { appInfo(it).first }.apply {
            chartHeightDp = 0f   // 不固定高度：权重撑满页头与页脚之间的空间
            zoomable = true
            from = lastFrom; to = lastTo
            points = lastPushes
            onPick = { s -> tip.text = s ?: tipDefault }
        }
        val ds = lastPushes.map { it.delay }.sorted()
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(17f, pal.textPrimary, true).apply { text = "推送延迟 · 详情" },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(linkChip("重置", pal.mutedTeal).apply {
                setOnClickListener { big.resetZoom(); tip.text = tipDefault }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
            addView(linkChip("关闭", pal.mutedSlate).apply {
                setOnClickListener { dlg.dismiss() }
            })
        }
        val line1 = View(this).apply { setBackgroundColor(pal.grid) }
        val line2 = View(this).apply { setBackgroundColor(pal.grid) }
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(12), 0, 0)
            addView(LinearLayout(this@MainActivity).apply {
                addView(legendItem(pal.series, "推送"))
                addView(legendItem(pal.critical, "超过 60 秒或被丢弃"))
            })
            addView(text(13f, pal.textPrimary).apply {
                text = "共 ${lastPushes.size} 条 · 中位 ${ds[ds.size / 2]}秒 · 最长 ${ds.last().toInt()}秒" +
                    " · 超时 ${lastPushes.count { it.delay > 60 || it.dropped }}"
                setPadding(0, px(10), 0, 0)
            })
            addView(text(12f, pal.textSecondary).apply {
                text = "点数多时按屏宽抽样绘制（每列保留最慢的一条），点按仍能定位到每一条推送；" +
                    "纵轴 1 分钟内为精确秒数、超过 1 分钟只标整分钟；双击放大、再双击复位"
                setPadding(0, px(6), 0, 0)
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.page)
            setPadding(px(16), px(10), px(16), px(10))
            addView(head)
            addView(tip)
            addView(line1, LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(10) })
            addView(big, LinearLayout.LayoutParams(-1, 0))
            addView(line2, LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(8) })
            addView(foot)
        }
        dlg.setContentView(box, ViewGroup.LayoutParams(-1, -1))
        dlg.window?.setBackgroundDrawable(ColorDrawable(pal.page))
        // 窗口铺满整屏（否则内容只有 wrap_content 高，页脚贴不到底）
        dlg.window?.attributes = (dlg.window?.attributes ?: WindowManager.LayoutParams()).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.MATCH_PARENT
            gravity = Gravity.TOP or Gravity.FILL_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 30) {
                flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            }
        }
        if (Build.VERSION.SDK_INT >= 30) dlg.window?.setDecorFitsSystemWindows(false)
        dlg.show()
        dlg.window?.setLayout(-1, -1)
        styleBars(dlg.window)
        box.post { Motion.enterSheet(box, px(16).toFloat()) }
        // 让页面底色铺到底（不铺的话手势条区域会是一条黑边）
        dlg.window?.decorView?.setOnApplyWindowInsetsListener { _, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars())
                box.setPadding(px(16), px(8) + b.top, px(16), px(10) + b.bottom)
            }
            ins
        }
        // 图表高度 = 可用高度 － 页头页脚实际占用：页头顶到顶部、页脚顶到底部，中间自适应
        // 可用高度取内容容器的真实高度（窗口实际可用区），避免 decor 高度与可用区不一致导致页脚被挤掉
        fun fitChart() {
            box.post {
                val avail = (box.parent as? View)?.height?.takeIf { it > 0 }
                    ?: (dlg.window?.decorView?.height ?: 0)
                if (avail <= 0 || box.childCount == 0) return@post
                val lp = big.layoutParams as ViewGroup.LayoutParams
                val last = box.getChildAt(box.childCount - 1)
                val natural = last.bottom + box.paddingBottom - lp.height   // 不含图表的净高度
                if (natural <= 0) {
                    lp.height = avail * 3 / 5
                    big.requestLayout()
                    fitChart()
                    return@post
                }
                val h = (avail - natural).coerceAtLeast(px(180))
                if (h != lp.height) {
                    lp.height = h
                    big.requestLayout()
                }
            }
        }
        fitChart()
        box.postDelayed({ fitChart() }, 250)
    }

    private fun hideNav() {
        if (navHidden || !::navBar.isInitialized) return
        navHidden = true
        navBar.animate().translationY((navBar.height + px(28)).toFloat())
            .alpha(0f).setDuration(180).start()
    }

    private fun showNav() {
        if (!navHidden || !::navBar.isInitialized) return
        navHidden = false
        navBar.animate().translationY(0f).alpha(1f).setDuration(180).start()
    }

    private fun pushRow(p: PushPt): View {
        val (name, icon) = appInfo(p.pkg)
        val late = p.delay > 60 || p.dropped
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(6), 0, px(6))
            addView(ImageView(this@MainActivity).apply { setImageDrawable(icon) },
                LinearLayout.LayoutParams(px(28), px(28)).apply { marginEnd = px(12) })
            addView(text(15f, pal.textPrimary).apply { text = name; isSingleLine = true },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(13f, pal.textSecondary).apply { text = hm(p.t) },
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(12) })
            if (late) addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.critical) }
            }, LinearLayout.LayoutParams(px(8), px(8)).apply { marginEnd = px(6) })
            addView(text(14f, pal.textPrimary, late).apply {
                text = if (p.dropped) "被丢弃" else if (p.delay < 1) "${p.delay}秒" else "${p.delay.toInt()}秒"
                gravity = Gravity.END
                minWidth = px(48)
            })
        }
    }

    // ── 二级页面 ──

    private fun dialogText(body: String): View = ScrollView(this).apply {
        addView(TextView(this@MainActivity).apply {
            text = body; textSize = 14f; setTextIsSelectable(true)
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(px(22), px(12), px(22), px(12))
        })
    }

    // ── 详情 / 日志：整屏面板，分组卡片 + 左标签右取值，长的值自动换行 ──

    /** 一行「标签 + 取值」，tone：0 普通、1 正常、2 注意、3 异常 */
    private class KV(val k: String, val v: String, val tone: Int = 0)

    private fun toneColor(t: Int) = when (t) {
        1 -> pal.level(Level.OK)
        2 -> pal.level(Level.WARN)
        3 -> pal.level(Level.BAD)
        else -> pal.textPrimary
    }

    /** 分组卡片：小标题 + 圆角卡片，行间 1dp 分隔线 */
    private fun detailGroup(parent: LinearLayout, title: String, rows: List<KV>, first: Boolean = false) {
        if (rows.isEmpty()) return
        parent.addView(text(12f, pal.textSecondary, true).apply {
            text = title
            setPadding(px(6), px(if (first) 16 else 18), px(6), px(8))
        })
        val g = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(pal.surface)
                setStroke(px(1), pal.grid)
            }
            clipToOutline = true
        }
        parent.addView(g, LinearLayout.LayoutParams(-1, -2))
        rows.forEachIndexed { i, kv ->
            if (i > 0) g.addView(View(this).apply { setBackgroundColor(pal.grid) },
                LinearLayout.LayoutParams(-1, px(1)).apply { leftMargin = px(16) })
            g.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), px(12), px(16), px(12))
                addView(text(13f, pal.textSecondary).apply { text = kv.k },
                    LinearLayout.LayoutParams(0, -2, 1f))
                addView(text(13f, toneColor(kv.tone), kv.tone != 0).apply {
                    text = kv.v
                    gravity = Gravity.END
                    setLineSpacing(px(2).toFloat(), 1f)
                }, LinearLayout.LayoutParams(0, -2, 1.4f))
            })
        }
    }

    /** 整屏面板：页头（标题 + 动作）+ 内容 + 可选页脚，和图表详情页同一套观感 */
    /** 子级页同一行的动作按钮：按位置换低饱和色，顺序固定，方便用户认位置。 */
    private fun rowTone(i: Int): Int = when (i % 5) {
        0 -> pal.mutedBlue
        1 -> pal.mutedTeal
        2 -> pal.mutedOlive
        3 -> pal.mutedClay
        else -> pal.mutedPlum
    }

    private fun openSheet(
        title: String,
        actions: List<Pair<String, () -> Unit>>,
        content: View,
        footer: View? = null
    ): Dialog {
        val dlg = Dialog(this)
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(17f, pal.textPrimary, true).apply { text = title },
                LinearLayout.LayoutParams(0, -2, 1f))
            actions.forEachIndexed { i, (label, fn) ->
                addView(linkChip(label, rowTone(i)).apply { setOnClickListener { fn() } },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
            }
            addView(linkChip("关闭", pal.mutedSlate).apply { setOnClickListener { dlg.dismiss() } })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.page)
            setPadding(px(16), px(10), px(16), px(10))
            addView(head)
            addView(View(this@MainActivity).apply { setBackgroundColor(pal.grid) },
                LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(10) })
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            footer?.let { addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) }) }
        }
        dlg.setContentView(box, ViewGroup.LayoutParams(-1, -1))
        dlg.window?.setBackgroundDrawable(ColorDrawable(pal.page))
        dlg.window?.attributes = (dlg.window?.attributes ?: WindowManager.LayoutParams()).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.MATCH_PARENT
            gravity = Gravity.TOP or Gravity.FILL_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 30) {
                flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            }
        }
        if (Build.VERSION.SDK_INT >= 30) dlg.window?.setDecorFitsSystemWindows(false)
        dlg.show()
        dlg.window?.setLayout(-1, -1)
        styleBars(dlg.window)
        box.post { Motion.enterSheet(box, px(16).toFloat()) }
        dlg.window?.decorView?.setOnApplyWindowInsetsListener { _, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars())
                box.setPadding(px(16), b.top + px(2), px(16), px(10) + b.bottom)
            }
            ins
        }
        return dlg
    }

    private fun copyToClipboard(t: String, tip: String) {
        runCatching {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("fcm-monitor", t))
        }
        android.widget.Toast.makeText(this, tip, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** dumpsys 给的是 {100 Cell(0)} 这种原始串，换成看得懂的说法 */
    private fun prettyNetwork(raw: String): String {
        val t = raw.removePrefix("GcmNetwork").trim()
        if (t.isEmpty()) return "未知"
        val low = t.lowercase()
        return when {
            low.contains("wifi") -> "Wi-Fi"
            low.contains("cell") || low.contains("mobile") -> "蜂窝网络"
            else -> t.replace("{", "").replace("}", "").trim().ifEmpty { "未知" }
        }
    }

    private fun showDetails() {
        showNav()
        val s = last ?: return
        val now = s.optLong("time")
        val g = s.optJSONObject("gcm") ?: JSONObject()
        val sam = s.optJSONObject("samsung") ?: JSONObject()
        val st = s.optJSONObject("status")
        val h = s.optJSONObject("history") ?: JSONObject()
        val sum = summarize(s, "")

        // 统计口径与首页数字卡保持一致
        val pushes = mutableListOf<PushPt>()
        h.optJSONArray("pushes")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.getJSONArray(i)
                pushes += PushPt(p.getLong(0), p.getString(1), p.getDouble(2), p.getBoolean(3))
            }
        }
        val today = startOfToday()
        fun count(arr: org.json.JSONArray?, since: Long) =
            if (arr == null) 0 else (0 until arr.length()).count { arr.getLong(it) >= since }

        val ds = pushes.map { it.delay }.sorted()
        val since = connectedSince(s)

        val conn = mutableListOf<KV>()
        if (g.optBoolean("connected")) {
            conn += KV("服务器", "${g.optString("host")}:${g.optInt("port")}")
            conn += KV("IP", g.optString("ip"))
            conn += KV("连接方式", if (g.optBoolean("vpn")) "经代理" else "直连")
            conn += KV("网络", prettyNetwork(g.optString("network")))
            if (since > 0) conn += KV("本次连接", dur(now - since), 1)
        } else {
            val e = g.optString("error")
            conn += KV("状态", if (e.isEmpty()) "未连接" else "未连接：$e", 3)
        }
        if (g.optLong("last_server_rx") > 0) {
            conn += KV("最近服务器数据", dur(now - g.optLong("last_server_rx")) + "前")
        }
        if (g.optString("last_close").isNotEmpty()) conn += KV("上次断开", g.optString("last_close"))

        val sec = mutableListOf<KV>()
        if (!sam.optBoolean("present")) {
            sec += KV("模块", "本机没有该三星模块")
        } else {
            val limit = sam.optBoolean("limit")
            sec += KV("三星判定", if (limit) "谷歌不可用，限制中" else "谷歌可用，未限制", if (limit) 2 else 1)
            sec += KV("三星充电状态", if (sam.optBoolean("charging")) "充电中" else "未充电")
            val ok = sam.optBoolean("gms_can_connect")
            sec += KV("GMS 联网", if (ok) "正常" else "被拦截", if (ok) 1 else 3)
            val fw = s.optInt("fw_rules")
            when {
                fw < 0 -> sec += KV("端口放行", "不适用（Shizuku shell 模式）")
                fw >= 6 -> sec += KV("端口放行", "$fw/6", 1)
                else -> sec += KV("端口放行", "$fw/6", 2)
            }
        }

        val push = mutableListOf<KV>()
        push += KV("今日推送", "${pushes.count { it.t >= today }} 条")
        push += KV("今日断线", "${count(h.optJSONArray("closes"), today)} 次",
            if (count(h.optJSONArray("closes"), today) > 0) 2 else 0)
        push += KV("今日放开拦截", "${count(h.optJSONArray("unblocks"), today)} 次")
        if (ds.isNotEmpty()) {
            push += KV("近 24 小时", "${pushes.size} 条")
            push += KV("中位延迟", "${ds[ds.size / 2].toInt()} 秒")
            push += KV("最长延迟", dur(ds.last().toLong()))
            push += KV("超时", "${pushes.count { it.delay > 60 || it.dropped }} 条（超过 60 秒或被丢弃）",
                if (pushes.any { it.delay > 60 || it.dropped }) 2 else 0)
        }

        val dae = mutableListOf<KV>()
        val run = s.optBoolean("daemon_running")
        dae += KV("状态", if (run) "运行中 · pid ${s.optInt("daemon_pid")}" else "未运行", if (run) 1 else 3)
        if (s.optBoolean("disabled")) dae += KV("检查", "已暂停（存在 disable 文件）", 2)
        if (st != null) {
            val region = st.optString("region")
            dae += KV("版本", st.optString("version") +
                (if (region.isEmpty()) "" else " · $region" + if (region == "HK") "（港版）" else ""))
            val ivl = st.optInt("interval_s", 0)
            if (ivl > 0) dae += KV("检测周期", "每 ${ivl / 60} 分钟一次")
            dae += KV("已检查", "${st.optInt("checks")} 轮")
            dae += KV("主动心跳", "${st.optInt("heartbeats")} 次")
            dae += KV("假在线", "${st.optInt("zombies")} 次", if (st.optInt("zombies") > 0) 2 else 0)
            val fail = st.optInt("reconnect_fail")
            dae += KV("强制重连", "${st.optInt("reconnects")} 次" + if (fail > 0) "（失败 $fail）" else "",
                if (fail > 0) 2 else 0)
            dae += KV("补防火墙规则", "${st.optInt("firewall_fixes")} 条")
            dae += KV("累计放开三星拦截", "${st.optInt("samsung_unblocks")} 次")
            val lastCheck = st.optString("last_check")
            dae += KV("上次检查", prettyCheck(lastCheck), if (lastCheck.startsWith("error")) 3 else 0)
            val wake = st.optBoolean("wakeable_timer")
            dae += KV("熄屏唤醒", if (wake) "可用" else "不可用", if (wake) 0 else 2)
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(12), 0, px(12))
        }
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(pal.surface)
                setStroke(px(1), pal.grid)
            }
            setPadding(px(16), px(14), px(16), px(14))
            addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(pal.level(sum.level))
                }
            }, LinearLayout.LayoutParams(px(10), px(10)).apply { marginEnd = px(10) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(17f, pal.textPrimary, true).apply { text = sum.title })
                addView(text(13f, pal.textSecondary).apply { text = sum.detail })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2))
        detailGroup(body, "连接", conn, first = true)
        detailGroup(body, "三星拦截", sec)
        detailGroup(body, "推送", push)
        detailGroup(body, "守护进程", dae)

        val plain = buildString {
            append(sum.title).append(' ').append(sum.detail).append("\n")
            fun dump(title: String, rows: List<KV>) {
                if (rows.isEmpty()) return
                append("\n[").append(title).append("]\n")
                rows.forEach { append(it.k).append("：").append(it.v).append("\n") }
            }
            dump("连接", conn); dump("三星拦截", sec); dump("推送", push); dump("守护进程", dae)
            append("\n更新于 ").append(currentTimeText())
        }
        val foot = text(12f, pal.textSecondary).apply {
            text = "更新于 ${currentTimeText()} · 右上「复制」可导出这段文字"
            setPadding(0, px(8), 0, px(2))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        openSheet("详情", listOf("复制" to { copyToClipboard(plain, "详情已复制") }), scroll, foot)
    }

    /** 守护进程写的 last_check 是英文状态码，翻成中文顺带统一单位 */
    private fun prettyCheck(raw: String): String {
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

    private fun currentTimeText(): String {
        val c = Calendar.getInstance()
        return String.format(
            "%02d:%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND)
        )
    }

    /** 守护进程的事件串里夹着 dumpsys / 代码里的英文枚举，顺手换成中文 */
    private fun prettyLogMsg(m: String): String = m
        .replace(Regex("网络\\s*GcmNetwork\\{[^}]*\\}"), "网络不可用")
        .replace("not-connected", "未连上")
        .replace("hosts-switched", "已换服务器地址")
        .replace("zombie", "假在线")
        .replace("个 socket", "个连接")
        .replace("Socket", "连接")

    private fun logTone(msg: String): Int = when {
        msg.contains("ERROR") -> 3
        msg.contains("假在线") || msg.contains("未连接") || msg.contains("失败") -> 2
        msg.contains("启动") || msg.contains("重连成功") || msg.contains("补上") -> 1
        else -> 0
    }

    private fun showLog(onlyBad: Boolean = false) {
        showNav()
        scope.launch {
            val raw = withContext(Dispatchers.IO) { Keeper.log() }
            val lines = raw.lines().filter { it.isNotBlank() }
            val recent = lines.asReversed().take(300)
            val shown = if (onlyBad) recent.filter { logTone(it.substring(minOf(20, it.length))) >= 2 } else recent
            val body = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, px(10), 0, px(12))
            }
            if (shown.isEmpty()) {
                body.addView(text(14f, pal.textSecondary).apply {
                    text = if (onlyBad) "最近 ${recent.size} 行里没有异常事件" else "日志为空，守护进程还没写过事件"
                    setPadding(px(6), px(24), 0, 0)
                })
            } else {
                val list = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = px(16).toFloat()
                        setColor(pal.surface)
                        setStroke(px(1), pal.grid)
                    }
                    clipToOutline = true
                }
                var lastDate = ""
                shown.forEachIndexed { idx, line ->
                    val date = if (line.length >= 10) line.substring(0, 10) else ""
                    val time = if (line.length >= 19) line.substring(11, 19) else ""
                    val msg = if (line.length >= 20) line.substring(20) else line
                    if (date.isNotEmpty() && date != lastDate) {
                        lastDate = date
                        list.addView(text(11f, pal.textSecondary, true).apply {
                            text = date
                            setPadding(px(16), px(10), px(16), px(2))
                        })
                    } else if (idx > 0) {
                        list.addView(View(this@MainActivity).apply { setBackgroundColor(pal.grid) },
                            LinearLayout.LayoutParams(-1, px(1)).apply { leftMargin = px(16) })
                    }
                    val tone = logTone(msg)
                    list.addView(LinearLayout(this@MainActivity).apply {
                        gravity = Gravity.TOP
                        setPadding(px(16), px(9), px(16), px(9))
                        addView(text(11f, pal.textSecondary).apply {
                            text = time
                            typeface = Typeface.MONOSPACE
                        }, LinearLayout.LayoutParams(px(58), -2))
                        addView(text(13f, toneColor(tone)).apply {
                            text = prettyLogMsg(msg)
                            setLineSpacing(px(3).toFloat(), 1f)
                        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
                    })
                }
                body.addView(list, LinearLayout.LayoutParams(-1, -2))
            }
            val foot = text(12f, pal.textSecondary).apply {
                text = when {
                    onlyBad -> "只看异常 · 命中 ${shown.size} 行（最近 ${recent.size} 行里）"
                    lines.size > shown.size -> "共 ${lines.size} 行 · 显示最新 ${shown.size} 行"
                    else -> "共 ${lines.size} 行"
                }
                setPadding(0, px(8), 0, px(2))
            }
            lateinit var dlg: Dialog
            val toggleLabel = if (onlyBad) "显示全部" else "只看异常"
            val toggle: () -> Unit = { dlg.dismiss(); showLog(!onlyBad) }
            val refresh: () -> Unit = { dlg.dismiss(); showLog(onlyBad) }
            dlg = openSheet(
                "事件日志",
                listOf(
                    toggleLabel to toggle,
                    "复制" to { copyToClipboard(shown.joinToString("\n"), "日志已复制") },
                    "刷新" to refresh
                ),
                ScrollView(this@MainActivity).apply { addView(body) },
                foot
            )
        }
    }

    // ── 设置（分组列表，后续加项只需在对应分组里再 add 一行）──

    /** 分组标题：小号次要色 + 上间距，模仿系统设置页的分组感 */
    private fun settingsHeader(parent: LinearLayout, title: String, first: Boolean = false) {
        parent.addView(text(12f, pal.textSecondary, true).apply {
            text = title
            setPadding(px(6), px(if (first) 4 else 18), px(6), px(8))
        })
    }

    /** 一组圆角卡片，行与行之间用 1dp 分隔线 */
    private fun settingsGroup(parent: LinearLayout): LinearLayout {
        val g = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(pal.surface)
                setStroke(px(1), pal.grid)
            }
            clipToOutline = true
        }
        parent.addView(g, LinearLayout.LayoutParams(-1, -2))
        return g
    }

    private fun settingsDivider(parent: LinearLayout) {
        parent.addView(View(this).apply { setBackgroundColor(pal.grid) },
            LinearLayout.LayoutParams(-1, px(1)).apply { leftMargin = px(16) })
    }

    /** 普通设置行：标题（+ 说明）+ 右侧取值 + 可选箭头，整行可点 */
    private fun settingsRow(
        parent: LinearLayout,
        title: String,
        subtitle: String? = null,
        value: String? = null,
        arrow: Boolean = false,
        onClick: (() -> Unit)? = null
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(13), px(16), px(13))
            minimumHeight = px(56)
            if (onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
                Motion.press(this)
            }
        }
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(15f, pal.textPrimary).apply { text = title })
            if (subtitle != null) addView(text(12f, pal.textSecondary).apply {
                text = subtitle
                setPadding(0, px(3), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (value != null) row.addView(text(13f, pal.textSecondary).apply {
            text = value
            gravity = Gravity.END
            setPadding(px(10), 0, 0, 0)
        })
        if (arrow) row.addView(text(16f, pal.textSecondary).apply {
            text = "›"
            setPadding(px(6), 0, 0, 0)
        })
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /** 开关行：右侧 Switch，点击整行也能切换 */
    private fun settingsSwitchRow(
        parent: LinearLayout,
        title: String,
        subtitle: String? = null,
        checked: Boolean,
        default: Boolean? = null,
        onChange: (Boolean) -> Unit
    ) {
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(13), px(12), px(13))
            minimumHeight = px(56)
            isClickable = true
            setOnClickListener { sw.isChecked = !sw.isChecked }
            if (default != null) setOnLongClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(title)
                    .setMessage("恢复默认：${if (default) "开启" else "关闭"}")
                    .setPositiveButton("恢复") { _, _ -> sw.isChecked = default }
                    .setNegativeButton("取消", null)
                    .styledShow()
                true
            }
        }
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(15f, pal.textPrimary).apply { text = title })
            if (subtitle != null) addView(text(12f, pal.textSecondary).apply {
                text = subtitle
                setPadding(0, px(3), px(0), 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) })
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    // ── FCM 应用 · 电池 / 后台 / 通知的快捷设置 ─────────────────────────

    /** 一览支持 FCM 的应用，逐个或一键加白名单；状态读自 dumpsys deviceidle / am / appops。 */
    private fun showApps() {
        showNav()
        val apps = Hygiene.scan(this)
        val keep = prefs.getBoolean(MonitorService.KEY_APPS_KEEP, true)
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val summary = text(13f, pal.textPrimary, true)
        val foot = text(12f, pal.textSecondary)
        var keyword = ""
        var scopeSel = 0     // 0 全部 / 1 用户应用 / 2 系统应用
        var filter = ""      // "" 全部 / "battery" 电池未优化 / "bucket" 后台非活跃 / "notif" 通知关
        var state: Map<String, Hygiene.State> = emptyMap()
        var reloadRef: () -> Unit = {}   // 控件回调里要刷新，先留空壳
        var renderRef: () -> Unit = {}

        val search = EditText(this).apply {
            hint = "搜索应用名或包名"
            setSingleLine()
            textSize = 14f
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            background = rounded(pal.surface, 14).apply { setStroke(px(1), pal.grid) }
            setPadding(px(14), px(9), px(14), px(9))
        }

        // 系统 / 用户应用：下拉式切换
        val scopeSpinner = Spinner(this, Spinner.MODE_DROPDOWN).apply {
            adapter = object : ArrayAdapter<String>(
                this@MainActivity, android.R.layout.simple_spinner_item,
                listOf("全部应用", "用户应用", "系统应用")
            ) {
                override fun getView(pos: Int, cv: View?, parent: ViewGroup): View =
                    (super.getView(pos, cv, parent) as TextView).apply {
                        setTextColor(pal.textPrimary)
                        textSize = 14f
                    }

                override fun getDropDownView(pos: Int, cv: View?, parent: ViewGroup): View =
                    (super.getDropDownView(pos, cv, parent) as TextView).apply {
                        setTextColor(pal.textPrimary)
                        textSize = 14f
                    }
            }
            background = rounded(pal.surface, 14).apply { setStroke(px(1), pal.grid) }
            setPadding(px(6), 0, px(6), 0)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    scopeSel = pos
                    renderRef()
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        // 状态筛选按钮：电池未优化 / 后台非活跃 / 通知关
        val chipBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipBar)
        }
        val filterDefs = listOf(
            "" to "全部状态", "battery" to "电池未优化",
            "bucket" to "后台非活跃", "notif" to "通知关闭"
        )

        fun paintChips() {
            chipBar.removeAllViews()
            for ((key, label) in filterDefs) {
                val on = filter == key
                val chip = text(12f, if (on) Color.WHITE else pal.series, true).apply {
                    text = label
                    gravity = Gravity.CENTER
                    setPadding(px(11), px(6), px(11), px(6))
                    background = GradientDrawable().apply {
                        cornerRadius = px(14).toFloat()
                        if (on) setColor(pal.series) else setStroke(px(1), pal.series)
                    }
                    setOnClickListener {
                        filter = if (on) "" else key
                        paintChips()
                        renderRef()
                    }
                }
                chipBar.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
            }
        }

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(8), px(14), px(12))
            addView(summary)
            addView(
                LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(scopeSpinner, LinearLayout.LayoutParams(0, px(42), 1f))
                },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) }
            )
            addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(chipScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(listBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        }
        val content = ScrollView(this).apply { addView(inner) }

        fun render() {
            val kw = keyword.lowercase()
            var shown = apps
            if (scopeSel == 1) shown = shown.filter { !it.system }
            if (scopeSel == 2) shown = shown.filter { it.system }
            if (kw.isNotEmpty()) shown = shown.filter {
                it.label.lowercase().contains(kw) || it.pkg.lowercase().contains(kw)
            }
            if (filter.isNotEmpty()) shown = shown.filter { a ->
                val s = state[a.pkg]
                when (filter) {
                    "battery" -> s != null && !s.whitelisted
                    "bucket" -> s != null && s.bucket != 5 && s.bucket > 10
                    "notif" -> s != null && s.notif == "ignore"
                    else -> true
                }
            }
            listBox.removeAllViews()
            for (a in shown) listBox.addView(
                appRow(a, state[a.pkg]) { reloadRef() },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) }
            )
            Motion.stagger((0 until listBox.childCount).map { listBox.getChildAt(it) }, step = 14, max = 9, dy = px(10).toFloat())
            if (shown.isEmpty()) listBox.addView(text(13f, pal.textSecondary).apply {
                text = if (kw.isNotEmpty()) "没有匹配「$keyword」的应用" else "没有符合当前筛选条件的应用"
                setPadding(px(4), px(12), px(4), px(12))
            })
            val ok = shown.count { state[it.pkg]?.whitelisted == true }
            summary.text = if (scopeSel == 0) "全部 ${shown.size} 个 · 已加白名单 $ok 个"
            else "${arrayOf("全部", "用户", "系统")[scopeSel]} ${shown.size} 个（共 ${apps.size} 个） · 已加白名单 $ok 个"
        }

        fun reload() {
            summary.text = "正在读取 ${apps.size} 个应用…"
            scope.launch {
                state = withContext(Dispatchers.IO) {
                    runCatching { Hygiene.states(apps.map { it.pkg }) }.getOrDefault(emptyMap())
                }
                render()
                val st = last?.optJSONObject("status")
                val wf = st?.optInt("app_whitelist_fixes", 0) ?: 0
                val bf = st?.optInt("app_bucket_fixes", 0) ?: 0
                val uf = st?.optInt("app_unstop_fixes", 0) ?: 0
                foot.text = if (!keep) "自动维持已关：只在点「一键优化」时执行一次；打开开关后守护程序会每轮复检"
                else "自动维持已开：守护程序每轮复检白名单、30 分钟内轮换复检分组与强停标志" +
                    (if (wf + bf + uf > 0) "；已恢复 白名单 $wf 次 / 分组 $bf 次 / 强停 $uf 次" else "")
            }
        }

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                keyword = s?.toString()?.trim().orEmpty()
                render()
            }

            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        openSheet(
            "FCM 应用",
            listOf(
                "一键优化" to {
                    summary.text = "正在优化 ${apps.size} 个应用…"
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            val r = Hygiene.optimize(apps.map { it.pkg })
                            if (keep) Keeper.syncApps(apps.map { it.pkg })
                            r
                        }
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            if (ok) "已加入电池白名单并设为活跃" else "部分失败，检查 root / Shizuku",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        reload()
                    }
                }
            ),
            content,
            foot
        )
        if (keep) scope.launch {
            withContext(Dispatchers.IO) { Keeper.syncApps(apps.map { it.pkg }) }
        }
        paintChips()
        reloadRef = ::reload
        renderRef = ::render
        reload()
    }

    private fun appRow(a: Hygiene.App, st: Hygiene.State?, reload: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(11), px(12), px(11))
            background = rounded(pal.surface, 14).apply { setStroke(px(1), pal.grid) }
            isClickable = true
        }
        Motion.press(row)
        row.addView(ImageView(this).apply {
            a.icon?.let { setImageDrawable(it) }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(px(36), px(36)).apply { marginEnd = px(12) })

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(15f, pal.textPrimary).apply {
            text = if (a.system) "${a.label} · 系统" else a.label
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        col.addView(text(11f, pal.textSecondary).apply {
            text = a.pkg
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, px(2), 0, 0)
        })
        val status = when {
            st == null -> "读取中…"
            else -> (if (st.whitelisted) "电池 已优化" else "电池 未优化") +
                " · 后台 " + Hygiene.bucketLabel(st.bucket) +
                " · 通知 " + when (st.notif) {
                    "allow" -> "开"
                    "ignore" -> "关"
                    else -> "默认"
                }
        }
        col.addView(text(11f, toneColor(if (st?.whitelisted == true) 1 else 2)).apply {
            text = status
            setPadding(0, px(3), 0, 0)
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(linkChip("设置").apply { setOnClickListener { appMenu(a, reload) } })
        return row
    }

    private fun appMenu(a: Hygiene.App, reload: () -> Unit) {
        val items = arrayOf(
            "加入电池白名单", "设为活跃分组", "允许后台运行",
            "强行停止", "启动应用",
            "移出白名单 / 恢复后台默认",
            "打开通知设置", "应用信息"
        )
        AlertDialog.Builder(this)
            .setTitle(a.label)
            .setItems(items) { _, which ->
                when (which) {
                    0, 1, 2 -> scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            when (which) {
                                0 -> Hygiene.optimize(listOf(a.pkg))
                                1 -> Hygiene.optimize(listOf(a.pkg), whitelist = false)
                                else -> Priv.exec(
                                    "cmd appops set ${a.pkg} RUN_ANY_IN_BACKGROUND allow", 20
                                ).code == 0
                            }
                        }
                        toast(if (ok) "已处理：${a.label}" else "失败，检查 root / Shizuku")
                        reload()
                    }
                    3 -> scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.forceStop(a.pkg) }
                        val keep = prefs.getBoolean(MonitorService.KEY_APPS_KEEP, true)
                        toast(
                            if (!ok) "强行停止失败，检查 root / Shizuku"
                            else if (keep) "已强行停止；自动维持开着，守护程序会在 30 分钟内把它复位"
                            else "已强行停止：${a.label}"
                        )
                        reload()
                    }
                    4 -> scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.launch(a.pkg) }
                        toast(if (ok) "已启动：${a.label}" else "没有可启动的界面，或权限不足")
                        reload()
                    }
                    5 -> scope.launch {
                        val ok = withContext(Dispatchers.IO) { Hygiene.relax(a.pkg) }
                        toast(if (ok) "已移出白名单并恢复后台默认：${a.label}" else "失败，检查 root / Shizuku")
                        reload()
                    }
                    6 -> openNotificationSettings(a.pkg)
                    else -> openAppInfo(a.pkg)
                }
            }
            .styledShow()
    }

    private fun openNotificationSettings(pkg: String) {
        val i = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg)
        if (!runCatching { startActivity(i) }.isSuccess) openAppInfo(pkg)
    }

    private fun openAppInfo(pkg: String) {
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:$pkg")
                )
            )
        }
    }

    /** 本应用忽略电池优化：优先走系统弹窗，拿不到就退回 root 直接加白名单。 */
    private fun requestIgnoreBattery() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)) {
            android.widget.Toast.makeText(this, "已经在白名单里了", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val i = Intent(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:$packageName")
        )
        val opened = runCatching { startActivity(i); true }.getOrDefault(false)
        if (opened) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { Hygiene.optimize(listOf(packageName)) }
            android.widget.Toast.makeText(
                this@MainActivity,
                if (ok) "已通过 root 加入白名单" else "失败，检查 root / Shizuku",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun showSettings() {
        showNav()
        val themeNow = prefs.getString(MonitorService.KEY_THEME, MonitorService.THEME_SYSTEM)
            ?: MonitorService.THEME_SYSTEM
        val themeLabel = when (themeNow) {
            MonitorService.THEME_LIGHT -> "浅色"
            MonitorService.THEME_DARK -> "深色"
            else -> "跟随系统"
        }
        val appVer = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        val daemonVer = last?.optJSONObject("status")?.optString("version").orEmpty().ifEmpty { "未运行" }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(6), px(12), px(8))
        }

        settingsHeader(content, "权限", first = true)
        settingsGroup(content).apply {
            val now = Priv.resolve()
            val shRun = Priv.shizukuRunning()
            val shGranted = Priv.shizukuGranted()
            settingsRow(
                this, "提权方式",
                subtitle = when (Priv.preferred()) {
                    MonitorService.PRIV_ROOT -> "只用 root；root 不可用时退回自动"
                    MonitorService.PRIV_SHIZUKU -> "只用 Shizuku；未授权时退回自动"
                    else -> "默认：root 优先，没有 root 时自动用 Shizuku"
                },
                value = when (Priv.preferred()) {
                    MonitorService.PRIV_ROOT -> "仅 root"
                    MonitorService.PRIV_SHIZUKU -> "仅 Shizuku"
                    else -> "自动"
                },
                arrow = true
            ) {
                val keys = arrayOf(
                    MonitorService.PRIV_AUTO, MonitorService.PRIV_ROOT, MonitorService.PRIV_SHIZUKU
                )
                val labels = arrayOf("自动（root 优先）", "仅 root", "仅 Shizuku")
                val cur = keys.indexOf(Priv.preferred()).coerceAtLeast(0)
                var picked = cur
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("提权方式")
                    .setSingleChoiceItems(labels, cur) { _, which -> picked = which }
                    .setPositiveButton("应用") { _, _ ->
                        if (keys[picked] != keys[cur]) {
                            Priv.setPreferred(keys[picked])
                            settingsDlg?.dismiss()
                            recreate()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .styledShow()
            }
            settingsDivider(this)
            settingsRow(
                this, "当前授权",
                subtitle = when {
                    now == Priv.Mode.ROOT -> "root 可用，完整功能（防火墙 / hosts / 杀连接）"
                    now == Priv.Mode.SHIZUKU && Priv.effectiveRoot() ->
                        "Shizuku 授权，且它的服务端是 root，完整功能可用"
                    now == Priv.Mode.SHIZUKU -> "Shizuku 模式：只能监控与重连，改防火墙 / hosts 需要 root"
                    else -> "未取得 root，也没有 Shizuku 授权"
                },
                value = now.label
            )
            settingsDivider(this)
            if (!shRun) {
                settingsRow(this, "Shizuku", subtitle = "未检测到 Shizuku 服务，可先安装并启动 Shizuku", value = "不可用")
            } else if (!shGranted) {
                settingsRow(this, "申请 Shizuku 授权", subtitle = "没有 root 时用它降级运行", arrow = true) {
                    val msg = Priv.requestShizuku()
                    android.widget.Toast.makeText(
                        this@MainActivity,
                        msg.ifEmpty { "已提交给 Shizuku，请在弹出的窗口里允许" },
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                settingsRow(
                    this, "Shizuku",
                    subtitle = if (Priv.effectiveRoot()) "已授权（服务端为 root，通道里等同 root）"
                    else "已授权（shell 身份，仅监控与重连）",
                    value = "已连接", arrow = true
                ) {
                    Thread {
                        val r = Priv.shizukuSelfCheck()
                        runOnUiThread {
                            android.widget.Toast.makeText(
                                this@MainActivity, r, android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }.start()
                }
            }
        }

        settingsHeader(content, "外观")
        settingsGroup(content).apply {
            settingsRow(
                this, "主题",
                subtitle = "跟随系统时随系统深色模式自动切换",
                value = themeLabel, arrow = true
            ) {
                val modes = arrayOf("跟随系统", "浅色", "深色")
                val keys = arrayOf(
                    MonitorService.THEME_SYSTEM, MonitorService.THEME_LIGHT, MonitorService.THEME_DARK
                )
                val cur = keys.indexOf(themeNow).coerceAtLeast(0)
                var picked = cur
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("主题")
                    .setSingleChoiceItems(modes, cur) { _, which -> picked = which }
                    .setPositiveButton("应用") { _, _ ->
                        if (keys[picked] != themeNow) {
                            prefs.edit().putString(MonitorService.KEY_THEME, keys[picked]).apply()
                            settingsDlg?.dismiss()
                            recreate()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .styledShow()
            }
            settingsDivider(this)
            settingsSwitchRow(
                this, "显示包名与版本信息",
                subtitle = "开启后在设置里多出一块信息：包名、版本号、守护进程版本、设备与系统",
                checked = prefs.getBoolean(MonitorService.KEY_SHOW_BUILD, false),
                default = false
            ) { on ->
                prefs.edit().putBoolean(MonitorService.KEY_SHOW_BUILD, on).apply()
                settingsDlg?.dismiss()
                showSettings()
            }
        }

        settingsHeader(content, "运行")
        settingsGroup(content).apply {
            settingsSwitchRow(
                this, "自动启动守护进程",
                subtitle = "取得 root 或 Shizuku 后自动拉起；主页点「停止」后本次开机内不再自动启动",
                checked = prefs.getBoolean(MonitorService.KEY_AUTOSTART, true),
                default = true
            ) { on -> prefs.edit().putBoolean(MonitorService.KEY_AUTOSTART, on).apply() }
            settingsDivider(this)
            val region = last?.optJSONObject("status")?.optString("region").orEmpty()
            val ivl = last?.optJSONObject("status")?.optInt("interval_s", 0) ?: 0
            val ivlText = if (ivl > 0) "每 ${ivl / 60} 分钟" else "每 3 分钟"
            settingsRow(
                this, "守护进程",
                subtitle = if (region == "HK") ivlText + "检查一次（港版已放宽，避免误判假在线）"
                else ivlText + "检查一次 GCM 状态；受 root / Shizuku 托管常驻",
                value = daemonVer
            )
        }

        settingsHeader(content, "电池与后台")
        settingsGroup(content).apply {
            val pm = getSystemService(android.os.PowerManager::class.java)
            val ignored = runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
            settingsRow(
                this, "本应用的电池优化",
                subtitle = if (ignored) "已在白名单，Doze 时不会被掐掉；点一下可取消" else "未加白名单，深度休眠时可能收不到监控通知",
                value = if (ignored) "已忽略" else "未设置",
                arrow = true
            ) {
                if (ignored) AlertDialog.Builder(this@MainActivity)
                    .setTitle("本应用的电池优化")
                    .setMessage("取消忽略后系统会在深度休眠时优先掐掉本应用，监控可能中断。")
                    .setPositiveButton("取消忽略") { _, _ ->
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { Hygiene.unwhitelist(packageName) }
                            toast(if (ok) "已移出电池白名单" else "失败，检查 root / Shizuku")
                            settingsDlg?.dismiss()
                            showSettings()
                        }
                    }
                    .setNegativeButton("保持", null)
                    .styledShow()
                else requestIgnoreBattery()
            }
            settingsDivider(this)
            val fcmCount = runCatching { Hygiene.scan(this@MainActivity).size }.getOrDefault(0)
            settingsRow(
                this, "FCM 应用",
                subtitle = "支持 FCM 的应用，可一键加白名单 / 设为活跃",
                value = "$fcmCount 个", arrow = true
            ) { showApps() }
            settingsDivider(this)
            settingsSwitchRow(
                this, "自动维持电池白名单",
                subtitle = "守护程序每轮按清单复检，被三星降级就再改回来；关掉后只留一次性优化",
                checked = prefs.getBoolean(MonitorService.KEY_APPS_KEEP, true),
                default = true
            ) { on ->
                prefs.edit().putBoolean(MonitorService.KEY_APPS_KEEP, on).apply()
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        if (on) Keeper.syncApps(Hygiene.scan(this@MainActivity).map { it.pkg })
                        else Keeper.clearApps()
                    }
                    android.widget.Toast.makeText(
                        this@MainActivity,
                        if (ok) (if (on) "已开启自动维持" else "已关闭自动维持")
                        else "写入失败，检查 root / Shizuku",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
            settingsDivider(this)
            val fix = Hygiene.fcmfixInstalled(this@MainActivity)
            settingsRow(
                this, "fcmfix 模块",
                subtitle = if (fix) "已安装：LSPosed 模块，放行发给已停止应用的 FCM 广播"
                else "未安装：系统仍会丢弃发给已停止应用的 FCM 广播",
                value = if (fix) "已安装" else "未安装", arrow = true
            ) {
                if (fix) runCatching {
                    startActivity(packageManager.getLaunchIntentForPackage(Hygiene.FCMFIX_PKG))
                } else android.widget.Toast.makeText(
                    this@MainActivity, "可从 GitHub kooritea/fcmfix 获取", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }

        if (prefs.getBoolean(MonitorService.KEY_SHOW_BUILD, false)) {
            val code = runCatching {
                packageManager.getPackageInfo(packageName, 0).let {
                    if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
                }
            }.getOrDefault(0L)
            settingsHeader(content, "信息")
            settingsGroup(content).apply {
                settingsRow(this, "包名", value = packageName)
                settingsDivider(this)
                settingsRow(this, "版本", value = "$appVer（$code）")
                settingsDivider(this)
                settingsRow(this, "守护进程", value = daemonVer)
                settingsDivider(this)
                settingsRow(
                    this, "设备",
                    value = "${Build.MANUFACTURER} ${Build.MODEL}"
                )
                settingsDivider(this)
                settingsRow(
                    this, "系统",
                    value = "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）"
                )
                settingsDivider(this)
                settingsRow(
                    this, "提权通道",
                    subtitle = if (Priv.effectiveRoot()) "当前通道具备 root 能力" else "当前通道为 shell 身份",
                    value = Priv.resolve().label
                )
            }
        }

        settingsHeader(content, "关于")
        settingsGroup(content).apply {
            settingsRow(
                this, "关于 FCM 监控",
                subtitle = "项目说明、致谢与开发者",
                value = "版本 $appVer", arrow = true
            ) { showAboutSheet() }
            settingsDivider(this)
            settingsRow(
                this, "恢复默认设置",
                subtitle = "主题跟随系统、自动启动开、自动维持开、提权自动、隐藏版本信息",
                value = "重置", arrow = true
            ) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("恢复默认设置")
                    .setMessage("会把上面所有选项改回默认值，不会卸载或停止守护进程。")
                    .setPositiveButton("恢复") { _, _ ->
                        prefs.edit()
                            .putString(MonitorService.KEY_THEME, MonitorService.THEME_SYSTEM)
                            .putBoolean(MonitorService.KEY_AUTOSTART, true)
                            .putBoolean(MonitorService.KEY_APPS_KEEP, true)
                            .putBoolean(MonitorService.KEY_SHOW_BUILD, false)
                            .putString(MonitorService.KEY_PRIV, MonitorService.PRIV_AUTO)
                            .apply()
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                Keeper.syncApps(Hygiene.scan(this@MainActivity).map { it.pkg })
                            }
                            settingsDlg?.dismiss()
                            recreate()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .styledShow()
            }
        }

        settingsDlg = AlertDialog.Builder(this).setTitle("设置")
            .setView(ScrollView(this).apply {
                isFillViewport = true
                addView(content)
            })
            .setPositiveButton("完成", null)
            .styledShow()
    }

    /** 设置 › 关于：子级页面，内容与原「关于」弹窗一致 */
    private fun showAboutSheet() {
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(22), px(18), px(22), px(4))
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(packageManager.getApplicationIcon(applicationInfo))
            }, LinearLayout.LayoutParams(px(64), px(64)))
            addView(text(20f, pal.textPrimary, true).apply {
                text = "FCM 监控"; gravity = Gravity.CENTER
                setPadding(0, px(8), 0, 0)
            })
            addView(text(13f, pal.textSecondary).apply {
                text = "版本 $ver"; gravity = Gravity.CENTER
                setPadding(0, px(2), 0, 0)
            })
            addView(text(14f, pal.textPrimary).apply {
                setLineSpacing(px(3).toFloat(), 1f)
                setPadding(0, px(16), 0, 0)
                text = ABOUT
            })
            addView(text(12f, pal.textSecondary).apply {
                gravity = Gravity.START
                setTextIsSelectable(true)
                setLineSpacing(px(2).toFloat(), 1f)
                setPadding(0, px(16), 0, px(8))
                text = "项目开发：Sl11p <renzhengfei@msn.com>\n" +
                    "上游仓库：Laiqingde/fcm-keeper\n" +
                    "致谢：kooritea（fcmfix）、Rikka（Shizuku）、LSPosed / KernelSU / Magisk\n" +
                    "功能改动：XqFeng"
            })
        }
        AlertDialog.Builder(this).setTitle("关于")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("关闭", null).styledShow()
    }

    /** 首次打开的欢迎页：说清楚这个 App 现在能做什么，并把原作与依赖的功劳写明白。 */
    private fun showWelcome() {
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        fun block(title: String, body: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(14), 0, 0)
            addView(text(13f, pal.textPrimary, true).apply { text = title })
            addView(text(13f, pal.textSecondary).apply {
                text = body
                setLineSpacing(px(3).toFloat(), 1f)
                setPadding(0, px(6), 0, 0)
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22), px(18), px(22), px(24))
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(packageManager.getApplicationIcon(applicationInfo))
            }, LinearLayout.LayoutParams(px(56), px(56)))
            addView(text(20f, pal.textPrimary, true).apply {
                text = "欢迎使用 FCM 监控"; setPadding(0, px(10), 0, 0)
            })
            addView(text(12f, pal.textSecondary).apply {
                text = "版本 $ver"; setPadding(0, px(2), 0, 0)
            })
            addView(block(
                "它解决的问题",
                "国行 / 港版三星会在「没充电、访问不了 Google」时切断 Google Play 服务的联网，" +
                    "推送于是中断或积压；移动网络下的长连接还容易假在线。本应用内置一个守护程序，" +
                    "发现被拦截就放开，替 Google Play 服务发心跳，假在线就强制重连，必要时换一个能直连的推送服务器。"
            ))
            addView(block(
                "现在能做什么",
                "· 首页显示推送是否正常、延迟散点图、连接与拦截时间带，点图表进详细模式可缩放\n" +
                    "· 推送列表 100 条一页、可折叠分组；日志页按时间轴排列，可只看异常\n" +
                    "· 「应用」页列出所有支持 FCM 的应用：按用户/系统切换、按电池与通知状态筛选、搜索、一键优化，" +
                    "单个应用可强停、启动、加/移出白名单\n" +
                    "· 守护程序按清单自动维持电池白名单、活跃分组，并把被强停的应用恢复正常\n" +
                    "· root 与 Shizuku 双通道，优先 root；设置里可手动指定，失效时自动退回\n" +
                    "· 深色 / 浅色 / 跟随系统，状态栏与底部导航都会自己适配"
            ))
            addView(block(
                "致谢",
                "原作：Sl11p（fcm-keeper，项目开发 <renzhengfei@msn.com>）\n" +
                    "上游仓库：Laiqingde/fcm-keeper\n" +
                    "kooritea：fcmfix，「放行发给已停止应用的 FCM 广播」的思路来自它\n" +
                    "Rikka：Shizuku，没有 root 时的执行通道\n" +
                    "LSPosed / KernelSU / Magisk：模块与 root 生态，也是测试环境\n" +
                    "本分支的界面与功能改动：XqFeng"
            ))
        }
        AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("开始使用") { _, _ ->
                prefs.edit().putBoolean(MonitorService.KEY_WELCOME, true).apply()
            }
            .setCancelable(false)
            .styledShow()
    }

    private fun runAction(label: String, block: () -> Keeper.Result) {
        detail.text = "$label…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { block() }
            if (r.code != 0) AlertDialog.Builder(this@MainActivity).setTitle("$label 失败")
                .setMessage(r.out.ifEmpty { "退出码 ${r.code}" }).setPositiveButton("好", null).styledShow()
            delay(1500)
            val (s, err) = withContext(Dispatchers.IO) { Keeper.snapshot() }
            render(s, err)
        }
    }

    private fun onToggle() {
        if (daemonRunning) {
            prefs.edit().putBoolean(MonitorService.KEY_USER_STOPPED, true).apply()
            runAction("停止") { Keeper.stop() }
        } else {
            prefs.edit().putBoolean(MonitorService.KEY_USER_STOPPED, false).apply()
            runAction("启动") { Keeper.start(this@MainActivity) }
        }
    }

    private fun onCheckNow() = runAction("立即检查") { Keeper.checkNow() }

    companion object {
        private const val PUSH_LIMIT = 800
        private const val GROUP_SIZE = 20
        private const val PAGE_GROUPS = 5

        private const val ABOUT = "让三星手机在不开代理的情况下也能及时收到 Google 推送（FCM）。\n\n" +
            "三星国行系统在「没充电且访问不了 Google」时会切断 Google Play 服务的联网，" +
            "推送因此中断或积压。本应用内置一个守护程序：每 3 分钟检查一次（港版 5 分钟），" +
            "发现被拦截就放开；替 Google Play 服务发心跳，连接假在线时强制重连；" +
            "必要时自动换一个能直连的推送服务器地址。\n\n" +
            "应用本身负责显示状态和图表、启动或停止守护程序；取得 root 或 Shizuku 授权后会自动拉起守护程序。" +
            "应用被杀后台不影响保活。重启手机后需要重新取得 root。\n\n" +
            "提权方式：默认自动（root 优先），也可以在设置里固定用 root 或 Shizuku；选定的方式不可用时会自动退回。" +
            "只有 Shizuku 时能照常监控与重连，改防火墙 / hosts 仍需 root。\n\n" +
            "港版适配：港版固件的 FCM 心跳间隔更长，守护程序自动把检测周期放宽到 5 分钟、" +
            "存活窗口放宽到 3 分钟，并把等 Ack 的时间延长到 25 秒，避免正常的空闲心跳被误判成假在线而反复重连。\n\n" +
            "应用管理：扫描所有支持 FCM 的应用，可按 用户 / 系统 切换、按 电池未优化 / 后台非活跃 / 通知关闭 筛选，" +
            "支持搜索、一键优化，以及强停、启动、加/移出白名单等单个操作；守护程序按清单自动维持电池白名单、" +
            "活跃分组与被强停的 stopped 标志。\n\n" +
            "致谢：Sl11p（原作 fcm-keeper）、Laiqingde（上游仓库）、kooritea（fcmfix，放行已停止应用广播的思路）、" +
            "Rikka（Shizuku）、LSPosed / KernelSU / Magisk。"
    }
}
