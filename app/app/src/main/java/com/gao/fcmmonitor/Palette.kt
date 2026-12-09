package com.gao.fcmmonitor

import android.content.Context
import android.content.res.Configuration

/** 颜色取自 dataviz 参考调色板：状态色固定不随主题变，深浅色各有自己的表面与文字色。 */
class Palette(ctx: Context) {
    val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    val page = if (dark) 0xFF111110.toInt() else 0xFFF3F2EF.toInt()
    val surface = if (dark) 0xFF1A1A19.toInt() else 0xFFFCFCFB.toInt()
    val textPrimary = if (dark) 0xFFF0EFEC.toInt() else 0xFF0B0B0B.toInt()
    val textSecondary = if (dark) 0xFFC3C2B7.toInt() else 0xFF52514E.toInt()
    val grid = if (dark) 0x26F0EFEC else 0x1A0B0B0B
    val neutral = if (dark) 0xFF383835.toInt() else 0xFFE4E3DF.toInt()
    val series = if (dark) 0xFF3987E5.toInt() else 0xFF2A78D6.toInt()

    // 子级页同一行的按钮靠色相区分，饱和度统一压到 20% 上下、亮度居中，
    // 保证彼此看得出是不同动作，又不会比正文和状态色更抢眼。
    val mutedBlue = if (dark) 0xFF9AAEC8.toInt() else 0xFF56698A.toInt()
    val mutedTeal = if (dark) 0xFF87AFA9.toInt() else 0xFF487F79.toInt()
    val mutedOlive = if (dark) 0xFFA9B287.toInt() else 0xFF6C7A4A.toInt()
    val mutedClay = if (dark) 0xFFC8A18D.toInt() else 0xFF966A55.toInt()
    val mutedPlum = if (dark) 0xFFB29BB8.toInt() else 0xFF7D6485.toInt()
    val mutedSlate = if (dark) 0xFFA8A8A1.toInt() else 0xFF6B6B65.toInt()

    val good = 0xFF0CA30C.toInt()
    val warning = 0xFFFAB219.toInt()
    val critical = 0xFFD03B3B.toInt()

    /**
     * 按钮配色：色相还是那套低饱和色，但把「文字 / 底色 / 描边」三层重新拉开明度，
     * 保证文字和按钮底、按钮底和页面底都看得出差别，不会糊成一片。
     */
    /** 文字：浅色主题往黑压、深色主题往白提，色相不变，只为拉开和按钮底的明度差 */
    fun chipFg(accent: Int): Int =
        if (dark) blend(accent, 0xFFFFFFFF.toInt(), 0.35f) else blend(accent, 0xFF000000.toInt(), 0.45f)

    /** 按钮底：在表面色里掺一点本色相，既不跳出背景，又能看出按钮的范围 */
    fun chipBg(accent: Int): Int = blend(surface, accent, if (dark) 0.30f else 0.16f)

    fun chipBorder(accent: Int): Int = blend(surface, accent, if (dark) 0.60f else 0.45f)

    /** 按比例混合两个不透明色，ratio 是 over 的占比 */
    private fun blend(base: Int, over: Int, ratio: Float): Int {
        fun ch(shift: Int): Int {
            val b = (base shr shift) and 0xFF
            val o = (over shr shift) and 0xFF
            return (b * (1 - ratio) + o * ratio).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun level(l: Level) = when (l) {
        Level.OK -> good
        Level.WARN -> warning
        Level.BAD -> critical
    }
}
