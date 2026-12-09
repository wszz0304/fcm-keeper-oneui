package com.gao.fcmmonitor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private val HM = SimpleDateFormat("HH:mm", Locale.getDefault())
fun hm(t: Long): String = HM.format(Date(t * 1000))

data class PushPt(val t: Long, val pkg: String, val delay: Double, val dropped: Boolean)
data class Sample(val t: Long, val connected: Boolean, val vpn: Boolean, val limit: Boolean, val gmsOk: Boolean)

/** 两个图共用的时间轴：横轴固定为 [from, to]，详细页缩放时用 [vFrom, vTo] 画局部。 */
abstract class TimeChart(ctx: Context, protected val pal: Palette) : View(ctx) {
    protected val dp = resources.displayMetrics.density
    var onPick: ((String?) -> Unit)? = null

    var from = 0L
        set(v) { field = v; onRangeChanged() }
    var to = 0L
        set(v) { field = v; onRangeChanged() }

    /** 当前实际显示的时间窗口，默认等于 [from, to]；缩放后不同 */
    protected var vFrom = 0L
    protected var vTo = 0L

    protected open fun onRangeChanged() {
        vFrom = from
        vTo = to
        invalidate()
    }

    protected val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.textSecondary; textSize = 11 * dp
    }
    protected val gridPaint = Paint().apply { color = pal.grid; strokeWidth = 1 * dp }

    protected val padL get() = 34 * dp
    protected val padR get() = 8 * dp

    protected fun x(t: Long): Float {
        val span = max(1L, vTo - vFrom)
        return padL + (width - padL - padR) * ((t - vFrom).toFloat() / span)
    }

    protected fun tAt(px: Float): Long {
        val span = max(1L, vTo - vFrom)
        return vFrom + (((px - padL) / (width - padL - padR)) * span).toLong()
    }

    protected fun drawTimeAxis(c: Canvas, y: Float) {
        // 刻度间隔按当前窗口自动选：整段 24 小时取 6 小时，放大后逐级缩到 1 分钟
        val span = max(1L, vTo - vFrom)
        val steps = longArrayOf(60, 300, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400)
        val step = steps.firstOrNull { span / it <= 5 } ?: (span / 5).coerceAtLeast(60)
        val tz = java.util.TimeZone.getDefault().getOffset(vTo * 1000) / 1000
        var t = ((vFrom + tz) / step + 1) * step - tz
        axisText.textAlign = Paint.Align.CENTER
        // 窗口右端就是「现在」时，最右一个刻度会和「现在」叠字，提前让出它的宽度
        val nowMode = vTo >= to - 60
        val nowW = if (nowMode) axisText.measureText("现在") else 0f
        val labelLimit = if (nowMode) width - padR - nowW - 8 * dp else width - padR - 12 * dp
        var lastPx = -1e9f
        var lastLabel = -1e9f
        while (t < vTo) {
            val px = x(t)
            val textW = axisText.measureText(hm(t))
            if (px - lastPx >= 46 * dp && px + textW / 2 <= labelLimit) {
                c.drawLine(px, y, px, y + 3 * dp, gridPaint)
                c.drawText(hm(t), px, y + 15 * dp, axisText)
                lastPx = px
                lastLabel = px
            }
            t += step
        }
        if (lastLabel > -1e8f) lastPx = lastLabel
        if (nowMode) {
            axisText.textAlign = Paint.Align.RIGHT
            c.drawText("现在", width - padR, y + 15 * dp, axisText)
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    // 竖向滑动交给外层 ScrollView 滚动页面；点按或横向拖动才由图表处理
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(e.x - downX); val dy = abs(e.y - downY)
                if (!dragging && dx > 8 * dp && dx > dy) {
                    dragging = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) onPick?.invoke(describe(e.x, e.y))
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && abs(e.x - downX) < 8 * dp && abs(e.y - downY) < 8 * dp) {
                    onPick?.invoke(describe(e.x, e.y))
                }
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    abstract fun describe(px: Float, py: Float): String?
}

/**
 * 推送延迟散点图：纵轴开方刻度（让 0~5 秒和几分钟都看得清），超过 60 秒的点用警示红。
 * 纵轴 1 分钟以内给秒级刻度并保留小数（精确），1 分钟以上只给整分钟；挤在一起的刻度直接不画。
 */
