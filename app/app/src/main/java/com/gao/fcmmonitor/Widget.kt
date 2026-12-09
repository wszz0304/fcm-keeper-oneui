package com.gao.fcmmonitor

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 桌面小组件：两种尺寸共用一套取数与配色逻辑。
 *
 * - 2×2（[WidgetSmallProvider]）：状态点 + 一句话状态 + 今日推送 + 更新时间；
 * - 4×2（[WidgetWideProvider]）：再加今日断线 / 放开拦截两列数字。
 *
 * 刷新有三个来源，取最新的一次：
 * 1. App 在前台轮询、或常驻服务每分钟巡检到新状态时直接推过来（[push]），最快；
 * 2. 点 ↻ / 亮屏 / 解锁 / 系统要求更新时异步取一次快照（[refresh]）；
 * 3. App 没运行时靠 AlarmManager 每 5 分钟兜底（[schedule]）。
 *
 * 外观三件事：背景（自动 / 全透明 / 白色玻璃）、玻璃透明度、文字颜色。
 * 「自动」读壁纸主色判断桌面深浅：浅壁纸垫一层白玻璃 + 深色字，深壁纸只留文字 + 浅色字。
 */
object Widget {
    const val ACTION_REFRESH = "com.gao.fcmmonitor.WIDGET_REFRESH"
    const val ACTION_TICK = "com.gao.fcmmonitor.WIDGET_TICK"

    /** 背景：auto（按壁纸自动）/ none（全透明）/ glass（白色玻璃）。 */
    const val KEY_BG = "widget_bg"
    const val BG_AUTO = "auto"
    const val BG_NONE = "none"
    const val BG_GLASS = "glass"

    /** 玻璃透明度：auto（60%）/ 20 / 40 / 60 / 80 / 100，单位百分比。 */
    const val KEY_ALPHA = "widget_alpha"
    const val ALPHA_AUTO = "auto"

    /** 文字颜色：auto（按背景深浅自动）/ white（浅色字）/ black（深色字）。 */
    const val KEY_TEXT = "widget_text"
    const val TEXT_AUTO = "auto"
    const val TEXT_WHITE = "white"
    const val TEXT_BLACK = "black"

        /** 内容密度：true＝详细版（巡检/心跳、最近推送、超时、上次断线都显示），false＝简洁版。 */
    const val KEY_DENSE = "widget_dense"

    private const val TICK_MS = 5 * 60 * 1000L

    /** 底图长边上限（像素）：RemoteViews 里 bitmap 太大容易超 binder 限制。 */
    private const val MAX_SIDE = 420f
    private const val KEY_SNAP = "widget_last_snap"
    private const val SAMSUNG_WALL_COLORS = "/data/system/users/0/wallpaper_colors_info/home_phone.xml"

    private val busy = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 壁纸深浅缓存：读一次要过系统服务，不必每分钟都读。 */
    @Volatile private var wallLight: Boolean? = null
    @Volatile private var wallAt = 0L

