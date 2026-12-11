package com.tgzjdv.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tgzjdv.music.ui.components.GlassIconButton
import com.tgzjdv.music.ui.components.bouncyClickable
import com.tgzjdv.music.ui.components.glassPanel
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.GlassTuningStore
import com.tgzjdv.music.ui.theme.LocalBottomBarInset
import com.tgzjdv.music.ui.theme.NavStyle
import com.tgzjdv.music.ui.theme.NavStyleStore
import com.tgzjdv.music.ui.theme.LocalIsExpressive
import com.tgzjdv.music.ui.theme.ThemeMode
import com.tgzjdv.music.ui.theme.ThemeModeStore
import com.tgzjdv.music.ui.theme.segmentShape
import com.tgzjdv.music.ui.theme.AppPalette

/** 设置：目前只有底部导航栏外观 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val current by NavStyleStore.style.collectAsState()
    val themeMode by ThemeModeStore.mode.collectAsState()
    val translucency by GlassTuningStore.translucency.collectAsState()
    val perfMode by GlassTuningStore.perfMode.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                icon = Icons.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = AppPalette.text,
            )
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(bottom = LocalBottomBarInset.current)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                "主题样式",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = AppPalette.text,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
            Text(
                "切换后立即生效，重启应用后保持选择。M3 Expressive 使用官方 Material3 Expressive 主题（配色 / 圆角 / 动效 / 底栏一起变）。",
                style = MaterialTheme.typography.bodySmall,
                color = AppPalette.muted,
            )
            Spacer(Modifier.height(12.dp))

            // 分段列表（Expressive 下连成一张卡：外 28dp / 内 8dp 连接角）
            NavStyle.entries.forEachIndexed { index, style ->
                NavStyleOption(
                    style = style,
                    index = index,
                    count = NavStyle.entries.size,
                    selected = current == style,
                    onClick = { NavStyleStore.set(style) },
                )
                if (index < NavStyle.entries.size - 1) {
                    Spacer(Modifier.height(if (LocalIsExpressive.current) 2.dp else 10.dp))
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "液态玻璃样式的设计取自本机「蓝河工具箱」的底部导航栏。",
                style = MaterialTheme.typography.bodySmall,
                color = AppPalette.muted,
            )

            Spacer(Modifier.height(20.dp))

            if (current == NavStyle.M3_EXPRESSIVE) {
            // ---------- 明暗模式（仅 M3 Expressive 生效）----------
            Text(
                "主题模式",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = AppPalette.text,
            )
            Text(
                if (LocalIsExpressive.current) {
                    "仅对「M3 Expressive」生效；经典 / 液态玻璃恒为深色。"
                } else {
                    "切到「M3 Expressive」后，这里可以选浅色 / 深色 / 跟随系统。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = AppPalette.muted,
            )
            Spacer(Modifier.height(10.dp))
            ThemeMode.entries.forEachIndexed { index, mode ->
                ThemeModeOption(
                    mode = mode,
                    index = index,
                    count = ThemeMode.entries.size,
                    selected = themeMode == mode,
                    enabled = LocalIsExpressive.current,
                    onClick = { ThemeModeStore.set(mode) },
                )
                if (index < ThemeMode.entries.size - 1) {
                    Spacer(Modifier.height(if (LocalIsExpressive.current) 2.dp else 10.dp))
                }
            }
            }

            Spacer(Modifier.height(20.dp))

            if (current == NavStyle.LIQUID_GLASS) {
            // ---------- 玻璃通透度 ----------
            Text(
                "玻璃通透度",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = AppPalette.text,
            )
            Text(
                "越大越通透：模糊、压暗、折射都会跟着减弱，拉到最大几乎完全透明，能原样看见背后的背景。",
                style = MaterialTheme.typography.bodySmall,
                color = AppPalette.muted,
            )
            Slider(
                value = translucency,
                onValueChange = { GlassTuningStore.setTranslucency(it) },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = AppPrimary,
                    activeTrackColor = AppPrimary,
                    inactiveTrackColor = AppPalette.surface3,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("最实", style = MaterialTheme.typography.labelSmall, color = AppPalette.muted)
                Text(
                    "${(translucency * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppPrimary,
                )
                Text("最通透", style = MaterialTheme.typography.labelSmall, color = AppPalette.muted)
            }

            Spacer(Modifier.height(16.dp))

            // ---------- 流畅优先 ----------
            // 实测：玻璃全开 janky 帧 20~35%、帧时间 p90 48~57ms；关掉折射+模糊减半后
            // RenderThread 的尖刺消失（同一台机、同样滑动）。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "流畅优先",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = AppPalette.text,
                    )
                    Text(
                        "模糊半径减半 + 不做液体折射。玻璃元素多、滑动发涩时打开。",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppPalette.muted,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = perfMode,
                    onCheckedChange = { GlassTuningStore.setPerfMode(it) },
                )
            }
            }

            Spacer(Modifier.height(20.dp))
            BackgroundSettingSection()

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun NavStyleOption(
    style: NavStyle,
    index: Int,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = segmentShape(index, count, outer = 28.dp, inner = 8.dp)
    val expressive = LocalIsExpressive.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(
                shape = shape,
                fallback = if (selected) AppPrimary.copy(alpha = 0.10f) else AppPalette.surface2,
                tint = if (selected) AppPrimary.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.18f),
            )
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                } else if (expressive) {
                    MaterialTheme.colorScheme.outlineVariant
                } else {
                    AppPalette.surface3
                },
                shape = shape,
            )
            .bouncyClickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavStylePreview(style)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                style.label,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) MaterialTheme.colorScheme.primary else AppPalette.text,
            )
            Spacer(Modifier.height(2.dp))
            Text(style.desc, style = MaterialTheme.typography.bodySmall, color = AppPalette.muted)
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else AppPalette.muted,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 明暗模式的一个选项（分段列表样式） */
@Composable
private fun ThemeModeOption(
    mode: ThemeMode,
    index: Int,
    count: Int,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = segmentShape(index, count, outer = 28.dp, inner = 8.dp)
    val expressive = LocalIsExpressive.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(
                shape = shape,
                fallback = if (selected) AppPrimary.copy(alpha = 0.10f) else AppPalette.surface2,
                tint = if (selected) AppPrimary.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.18f),
            )
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                } else if (expressive) {
                    MaterialTheme.colorScheme.outlineVariant
                } else {
                    AppPalette.surface3
                },
                shape = shape,
            )
            .bouncyClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            mode.label,
            fontWeight = FontWeight.SemiBold,
            color = when {
                !enabled -> AppPalette.muted
                selected -> MaterialTheme.colorScheme.primary
                else -> AppPalette.text
            },
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = when {
                !enabled -> AppPalette.muted.copy(alpha = 0.5f)
                selected -> MaterialTheme.colorScheme.primary
                else -> AppPalette.muted
            },
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 一张小示意图，直观看出三种样式的差别 */
@Composable
private fun NavStylePreview(style: NavStyle) {
    val shape = when (style) {
        NavStyle.CLASSIC -> RoundedCornerShape(6.dp)
        NavStyle.LIQUID_GLASS -> RoundedCornerShape(14.dp)
        // Expressive：整条变胶囊
        NavStyle.M3_EXPRESSIVE -> RoundedCornerShape(percent = 50)
    }
    Box(
        modifier = Modifier
            .size(width = 64.dp, height = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF2B2B33), Color(0xFF141419)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 5.dp)
                .clip(shape)
                .then(
                    when (style) {
                        NavStyle.CLASSIC ->
                            Modifier.background(Color(0xFF2A2A2A))
                        NavStyle.LIQUID_GLASS ->
                            Modifier
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.22f),
                                            Color.White.copy(alpha = 0.06f),
                                        ),
                                    ),
                                )
                                .border(
                                    0.8.dp,
                                    Color.White.copy(alpha = 0.35f),
                                    shape,
                                )
                        NavStyle.M3_EXPRESSIVE ->
                            Modifier
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF0EA5E9), Color(0xFF7C3AED)),
                                    ),
                                )
                                .border(0.8.dp, Color.White.copy(alpha = 0.30f), shape)
                    },
                )
                .padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { i ->
                Box(
                    modifier = Modifier
                        .size(if (i == 0) 8.dp else 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (i == 0) AppPrimary else AppPalette.muted.copy(alpha = 0.55f)),
                )
            }
        }
    }
}
