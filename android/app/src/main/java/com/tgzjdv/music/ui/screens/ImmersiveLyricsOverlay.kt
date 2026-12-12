package com.tgzjdv.music.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import com.tgzjdv.music.data.Song
import com.tgzjdv.music.playback.LrcLine
import com.tgzjdv.music.playback.LrcParser
import com.tgzjdv.music.playback.PlayerManager
import com.tgzjdv.music.ui.components.SongCover
import com.tgzjdv.music.ui.theme.AppPalette
import com.tgzjdv.music.ui.theme.LocalIsExpressive
import com.tgzjdv.music.ui.theme.appCardShape
import androidx.compose.foundation.gestures.animateScrollBy

/**
 * 横屏沉浸歌词模式。
 *
 * 设计参考（思路借鉴，代码独立实现）：Folia 的沉浸歌词把「排版」和「动画」拆开 ——
 * 文本只排一次，每帧只做裁剪/位移/透明度；只有当前行是"活"的，上下行弱化。
 * 这里落地为：
 *   - 左栏：封面 + 歌名 + 进度 + 播放控制（窄，约占 34%）
 *   - 右栏：大字号歌词，逐行弱化/高亮，当前行做逐字卡拉OK + 平滑居中
 *   - 点击空白处：隐藏/显示控制区（沉浸）
 *   - 返回：退出沉浸并恢复竖屏
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ImmersiveLyricsOverlay(
    song: Song,
    lines: List<LrcLine>,
    timed: Boolean,
    positionMs: Long,
    isPlaying: Boolean,
    fallbackProgressMs: Long,
    durationMs: Long,
    onExit: () -> Unit,
) {
    val listState = rememberLazyListState()
    var controlsVisible by remember { mutableStateOf(true) }
    val isExpressive = LocalIsExpressive.current

    // ---- 横屏 + 全屏：进入时锁定横屏、隐藏系统栏；退出/销毁时恢复 ----
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val previousOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation =
                previousOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // ---- 帧级插值的位置（播放进度 500ms 轮询，直接用来算词内进度会一顿一顿） ----
    var smoothPos by remember { mutableLongStateOf(positionMs) }
    var anchorPos by remember { mutableLongStateOf(positionMs) }
    var anchorFrame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(positionMs) {
        anchorPos = positionMs
        anchorFrame = 0L
        smoothPos = positionMs
    }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            smoothPos = anchorPos
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos { now ->
                if (anchorFrame == 0L) anchorFrame = now
                smoothPos = anchorPos + ((now - anchorFrame) / 1_000_000L).coerceIn(0L, 700L)
            }
        }
    }
    val lineIndex by remember(lines, timed) {
        derivedStateOf { if (!timed) -1 else LrcParser.currentIndex(lines, smoothPos) }
    }

    // ---- 当前行居中：跟随换行平滑滚动 ----
    LaunchedEffect(lineIndex) {
        if (lineIndex >= 0) {
            val target = (lineIndex + 1).coerceAtMost(listState.layoutInfo.totalItemsCount - 1)
            runCatching {
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == target }
                if (item != null) {
                    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                    val itemCenter = item.offset + item.size / 2f
                    listState.animateScrollBy(
                        value = itemCenter - viewportCenter,
                        animationSpec = androidx.compose.animation.core.tween(360),
                    )
                } else {
                    listState.animateScrollToItem(target)
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceContainerLowest,
                        MaterialTheme.colorScheme.background,
                    )
                )
            )
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) { controlsVisible = !controlsVisible },
    ) {
        Row(modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 18.dp)) {
            // ---------- 左栏：封面 + 信息 + 控制 ----------
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(300.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SongCover(song = song, size = 190.dp, corner = if (isExpressive) 28.dp else 16.dp)
                Spacer(Modifier.height(14.dp))
                Text(
                    song.title,
                    color = AppPalette.text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    song.displayArtist,
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                val total = durationMs.coerceAtLeast(1L)
                val pos = if (isPlaying) smoothPos else fallbackProgressMs
                Slider(
                    value = pos.coerceIn(0L, total).toFloat(),
                    onValueChange = { PlayerManager.seekTo(it.toLong()) },
                    valueRange = 0f..total.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = AppPalette.surface3,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { PlayerManager.prev() }) {
                        Icon(Icons.Rounded.SkipPrevious, "上一首", tint = AppPalette.text)
                    }
                    IconButton(onClick = { PlayerManager.toggle() }) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (isPlaying) "暂停" else "播放",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    IconButton(onClick = { PlayerManager.next() }) {
                        Icon(Icons.Rounded.SkipNext, "下一首", tint = AppPalette.text)
                    }
                }
            }

            Spacer(Modifier.width(28.dp))

            // ---------- 右栏：沉浸歌词 ----------
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                if (lines.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (timed) "暂无歌词" else "这首歌没有时间轴歌词",
                            color = AppPalette.muted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        item { Spacer(Modifier.height(120.dp)) }
                        items(lines.size) { i ->
                            val active = i == lineIndex
                            LyricLineItem(
                                line = lines[i],
                                active = active,
                                positionProvider = { smoothPos },
                            )
                        }
                        item { Spacer(Modifier.height(120.dp)) }
                    }
                }

                // 退出按钮（沉浸时随控制区一起隐藏）
                if (controlsVisible) {
                    IconButton(
                        onClick = onExit,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(50))
                            .background(AppPalette.surface2.copy(alpha = 0.75f)),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "退出沉浸歌词", tint = AppPalette.text)
                    }
                }

                if (controlsVisible) {
                    Text(
                        "点击空白处隐藏控制",
                        color = AppPalette.muted.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    )
                }
            }
        }
    }
}

/** 从 Context 里找 Activity（Compose 里 LocalContext 可能是 ContextWrapper） */
private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
