package com.tgzjdv.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tgzjdv.music.data.LyricCandidate
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.appCardShape
import com.tgzjdv.music.ui.theme.AppPalette

/** 歌词来源的中文标签（与服务端 `source` 取值一一对应） */
fun lyricSourceLabel(source: String): String = when (source) {
    "embedded" -> "内嵌"
    "netease" -> "网易云"
    "netease-translation" -> "网易云·翻译"
    "stored" -> "当前使用"
    else -> source
}

/**
 * 面板列表项：候选 + 预计算的标签/行数/逐字标记。
 *
 * 行数、「是否逐字」都在「拿到接口响应时」算一次而不是在组合里算 ——
 * 歌词文本可能几十 KB，放进 @Composable 里每次重组都扫一遍会卡。
 */
data class LyricCandidateUi(
    val candidate: LyricCandidate,
    val label: String,
    val lineCount: Int,
    /** true = 逐字（Enhanced LRC），false = 逐行 */
    val wordByWord: Boolean,
)

/**
 * 歌词来源面板（内联展开，不用 Dialog/ModalBottomSheet —— 跨 window 采样玻璃会画错/崩）。
 *
 * 只负责展示 + 回调；候选数据的加载、预览态、保存都在播放页里管理。
 */
@Composable
fun LyricSourcePanel(
    candidates: List<LyricCandidateUi>,
    /** 融合入口：同时存在「逐字原文」和「翻译」候选时可用 */
    onFuse: ((word: LyricCandidate, translation: LyricCandidate) -> Unit)? = null,
    loading: Boolean,
    error: String?,
    previewingId: String?,
    onSelect: (LyricCandidate) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glassPanel(appCardShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "歌词来源",
                color = AppPalette.text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onClose,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            ) {
                Text("收起", color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
            }
        }

        when {
            loading -> {
                Spacer(Modifier.height(6.dp))
                Text(
                    "正在获取歌词来源…",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            error != null -> {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("重试", color = AppPrimary, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            candidates.isEmpty() -> {
                Spacer(Modifier.height(6.dp))
                Text(
                    "没有可用的歌词来源",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            else -> Column(
                modifier = Modifier
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                // 「融合逐字原文 + 逐行翻译」：两个候选各取所需，本地拼一份
                if (onFuse != null) {
                    val wordCand = candidates.firstOrNull { it.wordByWord }
                    val transCand = candidates.firstOrNull { it.candidate.source == "netease-translation" }
                    if (wordCand != null && transCand != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                                .clickable { onFuse(wordCand.candidate, transCand.candidate) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(
                                "融合：逐字原文 + 逐行翻译",
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "逐字取「${wordCand.label}」，译文取「${transCand.label}」",
                                color = AppPalette.muted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                candidates.forEach { item ->
                    LyricCandidateRow(
                        item = item,
                        previewing = item.candidate.id == previewingId,
                        onClick = { onSelect(item.candidate) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricCandidateRow(
    item: LyricCandidateUi,
    previewing: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SourceBadge(item.label)
                Spacer(Modifier.width(4.dp))
                TypeBadge(wordByWord = item.wordByWord)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = item.candidate.title,
                    color = if (previewing) AppPrimary else AppPalette.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            item.candidate.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Text(
                text = "${if (item.candidate.synced) "带时间轴" else "纯文本"} · ${item.lineCount} 行",
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (previewing) {
            Spacer(Modifier.width(6.dp))
            Text("预览中", color = AppPrimary, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SourceBadge(text: String) {
    Text(
        text = text,
        color = AppPrimary,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(AppPrimary.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** 「逐字 / 逐行」标签：逐字用主色，逐行用弱化色 */
@Composable
private fun TypeBadge(wordByWord: Boolean) {
    val color = if (wordByWord) AppPrimary else AppPalette.muted
    Text(
        text = if (wordByWord) "逐字" else "逐行",
        color = color,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = if (wordByWord) 0.16f else 0.10f))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * 预览态提示条：显示「预览中：来源」+ 返回按钮；管理员多一个「保存到服务器」。
 *
 * @param truncatedNote 行数被截断时的说明，例如「共 1200 行，仅预览前 500 行」
 */
@Composable
fun LyricPreviewBar(
    sourceLabel: String,
    timed: Boolean,
    isAdmin: Boolean,
    saving: Boolean,
    truncatedNote: String?,
    onBackToCurrent: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glassPanel(appCardShape(16.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "预览中：$sourceLabel",
                color = AppPrimary,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onBackToCurrent,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            ) {
                Text("返回当前歌词", color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = buildString {
                    append(if (timed) "带时间轴" else "纯文本")
                    if (!truncatedNote.isNullOrBlank()) append(" · ").append(truncatedNote)
                },
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isAdmin) {
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onSave,
                    enabled = !saving,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("保存到服务器", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
