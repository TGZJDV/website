package com.tgzjdv.music.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import com.materialkolor.PaletteStyle
import com.materialkolor.material3.dynamicColorScheme
import com.tgzjdv.music.ui.theme.AppPalette

// ============================================================
//  品牌色（经典 / 液态玻璃两条老路径继续用这些常量，**不要改**）
// ============================================================
val AppSurface = Color(0xFF121212)
val AppSurface2 = Color(0xFF1E1E1E)
val AppSurface3 = Color(0xFF2A2A2A)
val AppPrimary = Color(0xFF0EA5E9)
val AppPrimaryDark = Color(0xFF0284C7)
val AppAccent = Color(0xFFE91E63)
val AppText = Color(0xFFF5F5F5)
val AppMuted = Color(0xFFA0A0A0)

/** 当前是否处于「M3 Expressive」模式（经典/玻璃=false） */
val LocalIsExpressive = staticCompositionLocalOf { false }

/** 当前是否处于深色（Expressive 模式下由 ThemeMode 决定；老样式恒为 true） */
val LocalIsDarkTheme = staticCompositionLocalOf { true }

/**
 * 全局可观察调色板（兼容旧代码）。
 *
 * 历史原因，各界面大量直接引用 `AppSurface` / `AppText` / `AppMuted` 等**常量**。
 * 为了让「Expressive 浅色模式」真正可用（否则浅底 + 浅灰字=看不清），把这些常量
 * 收敛到同一份快照状态里：主题切换时由 [FamousMusicTheme] 写入，读取方自动重组。
 *
 * ⚠️ 经典 / 液态玻璃模式下这些值就是原来的常量，行为完全不变。
 */
object AppPalette {
    var surface by mutableStateOf(AppSurface)
        private set
    var surface2 by mutableStateOf(AppSurface2)
        private set
    var surface3 by mutableStateOf(AppSurface3)
        private set
    var text by mutableStateOf(AppText)
        private set
    var muted by mutableStateOf(AppMuted)
        private set

    /** 仅由主题入口调用 */
    fun applyLightMode(expressive: Boolean, dark: Boolean) {
        if (!expressive) {
            // 老样式：恢复原始常量，保证与改动前完全一致
            surface = AppSurface
            surface2 = AppSurface2
            surface3 = AppSurface3
            text = AppText
            muted = AppMuted
            return
        }
        if (dark) {
            surface = Color(0xFF0B0F14)
            surface2 = Color(0xFF161F2B)
            surface3 = Color(0xFF26333F)
            text = Color(0xFFE8EEF6)
            muted = Color(0xFFA9B7C8)
        } else {
            surface = Color(0xFFF7FAFD)
            surface2 = Color(0xFFEBF1F7)
            surface3 = Color(0xFFDFE6EE)
            text = Color(0xFF171C22)
            muted = Color(0xFF414951)
        }
    }
}

// ============================================================
//  主题模式（仅对 Expressive 生效；老样式强制深色，保持原观感）
// ============================================================
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
    ;

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.name == key } ?: SYSTEM
    }
}

// ============================================================
//  老样式配色（深色）
// ============================================================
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

// ============================================================
//  M3 Expressive 色板（参考 Material 3 "spec 2025" 的 role 划分：
//  primary/secondary/tertiary 各自带 container / fixed / fixedDim / fixedVariant，
//  surface 分 5 级容器 + dim/bright + inverse，outline/outlineVariant 分开）
// ============================================================
private val ExpressiveDarkColors = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF00344A),
    primaryContainer = Color(0xFF0EA5E9),
    onPrimaryContainer = Color(0xFF02151F),
    inversePrimary = Color(0xFF0284C7),
    primaryFixed = Color(0xFFBFE9FF),
    primaryFixedDim = Color(0xFF7DD3FC),
    onPrimaryFixed = Color(0xFF001E2C),
    onPrimaryFixedVariant = Color(0xFF00496A),
    secondary = Color(0xFFFFB1C8),
    onSecondary = Color(0xFF3E0021),
    secondaryContainer = Color(0xFF8E1145),
    onSecondaryContainer = Color(0xFFFFD9E3),
    secondaryFixed = Color(0xFFFFD9E3),
    secondaryFixedDim = Color(0xFFFFB1C8),
    onSecondaryFixed = Color(0xFF3E0021),
    onSecondaryFixedVariant = Color(0xFF6B0030),
    tertiary = Color(0xFFC4B5FD),
    onTertiary = Color(0xFF241154),
    tertiaryContainer = Color(0xFF5B3FD1),
    onTertiaryContainer = Color(0xFFEDE7FF),
    tertiaryFixed = Color(0xFFE9DDFF),
    tertiaryFixedDim = Color(0xFFC4B5FD),
    onTertiaryFixed = Color(0xFF1A0B3D),
    onTertiaryFixedVariant = Color(0xFF3F2C8F),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFE8EEF6),
    surface = Color(0xFF0B0F14),
    onSurface = Color(0xFFE8EEF6),
    surfaceVariant = Color(0xFF1A2230),
    onSurfaceVariant = Color(0xFFA9B7C8),
    surfaceTint = Color(0xFF7DD3FC),
    surfaceDim = Color(0xFF080B0F),
    surfaceBright = Color(0xFF33404F),
    surfaceContainerLowest = Color(0xFF05080B),
    surfaceContainerLow = Color(0xFF111823),
    surfaceContainer = Color(0xFF161F2B),
    surfaceContainerHigh = Color(0xFF1D2836),
    surfaceContainerHighest = Color(0xFF26333F),
    inverseSurface = Color(0xFFE8EEF6),
    inverseOnSurface = Color(0xFF131920),
    outline = Color(0xFF3B4A5A),
    outlineVariant = Color(0xFF2A3542),
    scrim = Color(0xFF000000),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val ExpressiveLightColors = lightColorScheme(
    primary = Color(0xFF00658C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC7E7FF),
    onPrimaryContainer = Color(0xFF001E2C),
    inversePrimary = Color(0xFF7DD3FC),
    primaryFixed = Color(0xFFC7E7FF),
    primaryFixedDim = Color(0xFF7DD3FC),
    onPrimaryFixed = Color(0xFF001E2C),
    onPrimaryFixedVariant = Color(0xFF00496A),
    secondary = Color(0xFF8E1145),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFD9E3),
    onSecondaryContainer = Color(0xFF3E0021),
    secondaryFixed = Color(0xFFFFD9E3),
    secondaryFixedDim = Color(0xFFFFB1C8),
    onSecondaryFixed = Color(0xFF3E0021),
    onSecondaryFixedVariant = Color(0xFF6B0030),
    tertiary = Color(0xFF5B3FD1),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE9DDFF),
    onTertiaryContainer = Color(0xFF1A0B3D),
    tertiaryFixed = Color(0xFFE9DDFF),
    tertiaryFixedDim = Color(0xFFC4B5FD),
    onTertiaryFixed = Color(0xFF1A0B3D),
    onTertiaryFixedVariant = Color(0xFF3F2C8F),
    background = Color(0xFFF7FAFD),
    onBackground = Color(0xFF171C22),
    surface = Color(0xFFF7FAFD),
    onSurface = Color(0xFF171C22),
    surfaceVariant = Color(0xFFDDE3EB),
    onSurfaceVariant = Color(0xFF414951),
    surfaceTint = Color(0xFF00658C),
    surfaceDim = Color(0xFFD8DEE6),
    surfaceBright = Color(0xFFF7FAFD),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F5FA),
    surfaceContainer = Color(0xFFEBF1F7),
    surfaceContainerHigh = Color(0xFFE5ECF3),
    surfaceContainerHighest = Color(0xFFDFE6EE),
    inverseSurface = Color(0xFF2B3138),
    inverseOnSurface = Color(0xFFEFF2F6),
    outline = Color(0xFF71808F),
    outlineVariant = Color(0xFFC1C9D2),
    scrim = Color(0xFF000000),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