    /** 尺寸 → 布局。加新尺寸：这里加一行，再补一份 layout / widget_info / Provider。 */
    private val LAYOUTS: List<Pair<Class<out AppWidgetProvider>, Int>> = listOf(
        WidgetWideProvider::class.java to R.layout.widget_wide,
        WidgetSmallProvider::class.java to R.layout.widget_small
    )

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)

    fun ids(ctx: Context, cls: Class<*>): IntArray =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, cls))

    /** 桌面上有没有本应用的组件（任意尺寸）。 */
    fun hasAny(ctx: Context): Boolean = LAYOUTS.any { ids(ctx, it.first).isNotEmpty() }

    /** 用已经解析好的状态直接画一次，不碰 su。 */
    fun push(ctx: Context, st: UiState) {
        if (!hasAny(ctx)) return
        if (st.raw != null) prefs(ctx).edit().putString(KEY_SNAP, st.raw.toString()).apply()
        render(ctx, st, System.currentTimeMillis(), failed = false)
    }

    /** 异步取一次快照再画；手动刷新、系统更新、亮屏解锁、定时兜底都走这里。 */
    fun refresh(ctx: Context) {
        if (!hasAny(ctx)) return
        if (!busy.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        scope.launch {
            try {
                val (s, err) = Keeper.snapshot()
                val p = prefs(app)
                val fallback = p.getString(KEY_SNAP, null)
                val st = when {
                    s != null -> {
                        p.edit().putString(KEY_SNAP, s.toString()).apply()
                        parseState(s, "")
                    }
                    // 取不到就沿用上一次的数字，只把页脚标成读取失败，别让桌面忽然全变 0
                    fallback != null -> parseState(runCatching { JSONObject(fallback) }.getOrNull(), err)
                    else -> parseState(null, err)
                }
                render(app, st, System.currentTimeMillis(), failed = s == null)
            } finally {
                busy.set(false)
            }
        }
    }

    /** 外观改动后立刻重画（设置里改背景 / 透明度 / 字色时用），不重新取快照。 */
    fun repaint(ctx: Context) {
        if (!hasAny(ctx)) return
        wallLight = null
        val raw = prefs(ctx).getString(KEY_SNAP, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        render(ctx, parseState(raw, ""), System.currentTimeMillis(), failed = false)
    }

    // ---- 外观 ----

    /** 解析后的外观：glassAlpha=0 表示全透明，lightText 决定字用浅色还是深色。 */
    private data class Look(val glassAlpha: Int, val lightText: Boolean)

    /**
     * 壁纸（桌面那块）是深还是浅。三级来源，越靠前越准：
     *
     * 1. 三星自己算好的壁纸区域配色 `/data/system/users/0/wallpaper_colors_info/home_phone.xml`，
     *    里面按区域给了平均色和启动器选的字体颜色，正好对应桌面这一块；读它要 root，几十字节，很快；
     * 2. 原生 WallpaperColors：不少 ROM 不给第三方读，取不到就是 null；
     * 3. 都拿不到就返回 null，交给调用方按系统深浅色走。
     */
    private fun wallpaperLight(ctx: Context): Boolean? {
        val now = SystemClock.elapsedRealtime()
        wallLight?.let { if (now - wallAt < 30 * 60 * 1000L) return it }
        val light = samsungWallpaperLight() ?: nativeWallpaperLight(ctx) ?: return null
        wallLight = light
        wallAt = now
        return light
    }

    /** 三星的壁纸配色文件：取面积最大的那块区域的平均色当整张壁纸的深浅。 */
    private fun samsungWallpaperLight(): Boolean? {
        if (!Priv.effectiveRoot()) return null
        val r = runCatching {
            Priv.exec("cat $SAMSUNG_WALL_COLORS 2>/dev/null", 6)
        }.getOrNull() ?: return null
        if (r.code != 0 || !r.text.contains("<Rect>")) return null
        val blocks = Regex("<Rect>([\\s\\S]*?)</Rect>\\s*<Legibility>([\\s\\S]*?)</Legibility>")
            .findAll(r.text)
        var bestLum = -1f
        var bestArea = 0
        var bestArgb: Int? = null
        var bestFont: Int? = null
        for (m in blocks) {
            val rect = m.groupValues[1]
            val leg = m.groupValues[2]
            val area = ((intOf(rect, "Right") - intOf(rect, "Left")) *
                (intOf(rect, "Bottom") - intOf(rect, "Top"))).coerceAtLeast(0)
            val avg = intOf(leg, "avgHSV")
            if (area <= 0 || avg == 0) continue
            if (area > bestArea) {
                bestArea = area
                bestArgb = avg
                bestLum = luminance(avg)
                bestFont = intOf(leg, "FontColorRgb")
            }
        }
        val argb = bestArgb ?: return null
        // 亮度够亮 / 够暗就按亮度定；中间灰区参考启动器自己挑的字体颜色（它挑浅色字＝认为是深壁纸）
        val fontLight = bestFont?.let { Color.red(it) + Color.green(it) + Color.blue(it) > 384 } ?: false
        val light = when {
            bestLum > 0.6f -> true
            bestLum < 0.4f -> false
            else -> !fontLight
        }
        android.util.Log.i(
            "fcmwidget",
            "三星壁纸：区域 ${bestArea}px² avgHSV=${Integer.toHexString(argb)} 亮度=${"%.2f".format(bestLum)} 启动器浅字=$fontLight → 浅壁纸=$light"
        )
        return light
    }

    private fun intOf(xml: String, tag: String): Int =
        Regex("<$tag>(-?\\d+)</$tag>").find(xml)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun luminance(argb: Int): Float =
        0.299f * Color.red(argb) / 255f + 0.587f * Color.green(argb) / 255f +
            0.114f * Color.blue(argb) / 255f

    private fun nativeWallpaperLight(ctx: Context): Boolean? {
        val res = runCatching {
            WallpaperManager.getInstance(ctx)
                .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?.primaryColor?.toArgb()
        }
        val argb = res.getOrNull() ?: run {
            android.util.Log.i("fcmwidget", "原生壁纸配色不可用：${res.exceptionOrNull()}")
            return null
        }
        return luminance(argb) > 0.55f
    }

    private fun systemDark(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun resolveLook(ctx: Context, p: android.content.SharedPreferences): Look {
        val bg = p.getString(KEY_BG, BG_AUTO) ?: BG_AUTO
        val alphaPref = p.getString(KEY_ALPHA, ALPHA_AUTO) ?: ALPHA_AUTO
        val textMode = p.getString(KEY_TEXT, TEXT_AUTO) ?: TEXT_AUTO

        // 桌面偏亮就垫白玻璃配深色字；偏暗就只留文字配浅色字；读不到壁纸跟系统深浅色
        val bright = wallpaperLight(ctx) ?: !systemDark(ctx)

        val alpha = when (bg) {
            BG_NONE -> 0
            BG_GLASS -> alphaPref.toIntOrNull() ?: 60
            // 自动：对着电池小组件量出来的底色调，约六成白 + 花色透出来，深色字压得住
            else -> 60
        }
        val lightText = when (textMode) {
            TEXT_WHITE -> true
            TEXT_BLACK -> false
            // 只要垫了白玻璃就用深色字（白底深字对比最稳）；全透明才看壁纸深浅
            else -> if (alpha >= 20) false else !bright
        }
        return Look(alpha, lightText)
    }

    /** 给设置页显示一行「自动」到底选了什么，省得猜。 */
    fun autoSummary(ctx: Context): String {
        val bright = wallpaperLight(ctx)
        val look = resolveLook(ctx, prefs(ctx))
        val src = when (bright) {
            true -> "壁纸偏亮"
            false -> "壁纸偏暗"
            null -> if (systemDark(ctx)) "读不到壁纸 · 系统深色" else "读不到壁纸 · 系统浅色"
        }
        val bg = if (look.glassAlpha == 0) "全透明" else "白玻璃 ${look.glassAlpha}%"
        return "$src → $bg · ${if (look.lightText) "浅色字" else "深色字"}"
    }

    /**
     * 现画小组件底图：铺满整块的淡玻璃，不带圆角、不带阴影。
     *
     * 圆角交给 OneUI 桌面统一裁剪（和电池、天气小组件一致），自己做圆角反而被裁掉一半；
     * 长边压到 [MAX_SIDE] 像素以内，避免 RemoteViews 的 bitmap 传输上限。
     */
    private fun bgBitmap(
        ctx: Context, wDp: Int, hDp: Int, look: Look
    ): Bitmap {
        val d = ctx.resources.displayMetrics.density
        var w = if (wDp > 0) wDp * d else 0f
        var h = if (hDp > 0) hDp * d else 0f
        if (w < 40f || h < 40f) {
            // 拿不到尺寸时按 2×2 / 4×2 的典型值兜底
            w = 160f * d
            h = 160f * d
        }
        val k = (MAX_SIDE / maxOf(w, h)).coerceAtMost(1f)
        w *= k
        h *= k

        val bmp = Bitmap.createBitmap(
            w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888
        )
        val c = Canvas(bmp)
        if (look.glassAlpha <= 0) return bmp

        // 整块铺满、不带圆角：OneUI 桌面会给小组件统一加圆角裁剪，自己做反而被盖住
        val fill = Paint().apply {
            color = Color.argb(look.glassAlpha * 255 / 100, 255, 255, 255)
        }
        c.drawRect(0f, 0f, w, h, fill)
        return bmp

    }

    private fun render(ctx: Context, st: UiState, at: Long, failed: Boolean) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val look = resolveLook(ctx, prefs(ctx))
        for ((cls, layout) in LAYOUTS) {
            val ids = ids(ctx, cls)
            if (ids.isEmpty()) continue
            for (id in ids) {
                val o = runCatching { mgr.getAppWidgetOptions(id) }.getOrNull()
                val wDp = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
                val hDp = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0
                mgr.updateAppWidget(id, build(ctx, layout, st, at, failed, look, wDp, hDp))
            }
        }
    }

    private fun build(
        ctx: Context, layout: Int, st: UiState, at: Long, failed: Boolean, look: Look,
        wDp: Int = 0, hDp: Int = 0
    ): RemoteViews {
        val rv = RemoteViews(ctx.packageName, layout)
        val pal = Palette(ctx)
        rv.setInt(R.id.widget_root, "setBackgroundColor", Color.TRANSPARENT)
        rv.setImageViewBitmap(R.id.widget_bgimg, bgBitmap(ctx, wDp, hDp, look))

        val primary = if (look.lightText) 0xFFF7F6F3.toInt() else 0xFF0B0B0B.toInt()
        val secondary = if (look.lightText) 0xF0F7F6F3.toInt() else 0xFF3C3B39.toInt()

        val s = st.summary
        if (st.raw == null) {
            rv.setTextViewText(R.id.widget_title, "读取中")
            rv.setTextViewText(R.id.widget_detail, "正在读取 FCM 状态…")
        } else {
            rv.setTextViewText(R.id.widget_title, s.title)
            rv.setTextViewText(R.id.widget_detail, s.detail)
        }
        rv.setTextColor(R.id.widget_title, primary)
        rv.setTextColor(R.id.widget_detail, secondary)
        rv.setTextColor(R.id.widget_dot, pal.level(s.level))
        rv.setTextViewText(R.id.widget_n1, st.pushToday.toString())
        rv.setTextColor(R.id.widget_n1, primary)

        val hm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
        val dense = prefs(ctx).getBoolean(KEY_DENSE, true)
        // 两档都要显式给可见性：桌面刷新 RemoteViews 时是「在原视图上重放动作」而不是重新 inflate，
        // 只在简洁版设 GONE 的话，切回详细版这些行会一直保持 GONE，看起来像没切换。
        val infoVis = if (dense) android.view.View.VISIBLE else android.view.View.GONE
        rv.setViewVisibility(R.id.widget_info, infoVis)
        rv.setViewVisibility(R.id.widget_info2, infoVis)
        rv.setViewVisibility(R.id.widget_divider, infoVis)
        if (layout == R.layout.widget_small) {
            // 详细版：数字靠左、内容在下方；简洁版：数字组居中（上下各留一段空白）
            val v = android.view.View.VISIBLE
            val g = android.view.View.GONE
            rv.setViewVisibility(R.id.widget_gapA, if (dense) v else g)
            rv.setViewVisibility(R.id.widget_gapB, v)
            rv.setViewVisibility(R.id.widget_gapC, if (dense) g else v)
            val grav = if (dense) android.view.Gravity.START else android.view.Gravity.CENTER_HORIZONTAL
            rv.setInt(R.id.widget_numrow, "setGravity", grav)
            rv.setInt(R.id.widget_n1, "setGravity", if (dense) android.view.Gravity.START else android.view.Gravity.CENTER)
            rv.setInt(R.id.widget_mini, "setGravity", if (dense) android.view.Gravity.END else android.view.Gravity.CENTER)
            // 简洁版：更新时间挪到刷新按钮左边，底部那行收起，主数字放大
            rv.setViewVisibility(R.id.widget_headtime, if (dense) g else v)
            rv.setViewVisibility(R.id.widget_foot, if (dense) v else g)
            // 「断线 / 放开」只在简洁版作为居中副行；详细版上方信息区已经有巡检、最近推送，
            // 再把这行贴在大数字底下会像数字的附注，看着串味，所以详细版收起。
            rv.setViewVisibility(R.id.widget_mini, if (dense) g else v)
            rv.setTextColor(R.id.widget_headtime, secondary)
            if (!dense) {
                rv.setTextViewText(R.id.widget_headtime, if (failed) "读取失败" else hm)
                rv.setTextViewTextSize(
                    R.id.widget_n1, android.util.TypedValue.COMPLEX_UNIT_SP,
                    if (failed) 32f else 32f
                )
                rv.setTextViewTextSize(
                    R.id.widget_n1cap, android.util.TypedValue.COMPLEX_UNIT_SP, 12f
                )
            } else {
                rv.setTextViewTextSize(
                    R.id.widget_n1, android.util.TypedValue.COMPLEX_UNIT_SP, 26f
                )
                rv.setTextViewTextSize(
                    R.id.widget_n1cap, android.util.TypedValue.COMPLEX_UNIT_SP, 11f
                )
            }
        }
        val info = infoLine(st, layout == R.layout.widget_wide)
        rv.setTextViewText(R.id.widget_info, info)
        rv.setTextColor(R.id.widget_info, secondary)
        val ago = st.closes.lastOrNull()?.let { agoText((at / 1000) - it) } ?: "—"
        val hms = SimpleDateFormat("HH:mm", Locale.getDefault())
        val lastPush = st.pushes.lastOrNull()?.t?.let { hms.format(Date(it * 1000)) } ?: "—"
        val info2 = buildString {
            append("最近推送 ").append(lastPush)
            append(" · 今日超时 ").append(
                st.pushes.count { it.t >= st.today && (it.delay > 60 || it.dropped) }
            ).append(" 条")
            if (layout == R.layout.widget_wide) {
                val ub = st.unblocks.lastOrNull()?.let { hms.format(Date(it * 1000)) }
                append(" · 上次放开 ").append(ub ?: "—")
            }
        }
        rv.setTextViewText(R.id.widget_info2, info2)
        rv.setTextColor(R.id.widget_info2, secondary)
        rv.setInt(
            R.id.widget_divider, "setBackgroundColor",
            if (look.lightText) 0x40FFFFFF else 0x22000000
        )
        if (layout == R.layout.widget_wide) {
            rv.setTextViewText(R.id.widget_mode, st.mode.label)
            rv.setTextViewText(R.id.widget_n2, st.closeToday.toString())
            rv.setTextViewText(R.id.widget_n3, st.unblockToday.toString())
            rv.setTextColor(R.id.widget_mode, secondary)
            rv.setTextColor(R.id.widget_n2, primary)
            rv.setTextColor(R.id.widget_n3, primary)
            rv.setTextColor(R.id.widget_refresh, secondary)
            // 简洁版把三列数字放大到和 2×2 简洁版同档（32sp / 12sp），详细版维持 21/11
            val numSp = if (dense) 21f else 32f
            val capSp = if (dense) 11f else 12f
            intArrayOf(R.id.widget_n1, R.id.widget_n2, R.id.widget_n3).forEach {
                rv.setTextViewTextSize(it, android.util.TypedValue.COMPLEX_UNIT_SP, numSp)
            }
            intArrayOf(R.id.widget_n1cap, R.id.widget_n2cap, R.id.widget_n3cap).forEach {
                rv.setTextViewTextSize(it, android.util.TypedValue.COMPLEX_UNIT_SP, capSp)
            }
            rv.setTextViewText(
                R.id.widget_foot,
                (if (failed) "读取失败 · $hm" else "$hm 更新") +
                    (if (dense) " · 上次断线 $ago" else "") + " · 点按查看"
            )
            rv.setTextColor(R.id.widget_foot, secondary)
        } else {
            rv.setTextViewText(R.id.widget_mini, "断线 ${st.closeToday} · 放开 ${st.unblockToday}")
            rv.setTextColor(R.id.widget_mini, secondary)
            rv.setTextColor(R.id.widget_refresh, secondary)
            rv.setTextViewText(
                R.id.widget_foot,
                (if (failed) "读取失败 · $hm" else "$hm 更新") +
                    (if (dense) " · 上次断线 $ago" else "")
            )
            rv.setTextColor(R.id.widget_foot, secondary)
        }

        rv.setOnClickPendingIntent(R.id.widget_root, openApp(ctx))
        rv.setOnClickPendingIntent(R.id.widget_bgimg, openApp(ctx))
        rv.setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(ctx))
        return rv
    }

    /** 小组件中间那行：巡检周期、心跳、轮数、应用数，自适应开着时再点一句当前档位。 */
    private fun infoLine(st: UiState, full: Boolean): String {
        val s = st.status ?: JSONObject()
        val ivl = s.optInt("interval_s")
        val ivlTxt = when {
            ivl <= 0 -> "—"
            ivl % 60 == 0 -> "${ivl / 60} 分"
            else -> "$ivl 秒"
        }
        val sb = StringBuilder()
        sb.append("巡检 ").append(ivlTxt)
        if (full) {
            sb.append("/轮 · 心跳 ").append(s.optInt("heartbeats")).append(" 次")
            sb.append(" · 检查 ").append(s.optInt("checks")).append(" 轮")
            val apps = s.optInt("apps_tracked")
            if (apps > 0) sb.append(" · 应用 ").append(apps).append(" 个")
        }
        if (s.optBoolean("adaptive")) {
            sb.append(if (s.optBoolean("rescue")) " · 保活中" else " · 自适应空闲")
        } else if (!full) {
            sb.append(" · 心跳 ").append(s.optInt("heartbeats")).append(" 次")
        }
        return sb.toString()
    }

    /** 「上次断线」用的是简洁说法：刚刚 / N 分钟前 / N 小时前 / N 天前。 */
    private fun agoText(sec: Long): String = when {
        sec < 60 -> "刚刚"
        sec < 3600 -> "${sec / 60} 分钟前"
        sec < 86400 -> "${sec / 3600} 小时前"
        else -> "${sec / 86400} 天前"
    }

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun refreshIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 1,
        Intent(ctx, WidgetWideProvider::class.java).setAction(ACTION_REFRESH),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** 每 5 分钟兜底刷一次（不精确闹钟，不需要额外权限）。 */
    fun schedule(ctx: Context, on: Boolean) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            ctx, 2,
            Intent(ctx, WidgetWideProvider::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        if (!on) {
            am.cancel(pi)
            return
        }
        am.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + TICK_MS,
            TICK_MS,
            pi
        )
    }
}