class DelayChart(ctx: Context, pal: Palette, private val nameOf: (String) -> String) : TimeChart(ctx, pal) {
    var points: List<PushPt> = emptyList()
        set(v) {
            field = v
            if (!zoomed) yTop = fullTop()
            invalidate()
        }
    private var picked: PushPt? = null

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dp }
    private val threshold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.textSecondary; strokeWidth = 1 * dp; style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4 * dp, 4 * dp), 0f)
    }

    private val top = 8f

    /** 详细模式把图放大时用；默认 150dp */
    var chartHeightDp = 150f

    /** 采样后实际画出的点数，供界面说明用 */
    var drawnCount = 0
        private set

    /** 详细页打开：双指缩放、单指平移、点按查看单条 */
    var zoomable = false
        set(v) {
            field = v
            resetZoom()
        }

    private var zoomed = false
    private var yBot = 0.0
    private var yTop = 60.0
    private var touchX = 0f
    private var touchY = 0f
    private var moved = false
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomAt(d.focusX, d.focusY, d.scaleFactor)
            return true
        }
    })

    fun resetZoom() {
        vFrom = from
        vTo = to
        yBot = 0.0
        yTop = fullTop()
        zoomed = false
        invalidate()
    }

    override fun onRangeChanged() {
        vFrom = from
        vTo = to
        if (!zoomed) {
            yBot = 0.0
            yTop = fullTop()
        }
        invalidate()
    }

    private fun fullTop() = max(60.0, points.maxOfOrNull { it.delay } ?: 0.0)
    private fun plotH() = max(1f, height - 24 * dp - top * dp)

    private fun y(d: Double): Float {
        val lo = sqrt(yBot)
        val hi = sqrt(max(yTop, yBot + 1e-6))
        val r = ((sqrt(d.coerceIn(yBot, yTop)) - lo) / (hi - lo)).toFloat()
        return top * dp + plotH() * (1 - r)
    }

    override fun onMeasure(w: Int, h: Int) {
        // chartHeightDp <= 0 表示不固定高度，交给外层布局（权重撑满中间区域）
        val measured = if (chartHeightDp <= 0f) MeasureSpec.getSize(h) else (chartHeightDp * dp).toInt()
        setMeasuredDimension(MeasureSpec.getSize(w), measured)
    }

    /**
     * 点数超过屏宽能分清的列数时按列抽样：每列只保留最差的一条（丢弃优先，其次延迟最大）。
     * 拖动定位仍然用原始 points，所以抽样只影响观感、不影响查看单条。
     */
    private fun drawPoints(): List<PushPt> {
        val span = width - padL - padR
        if (span <= 0) return points
        val cols = max(40, (span / (2 * dp)).toInt())
        if (points.size <= cols) return points
        val best = HashMap<Int, PushPt>(cols)
        for (p in points) {
            val k = (((x(p.t) - padL) / span) * cols).toInt().coerceIn(0, cols - 1)
            val cur = best[k]
            if (cur == null || rank(p) > rank(cur)) best[k] = p
        }
        return best.values.sortedBy { it.t }
    }

    private fun rank(p: PushPt) = if (p.dropped) Double.MAX_VALUE else p.delay

    /** 1 分钟以内给秒级刻度（带小数就是精确值），1 分钟以上只给整分钟；位置太挤的刻度直接丢掉 */
    private fun yTicks(): List<Double> {
        val cand = ArrayList<Double>()
        for (s in doubleArrayOf(0.0, 0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 20.0, 30.0, 45.0, 60.0)) {
            if (s >= yBot - 1e-9 && s <= yTop + 1e-9) cand += s
        }
        if (yTop > 60) {
            for (m in doubleArrayOf(2.0, 3.0, 5.0, 10.0, 15.0, 20.0, 30.0, 45.0, 60.0, 90.0, 120.0, 180.0, 240.0)) {
                val v = m * 60
                if (v > 60 && v <= yTop) cand += v
            }
        }
        val gap = 15 * dp
        val sorted = cand.sorted()
        val kept = ArrayList<Double>()
        // 0 秒永远保留；其余从下往上排，和前一条挤在一起（<15dp）就不画，避免数字叠在一起
        for (v in sorted) {
            if (kept.isEmpty() || y(kept.last()) - y(v) >= gap) kept += v
        }
        // 最上面的刻度（最大值附近）单独补一条，间距放宽到 8dp
        val topTick = sorted.last()
        if (kept.last() != topTick && y(kept.last()) - y(topTick) >= 8 * dp) kept += topTick
        return kept
    }

    private fun yLabel(v: Double): String = when {
        v < 60 -> if (v == floor(v)) "${v.toInt()}秒" else String.format(Locale.US, "%.1f秒", v)
        else -> {
            val m = v / 60.0
            if (m == floor(m)) "${m.toInt()}分" else String.format(Locale.US, "%.1f分", m)
        }
    }

    override fun onDraw(c: Canvas) {
        val base = top * dp + plotH()
        axisText.textAlign = Paint.Align.RIGHT
        for (v in yTicks()) {
            val yy = y(v)
            if (v == 60.0) c.drawLine(padL, yy, width - padR, yy, threshold)
            else c.drawLine(padL, yy, width - padR, yy, gridPaint)
            c.drawText(yLabel(v), padL - 6 * dp, yy + 4 * dp, axisText)
        }
        drawTimeAxis(c, base)

        val r = 4 * dp
        val pts = drawPoints()
        drawnCount = pts.size
        // 先画正常点，再画超时点，保证红点不被盖住；点外围留 2dp 表面色描边防止重叠糊成一片
        for (pass in 0..1) for (p in pts) {
            val late = p.delay > 60 || p.dropped
            if ((pass == 1) != late) continue
            dot.color = if (late) pal.critical else pal.series
            ring.color = pal.surface
            val cx = x(p.t); val cy = y(p.delay)
            c.drawCircle(cx, cy, r + 1 * dp, ring)
            c.drawCircle(cx, cy, r, dot)
        }
        picked?.let {
            ring.color = pal.textPrimary
            c.drawCircle(x(it.t), y(it.delay), r + 4 * dp, ring)
        }
        // 放大后超出上界的点不画（免得都堆在顶边），右上角提示还有几条没显示
        val outside = points.count { it.delay > yTop + 1e-9 }
        if (outside > 0) {
            axisText.textAlign = Paint.Align.RIGHT
            c.drawText("$outside 条超出上限 ↑", width - padR, top * dp - 2 * dp + 10 * dp, axisText)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!zoomable) return super.onTouchEvent(e)
        scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = e.x; touchY = e.y; moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                moved = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress) {
                    val dx = e.x - touchX
                    val dy = e.y - touchY
                    if (abs(dx) > 6 * dp || abs(dy) > 6 * dp) {
                        moved = true
                        if (zoomed) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            pan(dx, dy)
                        }
                        touchX = e.x; touchY = e.y
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    touchUp(e.x, e.y)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    /** 单击看单条；双击在该处放大（已放大则复位） */
    private fun touchUp(x0: Float, y0: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastTapAt < 320 && abs(x0 - lastTapX) < 40 * dp && abs(y0 - lastTapY) < 40 * dp) {
            lastTapAt = 0L
            if (zoomed) resetZoom() else zoomAt(x0, y0, 2.2f)
        } else {
            lastTapAt = now; lastTapX = x0; lastTapY = y0
            onPick?.invoke(describe(x0, y0))
        }
    }

    /** 双指缩放：横轴按时间窗口缩，纵轴按开方刻度缩，围绕手指焦点 */
    private fun zoomAt(fx: Float, fy: Float, s: Float) {
        if (s == 1f || s <= 0f) return

        // 横轴
        val plotW = max(1f, width - padL - padR)
        val span = max(1L, vTo - vFrom)
        val fx2 = ((fx - padL) / plotW).coerceIn(0f, 1f)
        val focusT = vFrom + (fx2 * span).toLong()
        val fullSpan = max(60L, to - from)
        val nSpan = (span / s).toLong().coerceIn(60L, fullSpan)
        var nf = focusT - (fx2 * nSpan).toLong()
        if (nf < from) nf = from
        if (nf + nSpan > to) nf = to - nSpan
        vFrom = nf
        vTo = nf + nSpan

        // 纵轴锚定 0 秒缩放：底边永远代表 0 秒，放大只压缩上界，不会把 0 秒以下的点挤出画面
        yBot = 0.0
        yTop = (yTop / s).coerceIn(minTop(), fullTop())

        zoomed = vFrom > from || vTo < to || yTop < fullTop() - 0.001
        invalidate()
    }

    /** 单指平移：只在放大后生效，纵向固定 0 秒起步所以只做横向拖动 */
    private fun pan(dxPx: Float, dyPx: Float) {
        if (!zoomed) return
        val plotW = max(1f, width - padL - padR)
        val span = max(1L, vTo - vFrom)
        val dt = (-dxPx / plotW * span).toLong()
        var nf = vFrom + dt
        if (nf < from) nf = from
        if (nf + span > to) nf = to - span
        vFrom = nf
        vTo = nf + span
        invalidate()
    }

    /** 纵向最多放大到 1 分钟满量程，避免只剩一两个点看不出趋势 */
    private fun minTop() = min(60.0, fullTop())

    override fun describe(px: Float, py: Float): String? {
        val p = points.minByOrNull { abs(x(it.t) - px) + abs(y(it.delay) - py) * 0.5f }
        picked = p?.takeIf { abs(x(it.t) - px) < 24 * dp }
        invalidate()
        return picked?.let {
            val d = if (it.dropped) "被丢弃（应用已停止）" else if (it.delay < 1) "${it.delay} 秒" else "${it.delay.toInt()} 秒"
            "${hm(it.t)}  ${nameOf(it.pkg)}  延迟 $d"
        }
    }
}

