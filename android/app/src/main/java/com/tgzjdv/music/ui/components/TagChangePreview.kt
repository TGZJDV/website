package com.tgzjdv.music.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.tgzjdv.music.ui.theme.AppMuted
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.AppSurface2
import com.tgzjdv.music.ui.theme.AppSurface3
import com.tgzjdv.music.ui.theme.AppText

/**
 * 预览用的一行「字段变更」。
 *
 * @param label 字段名（标题/歌手/流派…）
 * @param current 服务端当前值
 * @param next 应用后的新值；null/空 = 解析或候选里没有值，没法改
 * @param applied 用户是否勾选了要应用该字段
 */
data class TagPreviewField(
    val label: String,
    val current: String,
    val next: String?,
    val applied: Boolean,
) {
    /** 勾选且确实会改变值（新旧相同不算改动） */
    fun countsAsChange(): Boolean {
        val target = next?.trim().orEmpty()
        return applied && target.isNotEmpty() && target != current.trim()
    }
}

/**
 * 标签工具「应用前效果预览」卡片。
 *
 * 本地解析 / 网易云搜索两个 Tab 共用：数据来源不同（parsed 的 coverUrl / 候选的 coverUrl），
 * 展示逻辑完全一致。纯展示组件 + 内嵌 AppSurface2 次级卡片，不用 Dialog / ModalBottomSheet
 * （跨 window 采样玻璃层会画错/崩）。
 *
 * @param currentCoverUrl 当前封面地址（带 ?v= 缓存戳）
 * @param nextCoverUrl 应用后的新封面地址；null = 没有可预览的新图
 * @param coverApplied 是否勾选了「封面」字段
 * @param coverUnchanged 明确知道新旧封面 key 相同（此时右上角打「无变化」）
 * @param fields 标题/歌手/流派等文字字段的对照
 */
@Composable
fun TagEffectPreview(
    currentCoverUrl: String?,
    nextCoverUrl: String?,
    coverApplied: Boolean,
    fields: List<TagPreviewField>,
    modifier: Modifier = Modifier,
    coverUnchanged: Boolean = false,
) {
    val newUrl = nextCoverUrl?.takeIf { coverApplied && it.isNotBlank() }
    val noChange = coverApplied && (coverUnchanged || (newUrl != null && currentCoverUrl != null && newUrl == currentCoverUrl))

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AppSurface2.copy(alpha = 0.92f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = "应用前预览",
            color = AppMuted,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))

        // 封面左右对比：当前 → 应用后
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverCompareCell(
                url = currentCoverUrl,
                label = "当前封面",
                placeholder = "无封面",
                dimmed = false,
                badge = null,
            )
            Text(
                text = "→",
                color = AppMuted,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            CoverCompareCell(
                url = newUrl,
                label = "应用后",
                placeholder = if (coverApplied) "新封面" else "不修改",
                dimmed = newUrl == null,
                badge = if (noChange) "无变化" else null,
            )
        }

        Spacer(Modifier.height(10.dp))

        // 字段对照：当前值（灰）→ 新值（主色粗体）
        fields.forEach { field ->
            PreviewFieldRow(field)
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** 封面单侧：100dp 圆角方图；无图时音符占位（dimmed = 未勾选/无新封面） */
@Composable
private fun CoverCompareCell(
    url: String?,
    label: String,
    placeholder: String,
    dimmed: Boolean,
    badge: String?,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(100.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(AppSurface3),
            contentAlignment = Alignment.Center,
        ) {
            if (url != null) {
                AsyncImage(
                    model = url,
                    contentDescription = label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (dimmed) 0.45f else 1f),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.alpha(0.45f),
                ) {
                    Text("♪", color = AppMuted, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = placeholder,
                        color = AppMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
            if (badge != null) {
                Text(
                    text = badge,
                    color = AppText,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(label, color = AppMuted, style = MaterialTheme.typography.labelSmall)
    }
}

/** 一行字段对照：字段名 | 当前值（灰） | → | 新值（主色粗体 / 保持不变 / 相同） */
@Composable
private fun PreviewFieldRow(field: TagPreviewField) {
    val target = field.next?.trim().takeIf { !it.isNullOrEmpty() }
    val same = target != null && target == field.current.trim()

    val nextText: String
    val nextColor: Color
    val nextBold: Boolean
    when {
        !field.applied || target == null -> {
            nextText = "保持不变"
            nextColor = AppMuted
            nextBold = false
        }

        same -> {
            nextText = "相同"
            nextColor = AppMuted
            nextBold = false
        }

        else -> {
            nextText = target
            nextColor = AppPrimary
            nextBold = true
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = field.label,
            color = AppMuted,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(36.dp),
        )
        Text(
            text = field.current.ifBlank { "（空）" },
            color = AppMuted,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "→",
            color = AppMuted.copy(alpha = 0.7f),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Text(
            text = nextText,
            color = nextColor,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (nextBold) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