/**
 * 小组件广播入口的公共部分：系统更新、改尺寸、点 ↻、定时兜底、解锁亮屏都走 [Widget.refresh]。
 * 两种尺寸只差布局，取数与刷新完全一样，所以共用这一份。
 */
abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        Widget.refresh(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle
    ) {
        Widget.refresh(context)
    }

    override fun onEnabled(context: Context) {
        Widget.schedule(context, true)
    }

    override fun onDisabled(context: Context) {
        // 两种尺寸共用一条兜底闹钟，桌面上还有别的组件就别停
        if (!Widget.hasAny(context)) Widget.schedule(context, false)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            Widget.ACTION_REFRESH, Widget.ACTION_TICK,
            Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON ->
                if (Widget.hasAny(context)) Widget.refresh(context)
        }
    }

    companion object {
        /** 一键把指定尺寸钉到桌面（API 26+）；启动器不支持时返回 false，交给手动添加。 */
        fun requestPin(ctx: Context, cls: Class<out AppWidgetProvider>): Boolean {
            val mgr = AppWidgetManager.getInstance(ctx)
            if (!mgr.isRequestPinAppWidgetSupported) return false
            return mgr.requestPinAppWidget(ComponentName(ctx, cls), null, null)
        }
    }
}

/** 4×2 宽版：状态 + 今日推送 / 断线 / 放开拦截。 */
class WidgetWideProvider : BaseWidget()

/** 2×2 紧凑版：状态 + 今日推送。 */
class WidgetSmallProvider : BaseWidget()