// ============================================================
//  形状 / 排版
// ============================================================
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

private fun typography(): Typography {
    val t = Typography()
    fun sp(v: Float): TextUnit = TextUnit(v, TextUnitType.Sp)
    return t.copy(
        displaySmall = t.displaySmall.copy(fontSize = sp(38f), lineHeight = sp(46f), fontWeight = FontWeight.SemiBold),
        headlineMedium = t.headlineMedium.copy(fontSize = sp(30f), lineHeight = sp(38f), fontWeight = FontWeight.SemiBold),
        headlineSmall = t.headlineSmall.copy(fontSize = sp(26f), lineHeight = sp(34f), fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontSize = sp(22f), lineHeight = sp(28f), fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontSize = sp(17f), lineHeight = sp(24f)),
        bodyLarge = t.bodyLarge.copy(fontSize = sp(16f), lineHeight = sp(24f)),
        labelLarge = t.labelLarge.copy(fontSize = sp(14f), fontWeight = FontWeight.SemiBold),
    )
}

private val ExpressiveTypography = typography()

/**
 * 卡片圆角：Expressive 下用官方 [Shapes.large]（28dp），其余样式保持调用方给的半径。
 */
@Composable
fun appCardShape(radius: Dp = 12.dp): Shape =
    if (LocalIsExpressive.current) MaterialTheme.shapes.large else RoundedCornerShape(radius)

/**
 * 分段列表圆角（参考 InstallerX：外 16~28dp 主圆角 + 内 5~8dp 连接圆角）。
 * 多行拼成一张卡时：第一行 topShape、最后一行 bottomShape、中间 middleShape、单行 singleShape。
 */
@Composable
fun segmentShape(index: Int, count: Int, outer: Dp = 28.dp, inner: Dp = 8.dp): Shape {
    if (!LocalIsExpressive.current || count <= 1) return appCardShape(inner)
    return when (index) {
        0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

// ============================================================
//  主题入口
// ============================================================
/**
 * @param style 外观风格（经典 / 液态玻璃 / M3 Expressive）
 * @param themeMode 明暗模式，**只对 Expressive 生效**；老样式恒为深色以保持原观感
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FamousMusicTheme(
    style: NavStyle = NavStyle.CLASSIC,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    if (style == NavStyle.M3_EXPRESSIVE) {
        val dark = when (themeMode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
        SideEffect { AppPalette.applyLightMode(expressive = true, dark = dark) }
        // MaterialKolor：从品牌色 seed 生成整套配色（PaletteStyle.Expressive = M3 Expressive 色板）
        val generated = androidx.compose.runtime.remember(dark) {
            dynamicColorScheme(
                seedColor = AppPrimary,
                isDark = dark,
                style = PaletteStyle.Expressive,
            )
        }
        CompositionLocalProvider(
            LocalIsExpressive provides true,
            LocalIsDarkTheme provides dark,
        ) {
            MaterialExpressiveTheme(
                colorScheme = generated,
                motionScheme = MotionScheme.expressive(),
                shapes = ExpressiveShapes,
                typography = ExpressiveTypography,
                content = content,
            )
        }
    } else {
        SideEffect { AppPalette.applyLightMode(expressive = false, dark = true) }
        CompositionLocalProvider(LocalIsExpressive provides false, LocalIsDarkTheme provides true) {
            MaterialTheme(
                colorScheme = DarkColors,
                content = content,
            )
        }
    }
}
