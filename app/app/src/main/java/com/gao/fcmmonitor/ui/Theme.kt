package com.gao.fcmmonitor

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 颜色仍然来自 [Palette]（与应用原有的取色、对比度保持一致），
 * 只是把它接进 Compose 的 Color 体系，避免两套颜色各自漂移。
 */
val LocalPal = staticCompositionLocalOf<Palette> { error("Palette 未提供") }

fun Int.cc(): Color = Color(this)

private val AppTypography = Typography(
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun FcmTheme(pal: Palette, content: @Composable () -> Unit) {
    val scheme = if (pal.dark) darkColorScheme(
        primary = pal.mutedBlue.cc(),
        onPrimary = pal.page.cc(),
        primaryContainer = pal.chipBg(pal.mutedBlue).cc(),
        onPrimaryContainer = pal.chipFg(pal.mutedBlue).cc(),
        secondary = pal.mutedTeal.cc(),
        background = pal.page.cc(),
        onBackground = pal.textPrimary.cc(),
        surface = pal.surface.cc(),
        onSurface = pal.textPrimary.cc(),
        surfaceVariant = pal.neutral.cc(),
        onSurfaceVariant = pal.textSecondary.cc(),
        outline = pal.chipBorder(pal.mutedSlate).cc()
    ) else lightColorScheme(
        primary = pal.mutedBlue.cc(),
        onPrimary = Color.White,
        primaryContainer = pal.chipBg(pal.mutedBlue).cc(),
        onPrimaryContainer = pal.chipFg(pal.mutedBlue).cc(),
        secondary = pal.mutedTeal.cc(),
        background = pal.page.cc(),
        onBackground = pal.textPrimary.cc(),
        surface = pal.surface.cc(),
        onSurface = pal.textPrimary.cc(),
        surfaceVariant = pal.neutral.cc(),
        onSurfaceVariant = pal.textSecondary.cc(),
        outline = pal.chipBorder(pal.mutedSlate).cc()
    )
    CompositionLocalProvider(LocalPal provides pal) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
    }
}