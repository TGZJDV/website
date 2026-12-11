package com.tgzjdv.music.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 当前是否处于「M3 Expressive」模式。
 *
 * 组件（卡片材质 / 加载指示器 / 迷你播放条 / 底栏）读它来决定用 Expressive 还是原有样式。
 * 默认 false → 经典与液态玻璃两条路径行为完全不变。
 */
val LocalIsExpressive = staticCompositionLocalOf { false }

/** Expressive 的圆角体系：比 M3 默认更「胖」（参考 Material3 Expressive 规范） */
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

/**
 * Expressive 排版：比现有排版**明显更大更粗**（M3 Expressive 的 type scale 特征）。
 * 只覆盖常用的几档，其余沿用 Material 默认，避免影响布局尺寸较大的页面。
 */
private val ExpressiveTypography = androidx.compose.material3.Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(38f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(46f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        ),
        headlineMedium = t.headlineMedium.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(30f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(38f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        ),
        headlineSmall = t.headlineSmall.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(26f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(34f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        ),
        titleLarge = t.titleLarge.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(22f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        ),
        titleMedium = t.titleMedium.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp),
        ),
        bodyLarge = t.bodyLarge.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(16f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp),
        ),
        labelLarge = t.labelLarge.copy(
            fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        ),
    )
}

/**
 * 卡片圆角：M3 Expressive 下用官方 [Shapes.large]（28dp），其余样式保持调用方给的半径。
 *
 * 用法：`.glassPanel(appCardShape(12.dp))` —— 这样同一份界面代码在三种主题下都能正确取形。
 */
@Composable
fun appCardShape(radius: androidx.compose.ui.unit.Dp = 12.dp): androidx.compose.ui.graphics.Shape =
    if (LocalIsExpressive.current) {
        MaterialTheme.shapes.large
    } else {
        RoundedCornerShape(radius)
    }

// 与网站一致的配色
val AppSurface = Color(0xFF121212)
val AppSurface2 = Color(0xFF1E1E1E)
val AppSurface3 = Color(0xFF2A2A2A)
val AppPrimary = Color(0xFF0EA5E9)
val AppPrimaryDark = Color(0xFF0284C7)
val AppAccent = Color(0xFFE91E63)
val AppText = Color(0xFFF5F5F5)
val AppMuted = Color(0xFFA0A0A0)

/**
 * 原有（经典 / 液态玻璃）配色。
 * ⚠️ 不要改这个：液态玻璃主题的观感全靠它，改了等于把玻璃主题改坏了。
 */
private val DarkColors = darkColorScheme(
    primary = AppPrimary,
    onPrimary = Color.White,
    primaryContainer = AppPrimaryDark,
    onPrimaryContainer = Color.White,
    secondary = AppAccent,
    onSecondary = Color.White,
    background = AppSurface,
    onBackground = AppText,
    surface = AppSurface,
    onSurface = AppText,
    surfaceVariant = AppSurface2,
    onSurfaceVariant = AppMuted,
    outline = AppSurface3,
    outlineVariant = AppSurface3,
    surfaceContainer = AppSurface2,
    surfaceContainerHigh = AppSurface3,
    error = Color(0xFFEF4444),
)

/**
 * M3 Expressive 专属配色（仅在设置里选了「M3 Expressive」时生效）。
 *
 * Expressive 的视觉特征之一是**更鲜艳的容器色**（primary/secondary/tertiary container 分明），
 * 所以这里在品牌色基础上补出这三组容器色，并补齐 surfaceContainer* 层级，
 * 否则 FAB / 卡片 / 底部栏会取到默认灰黑，看不出 Expressive 的味道。
 */
private val ExpressiveColors = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF00344A),
    primaryContainer = Color(0xFF0EA5E9),
    onPrimaryContainer = Color(0xFF02151F),
    secondary = Color(0xFFFFB1C8),
    onSecondary = Color(0xFF3E0021),
    secondaryContainer = Color(0xFF8E1145),
    onSecondaryContainer = Color(0xFFFFD9E3),
    tertiary = Color(0xFFC4B5FD),
    onTertiary = Color(0xFF241154),
    tertiaryContainer = Color(0xFF5B3FD1),
    onTertiaryContainer = Color(0xFFEDE7FF),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFE8EEF6),
    surface = Color(0xFF0B0F14),
    onSurface = Color(0xFFE8EEF6),
    surfaceVariant = Color(0xFF1A2230),
    onSurfaceVariant = Color(0xFFA9B7C8),
    surfaceDim = Color(0xFF080B0F),
    surfaceBright = Color(0xFF33404F),
    surfaceContainerLowest = Color(0xFF05080B),
    surfaceContainerLow = Color(0xFF111823),
    surfaceContainer = Color(0xFF161F2B),
    surfaceContainerHigh = Color(0xFF1D2836),
    surfaceContainerHighest = Color(0xFF26333F),
    outline = Color(0xFF3B4A5A),
    outlineVariant = Color(0xFF2A3542),
    inverseSurface = Color(0xFFE8EEF6),
    inverseOnSurface = Color(0xFF131920),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * 应用主题。
 *
 * @param style 外观风格，来自设置页（NavStyleStore）。
 *   - [NavStyle.CLASSIC] / [NavStyle.LIQUID_GLASS]：保持原有 [MaterialTheme]，**行为与之前完全一致**
 *   - [NavStyle.M3_EXPRESSIVE]：使用官方 [MaterialExpressiveTheme] +
 *     [MotionScheme.expressive]（androidx.compose.material3 1.5.0-alpha15 起公开的 API）
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FamousMusicTheme(
    style: NavStyle = NavStyle.CLASSIC,
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    if (style == NavStyle.M3_EXPRESSIVE) {
        CompositionLocalProvider(LocalIsExpressive provides true) {
            MaterialExpressiveTheme(
                colorScheme = ExpressiveColors,
                motionScheme = MotionScheme.expressive(),
                shapes = ExpressiveShapes,
                typography = ExpressiveTypography,
                content = content,
            )
        }
    } else {
        MaterialTheme(
            colorScheme = DarkColors,
            content = content,
        )
    }
}
