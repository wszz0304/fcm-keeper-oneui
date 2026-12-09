package com.gao.fcmmonitor

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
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
        text = label
        gravity = Gravity.CENTER
        background = rounded(bg, 20)
        setPadding(px(18), px(9), px(18), px(9))
        setOnClickListener { onClick() }
    }

    /** 文字链统一做成按钮样式：淡色圆角底 + 同色描边，比纯蓝字更像可点 */
    private fun linkChip(label: String, color: Int = 0, size: Float = 13f) = text(size, if (color == 0) pal.series else color, true).apply {
        val c = if (color == 0) pal.series else color
        text = label
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding(px(11), px(5), px(11), px(5))
        background = GradientDrawable().apply {
            cornerRadius = px(15).toFloat()
            setColor((c and 0x00FFFFFF) or (0x22 shl 24))
            setStroke(px(1), (c and 0x00FFFFFF) or (0x55 shl 24))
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
            "详情" to ::showDetails, "日志" to ::showLog, "设置" to ::showSettings
        )) nav.addView(text(14f, pal.textPrimary, true).apply {
            text = label; gravity = Gravity.CENTER
            setPadding(0, px(11), 0, px(11))
            setOnClickListener { fn() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        shell.addView(nav, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = px(14); rightMargin = px(14); bottomMargin = px(16)
        })
        setContentView(shell)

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
        tilePush.text = pushes.count { it.t >= today }.toString()
        tileClose.text = closes.count { it >= today }.toString()
        tileUnblock.text = unblocks.count { it >= today }.toString()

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

    /** 最近推送：最近 1000 条，每 20 条一组、每页 5 组，点组头展开（同时只展开一组）。 */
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
            addView(linkChip("重置").apply {
                setOnClickListener { big.resetZoom(); tip.text = tipDefault }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
            addView(linkChip("关闭").apply {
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

    private fun showDetails() {
        showNav()
        val s = last ?: return
        val now = s.optLong("time")
        val g = s.optJSONObject("gcm") ?: JSONObject()
        val sam = s.optJSONObject("samsung") ?: JSONObject()
        val st = s.optJSONObject("status")
        val body = buildString {
            append("【连接】\n")
            if (g.optBoolean("connected")) {
                append("${g.optString("host")}:${g.optInt("port")}\nIP ${g.optString("ip")} · ${if (g.optBoolean("vpn")) "经代理" else "直连"}\n")
                append("网络 ${g.optString("network").removePrefix("GcmNetwork")}\n")
                if (g.optLong("connected_at") > 0) append("本次连接 ${dur(now - g.optLong("connected_at"))}\n")
            } else append("未连接 ${g.optString("error")}\n")
            if (g.optLong("last_server_rx") > 0) append("最近收到服务器数据 ${dur(now - g.optLong("last_server_rx"))}前\n")
            if (g.optString("last_close").isNotEmpty()) append("上次断开 ${g.optString("last_close")}\n")
            append("\n【三星拦截】\n")
            if (!sam.optBoolean("present")) append("本机没有该模块\n") else {
                append(if (sam.optBoolean("limit")) "三星判定：谷歌不可用，处于限制状态\n" else "三星判定：谷歌可用，未限制\n")
                append("三星记录的充电状态：${if (sam.optBoolean("charging")) "充电中" else "未充电"}（以三星收到的广播为准，可能与实际不同）\n")
                append("GMS 联网：${if (sam.optBoolean("gms_can_connect")) "正常" else "被拦截"}\n")
                append("端口放行规则 ${s.optInt("fw_rules")}/6\n")
            }
            append("\n【守护进程】\n")
            append(if (s.optBoolean("daemon_running")) "运行中 · 进程 ${s.optInt("daemon_pid")}\n" else "未运行\n")
            if (s.optBoolean("disabled")) append("检查已暂停（存在 disable 文件）\n")
            if (st != null) {
                append("版本 ${st.optString("version")} · 已检查 ${st.optInt("checks")} 轮\n")
                append("主动心跳 ${st.optInt("heartbeats")} · 假在线 ${st.optInt("zombies")}\n")
                append("重连 ${st.optInt("reconnects")}（失败 ${st.optInt("reconnect_fail")}）· 补规则 ${st.optInt("firewall_fixes")}\n")
                append("累计放开三星拦截 ${st.optInt("samsung_unblocks")} 次\n")
                append("上次检查：${st.optString("last_check")}\n")
                append("熄屏唤醒定时器：${if (st.optBoolean("wakeable_timer")) "可用" else "不可用"}\n")
            }
        }
        AlertDialog.Builder(this).setTitle("详情").setView(dialogText(body.trim()))
            .setPositiveButton("关闭", null).styledShow()
    }

    private fun showLog() {
        showNav()
        scope.launch {
            val t = withContext(Dispatchers.IO) { Keeper.log() }
            AlertDialog.Builder(this@MainActivity).setTitle("事件日志")
                .setView(dialogText(t.lines().reversed().joinToString("\n").ifEmpty { "日志为空" }))
                .setPositiveButton("关闭", null).styledShow()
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
        }

        settingsHeader(content, "运行")
        settingsGroup(content).apply {
            settingsSwitchRow(
                this, "自动启动守护进程",
                subtitle = "取得 root 或 Shizuku 后自动拉起；主页点「停止」后本次开机内不再自动启动",
                checked = prefs.getBoolean(MonitorService.KEY_AUTOSTART, true)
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

        settingsHeader(content, "关于")
        settingsGroup(content).apply {
            settingsRow(
                this, "关于 FCM 监控",
                subtitle = "项目说明、致谢与开发者",
                value = "版本 $appVer", arrow = true
            ) { showAboutSheet() }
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
                text = "项目开发：Sl11p <renzhengfei@msn.com>\n功能改动：XqFeng"
            })
        }
        AlertDialog.Builder(this).setTitle("关于")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("关闭", null).styledShow()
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
        private const val PUSH_LIMIT = 1000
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
            "存活窗口放宽到 3 分钟，并把等 Ack 的时间延长到 25 秒，避免正常的空闲心跳被误判成假在线而反复重连。"
    }
}
