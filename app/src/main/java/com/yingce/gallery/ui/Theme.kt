package com.yingce.gallery.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 主题：Apple Liquid Glass × 极简摄影暗房画廊。
 *
 * - 深色：深邃曜石底（#08090C）突出 HDR 与广色域作品；通透液态玻璃与翡翠镜片强调色
 * - 浅色：柔和画廊白底（#F2F4F7）配合晶体白液态玻璃与克制灰阶排版
 * - 所有动效统一用 Spring 物理参数，见 [YingceMotion]
 */
object YingceColors {
    val Accent = Color(0xFF2EC97C)        // 翡翠镜片强调色（取自图标并提亮通透感）
    val AccentDark = Color(0xFF1BA663)
    val LightBg = Color(0xFFF2F4F7)
    val LightSurface = Color(0xFFFFFFFF)
    val DarkBg = Color(0xFF08090C)
    val DarkSurface = Color(0xFF13161D)
}

/** 全站统一的弹簧参数：低阻尼回弹用于浮现/滑动指示器，高频按压用紧致弹性。 */
object YingceMotion {
    /** 面板/滑块切换：顺滑微弹 */
    fun <T> expressive() = spring<T>(
        dampingRatio = 0.76f,
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 列表项/角标等高频小动画：不拖泥带水 */
    fun <T> snappy() = spring<T>(
        dampingRatio = 1f,
        stiffness = Spring.StiffnessMedium,
    )

    /** 液态玻璃按压与拖拽归位：弹性回弹 */
    fun <T> bouncy() = spring<T>(
        dampingRatio = 0.58f,
        stiffness = Spring.StiffnessMedium,
    )
}

private val YingceTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.15.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.1.sp,
    ),
)

@Composable
fun YingceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val light = lightColorScheme(
        primary = YingceColors.AccentDark,
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD8F5E6),
        onPrimaryContainer = Color(0xFF0A5430),
        secondary = YingceColors.Accent,
        secondaryContainer = Color(0xFFE2F5EC),
        onSecondaryContainer = Color(0xFF104D2E),
        background = YingceColors.LightBg,
        onBackground = Color(0xFF14171F),
        surface = YingceColors.LightSurface,
        onSurface = Color(0xFF14171F),
        surfaceVariant = Color(0xFFE9ECF2),
        onSurfaceVariant = Color(0xFF5D6575),
        outline = Color(0xFFD2D8E2),
        error = Color(0xFFD94B47),
    )

    val dark = darkColorScheme(
        primary = YingceColors.Accent,
        onPrimary = Color(0xFF052216),
        primaryContainer = Color(0xFF113927),
        onPrimaryContainer = Color(0xFF8BE8BA),
        secondary = Color(0xFF72D9A8),
        secondaryContainer = Color(0xFF152E23),
        onSecondaryContainer = Color(0xFFA2EBC7),
        background = YingceColors.DarkBg,
        onBackground = Color(0xFFF0F2F6),
        surface = YingceColors.DarkSurface,
        onSurface = Color(0xFFF0F2F6),
        surfaceVariant = Color(0xFF1D212B),
        onSurfaceVariant = Color(0xFF969FAD),
        outline = Color(0xFF2C3240),
        error = Color(0xFFFF867C),
    )

    MaterialTheme(
        colorScheme = if (darkTheme) dark else light,
        typography = YingceTypography,
        content = content,
    )
}