/** 连接时间带：一行 FCM 连接状态，一行三星拦截状态。采样间隔超过 10 分钟视为无数据。 */
class TimelineChart(ctx: Context, pal: Palette) : TimeChart(ctx, pal) {
    var samples: List<Sample> = emptyList()
        set(v) { field = v; invalidate() }
    var closes: List<Long> = emptyList()

    private val fill = Paint()
    private val tick = Paint().apply { strokeWidth = 2 * dp }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * dp }
    private val bandH get() = 18 * dp
    private val gap get() = 10 * dp
    private val row1 get() = 4 * dp
    private val row2 get() = row1 + bandH + gap

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (4 + 18 * 2 + 10 + 26).toInt().let { (it * dp).toInt() })
    }

    private fun connColor(s: Sample) = if (s.connected) pal.good else pal.critical
    private fun samColor(s: Sample) = when {
        !s.limit -> pal.neutral
        s.gmsOk -> pal.warning
        else -> pal.critical
    }

    private fun drawBand(c: Canvas, top: Float, color: (Sample) -> Int) {
        val rect = RectF(padL, top, width - padR, top + bandH)
        fill.color = pal.neutral
        c.drawRoundRect(rect, 4 * dp, 4 * dp, fill)
        for (i in samples.indices) {
            val s = samples[i]
            val end = if (i + 1 < samples.size) samples[i + 1].t else to
            val e = min(end, s.t + 600)
            if (e <= from) continue
            fill.color = color(s)
            c.drawRect(max(x(s.t), padL), top, min(x(e), width - padR), top + bandH, fill)
        }
    }

    override fun onDraw(c: Canvas) {
        label.color = pal.textSecondary
        label.textAlign = Paint.Align.LEFT
        c.drawText("连接", 0f, row1 + bandH * 0.72f, label)
        c.drawText("三星", 0f, row2 + bandH * 0.72f, label)
        drawBand(c, row1, ::connColor)
        drawBand(c, row2, ::samColor)
        // 断开事件画成连接带上的短竖线（表面色），即使很快重连也看得到
        tick.color = pal.surface
        for (t in closes) if (t in from..to) c.drawLine(x(t), row1, x(t), row1 + bandH, tick)
        drawTimeAxis(c, row2 + bandH)
    }

    override fun describe(px: Float, py: Float): String? {
        val t = tAt(px)
        val s = samples.lastOrNull { it.t <= t } ?: return "${hm(t)}  无数据"
        if (t - s.t > 600) return "${hm(t)}  无数据（守护进程未运行或手机关机）"
        val conn = if (s.connected) "FCM 已连接" + if (s.vpn) "（代理）" else "（直连）" else "FCM 未连接"
        val sam = when {
            !s.limit -> "三星未拦截"
            s.gmsOk -> "三星拦截中，已放开"
            else -> "三星拦截中，GMS 被断网"
        }
        val n = closes.count { abs(it - t) < 900 }
        return "${hm(t)}  $conn · $sam" + if (n > 0) " · 前后 15 分钟断开 $n 次" else ""
    }
}