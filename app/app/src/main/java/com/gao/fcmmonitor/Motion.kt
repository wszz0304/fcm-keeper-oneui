package com.gao.fcmmonitor

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * 全局过渡动画：统一时长与曲线，系统关掉动画（开发者选项里把动画缩放设为 0）时自动全部跳过。
 *
 * 只有四种动作，避免每个界面各写一套：
 *   enter*  内容出现（淡入 + 轻微位移 / 缩放）
 *   stagger 列表逐条出现
 *   press   按下缩小、抬起回弹（纯视觉反馈，不影响点击）
 *   pop     数字变化时轻弹一下
 */
object Motion {

    private const val DUR_FAST = 150L
    private const val DUR_NORMAL = 240L
    private const val DUR_SLOW = 280L

    private val decel = DecelerateInterpolator(1.8f)
    private val decelSoft = DecelerateInterpolator(1.2f)

    /** 系统关闭动画时返回 false，调用方据此直接落到终态。 */
    fun on(): Boolean = runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)

    /** 普通内容块：淡入 + 从下往上抬一点。dy 用像素，调用方按 dp 换算传进来。 */
    fun enter(v: View, delay: Long = 0, dy: Float = 18f) {
        if (!on()) {
            v.alpha = 1f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.translationY = dy
        v.animate().alpha(1f).translationY(0f)
            .setStartDelay(delay).setDuration(DUR_NORMAL)
            .setInterpolator(decel).start()
    }

    /** 从屏幕底部升起（悬浮导航条、页脚这类贴底元素）。 */
    fun enterFromBottom(v: View, distance: Int = 40, delay: Long = 0) {
        if (!on()) {
            v.alpha = 1f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.translationY = distance.toFloat()
        v.animate().alpha(1f).translationY(0f)
            .setStartDelay(delay).setDuration(DUR_SLOW)
            .setInterpolator(decel).start()
    }

    /** 整屏弹层：从顶部向下压入，比直接整块出现自然，也不会挡住状态栏。 */
    fun enterSheet(v: View, dy: Float = 24f) {
        if (!on()) {
            v.alpha = 1f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.translationY = -dy
        v.animate().alpha(1f).translationY(0f)
            .setDuration(DUR_NORMAL).setInterpolator(decelSoft).start()
    }

    /** 小弹窗：以自身中心轻微放大 + 淡入。 */
    fun enterDialog(v: View, delay: Long = 0) {
        if (!on()) {
            v.alpha = 1f
            v.scaleX = 1f
            v.scaleY = 1f
            return
        }
        v.alpha = 0f
        v.scaleX = 0.93f
        v.scaleY = 0.93f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setStartDelay(delay).setDuration(DUR_FAST)
            .setInterpolator(decelSoft).start()
    }

    /**
     * 列表逐条出现。超过 max 条的部分共用一个延迟，长列表不会在末尾堆出很长的等待；
     * 传进来的 view 一般就是刚塞进容器的那些子项。
     */
    fun stagger(views: List<View>, step: Long = 22, max: Int = 10, dy: Float = 12f) {
        if (!on()) return
        views.forEachIndexed { i, v ->
            enter(v, delay = if (i < max) step * i else step * max, dy = dy)
        }
    }

    /** 按压反馈：按下缩到 0.95，抬起带一点回弹；返回 false，点击照常派发。 */
    fun press(v: View) {
        if (!on()) return
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.95f).scaleY(0.95f)
                        .setDuration(90).setInterpolator(decelSoft).start()

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(180).setInterpolator(OvershootInterpolator(1.4f)).start()
            }
            false
        }
    }

    /** 数字变化时弹一下，用来提示这一格刚更新过。 */
    fun pop(v: View) {
        if (!on()) return
        v.scaleX = 1f
        v.scaleY = 1f
        v.animate().scaleX(1.12f).scaleY(1.12f)
            .setDuration(110).setInterpolator(decelSoft)
            .withEndAction {
                v.animate().scaleX(1f).scaleY(1f)
                    .setDuration(170).setInterpolator(OvershootInterpolator(1.8f)).start()
            }.start()
    }
}