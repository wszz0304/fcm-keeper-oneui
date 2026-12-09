package com.gao.fcmmonitor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 圆角卡片，等价于原来 rounded(pal.surface) + 1dp 描边。 */
@Composable
fun CardBox(
    modifier: Modifier = Modifier,
    padH: Int = 16,
    padV: Int = 16,
    content: @Composable ColumnScope.() -> Unit
) {
    val pal = LocalPal.current
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(pal.surface.cc())
            .border(1.dp, pal.grid.cc(), RoundedCornerShape(16.dp))
            .padding(horizontal = padH.dp, vertical = padV.dp),
        content = content
    )
}

/** 分组小标题（设置页那种「权限 / 外观 / 运行」） */
@Composable
fun GroupTitle(text: String, first: Boolean = false) {
    val pal = LocalPal.current
    Text(
        text,
        color = pal.textSecondary.cc(),
        fontSize = 13.sp,
        modifier = Modifier.padding(start = 4.dp, top = if (first) 4.dp else 18.dp, bottom = 7.dp)
    )
}

@Composable
fun HRule(color: Color? = null, startIndent: Int = 0) {
    val pal = LocalPal.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = startIndent.dp)
            .height(1.dp)
            .background(color ?: pal.grid.cc())
    )
}

/** 低饱和按钮：底、描边、文字三层都由 Palette 算好，色相按传入的 accent 走。 */
@Composable
fun ToneChip(label: String, accent: Int, enabled: Boolean = true, onClick: () -> Unit) {
    val pal = LocalPal.current
    val c = accent
    Text(
        label,
        color = if (enabled) pal.chipFg(c).cc() else pal.textSecondary.cc(),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(15.dp))
            .background(if (enabled) pal.chipBg(c).cc() else pal.neutral.cc())
            .border(1.dp, if (enabled) pal.chipBorder(c).cc() else pal.grid.cc(), RoundedCornerShape(15.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 11.dp, vertical = 5.dp)
    )
}

/** 主操作胶囊（启动 / 停止 / 立即检查那一档） */
@Composable
fun Pill(label: String, fg: Color, bg: Color, onClick: () -> Unit) {
    Text(
        label,
        color = fg,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 9.dp)
    )
}

/** 详情页的一行「标题 —— 值」 */
@Composable
fun KVRow(k: String, v: String, tone: Int = 0) {
    val pal = LocalPal.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(k, color = pal.textPrimary.cc(), fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(
            v,
            color = when (tone) {
                1 -> pal.good.cc()
                2 -> pal.warning.cc()
                3 -> pal.critical.cc()
                else -> pal.textPrimary.cc()
            },
            fontSize = 14.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.2f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End
        )
    }
}

/** 设置页的普通行：标题 + 说明 + 右侧取值 + 箭头 */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    arrow: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val pal = LocalPal.current
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = pal.textPrimary.cc(), fontSize = 15.sp)
            if (subtitle != null) Text(
                subtitle,
                color = pal.textSecondary.cc(),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
        if (value != null) Text(
            value,
            color = pal.textSecondary.cc(),
            fontSize = 13.sp,
            modifier = Modifier.padding(start = 10.dp)
        )
        if (arrow) Text(" ›", color = pal.textSecondary.cc(), fontSize = 14.sp)
    }
}

@Composable
fun SettingsSwitch(
    title: String,
    subtitle: String? = null,
    checked: () -> Boolean,
    onChange: (Boolean) -> Unit
) {
    val pal = LocalPal.current
    // 在这里读，而不是让调用方把布尔值当参数传进来：读点必须落在开关自己的作用域，
    // 否则外层设置分组一旦被跳过，点了开关只有状态变、界面不跟着变。
    val on = checked()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!on) }
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = pal.textPrimary.cc(), fontSize = 15.sp)
            if (subtitle != null) Text(
                subtitle,
                color = pal.textSecondary.cc(),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
        Switch(checked = on, onCheckedChange = onChange)
    }
}

/** 子级页统一页头：标题 + 一排动作按钮 + 返回 */
@Composable
fun ScreenTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val pal = LocalPal.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = pal.textPrimary.cc(), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(12.dp))
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) { actions() }
        Spacer(Modifier.width(8.dp))
        ToneChip("返回", pal.mutedSlate, onClick = onBack)
    }
}

/** 首页状态点 */
@Composable
fun Dot(color: Int, size: Int = 10) {
    Box(
        Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(50))
            .background(color.cc())
    )
}