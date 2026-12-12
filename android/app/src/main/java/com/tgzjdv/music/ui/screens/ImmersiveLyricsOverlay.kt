package com.tgzjdv.music.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.Song
import com.tgzjdv.music.playback.LrcLine
import com.tgzjdv.music.playback.LrcParser
import com.tgzjdv.music.playback.PlayerManager
import com.tgzjdv.music.ui.components.SongCover
import com.tgzjdv.music.ui.theme.LocalIsExpressive

/**
 * 横屏沉浸歌词模式。
 *
 * 设计参考（**只借思路，不使用 Folia 的任何代码** —— 它是 AGPL-3.0）：
 *   Folia 的歌词引擎把「排版」和「动画」拆开：文本只排一次，每帧只做裁剪/位移/透明度；
 *   每行有独立进出场状态，只有当前行活跃；滚动以当前行为锚点缓动居中。
 *
 * 本实现的落地方式：
 *   - 左栏：封面 + 歌名 + 进度 + 播放控制（约 300dp）
 *   - 右栏：沉浸歌词 —— 当前行**词级错落漂浮** + **彩色渐变**逐字推进；非当前行缩小压暗
 *   - 背景：封面模糊 + 暗色氛围压暗（用封面本身调色，不加额外素材）
 *   - 点击空白：隐藏/显示控制区；✕ 退出并恢复竖屏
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

    // ---- 横屏 + 全屏：进入锁定横屏、隐藏系统栏；退出/销毁时恢复 ----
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

    // ---- 帧级插值位置（进度是 500ms 轮询，直接算词内进度会一顿一顿）----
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

    // ---- 当前行居中（平滑）----
    LaunchedEffect(lineIndex) {
        if (lineIndex < 0) return@LaunchedEffect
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { controlsVisible = !controlsVisible },
    ) {
        // ---------- 背景：封面模糊 + 暗色氛围 ----------
        val bgCover = ApiClient.coverUrl(song)
        if (bgCover != null) {
            AsyncImage(
                model = bgCover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(64.dp)
                    .alpha(0.5f),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.45f),
                            Color.Black.copy(alpha = 0.88f),
                        ),
                    )
                ),
        )

        Row(modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 18.dp)) {
            // ---------- 左栏 ----------
            Column(
                modifier = Modifier.fillMaxHeight().width(300.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SongCover(song = song, size = 190.dp, corner = if (isExpressive) 28.dp else 16.dp)
                Spacer(Modifier.height(14.dp))
                Text(
                    song.title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    song.displayArtist,
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                val total = durationMs.coerceAtLeast(1L)
                val pos = if (isPlaying) smoothPos else fallbackProgressMs
                Slider(
                    value = pos.coerceIn(0L, total).toFloat(),
                    onValueChange = { PlayerManager.seekTo(it.toLong()) },
                    valueRange = 0f..total.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { PlayerManager.prev() }) {
                        Icon(Icons.Rounded.SkipPrevious, "上一首", tint = Color.White.copy(alpha = 0.8f))
                    }
                    IconButton(onClick = { PlayerManager.toggle() }) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp),
                        )
                    }
                    IconButton(onClick = { PlayerManager.next() }) {
                        Icon(Icons.Rounded.SkipNext, "下一首", tint = Color.White.copy(alpha = 0.8f))
                    }
                }
            }

            Spacer(Modifier.width(24.dp))

            // ---------- 右栏：沉浸歌词 ----------
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                if (lines.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (timed) "暂无歌词" else "这首歌没有时间轴歌词",
                            color = Color.White.copy(alpha = 0.6f),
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
                        item { Spacer(Modifier.height(160.dp)) }
                        items(lines.size) { i ->
                            ImmersiveLyricLine(
                                line = lines[i],
                                active = i == lineIndex,
                                positionProvider = { smoothPos },
                            )
                        }
                        item { Spacer(Modifier.height(160.dp)) }
                    }
                }

                if (controlsVisible) {
                    IconButton(
                        onClick = onExit,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.35f)),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "退出沉浸歌词", tint = Color.White)
                    }
                }
                if (controlsVisible) {
                    Text(
                        "点击空白处隐藏控制",
                        color = Color.White.copy(alpha = 0.45f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    )
                }
            }
        }
    }
}

// ============================================================
//  沉浸歌词行：词级错落 + 彩色渐变推进
// ============================================================
private val IMMERSIVE_GRADIENT = listOf(
    Color(0xFFFF7BC6), // 粉
    Color(0xFFB388FF), // 紫
    Color(0xFF66E6FF), // 青
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImmersiveLyricLine(
    line: LrcLine,
    active: Boolean,
    positionProvider: () -> Long,
) {
    val words = line.words
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current

    // 非当前行 / 没有逐字信息：普通小字压暗（只有当前行"活"）
    if (!active || words.isEmpty()) {
        Text(
            text = line.text.ifBlank { "♪" },
            color = if (active) Color.White else Color.White.copy(alpha = 0.30f),
            style = if (active) {
                MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
            } else {
                MaterialTheme.typography.bodyLarge
            },
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = if (active) 10.dp else 5.dp),
        )
        return
    }

    val style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
    val wordLayouts = remember(words) {
        words.map { w -> measurer.measure(AnnotatedString(w.text), style) }
    }
    // 确定性错落：同一句每次渲染位置一致（不会抖）
    val offsets = remember(line.text, words.size) {
        List(words.size) { i ->
            val h = (line.text.hashCode() * 31 + i * 17)
            (h % 15) - 7
        }
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
    ) {
        words.forEachIndexed { index, word ->
            val layout = wordLayouts[index]
            val wDp = with(density) { layout.size.width.toDp() }
            val hDp = with(density) { layout.size.height.toDp() }
            Canvas(
                modifier = Modifier
                    .offset(y = offsets[index].dp)
                    .size(width = wDp, height = hDp),
            ) {
                val pos = positionProvider()
                val startMs = word.timeMs
                val endMs = if (index + 1 < words.size) words[index + 1].timeMs else Long.MAX_VALUE
                val fraction = when {
                    endMs == Long.MAX_VALUE || endMs <= startMs -> if (pos >= startMs) 1f else 0f
                    else -> ((pos - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
                }
                val into = ((pos - startMs) / 160f).coerceIn(0f, 1f)
                val leave = if (endMs == Long.MAX_VALUE) 0f else ((pos - endMs) / 200f).coerceIn(0f, 1f)
                val pop = into * (1f - leave)
                val wordScale = 1f + 0.18f * pop

                val w = size.width
                val h = size.height
                withTransform({
                    translate(w / 2f, h / 2f)
                    scale(wordScale, wordScale, pivot = Offset.Zero)
                    translate(-w / 2f, -h / 2f)
                }) {
                    drawText(layout, color = Color.White.copy(alpha = 0.32f))
                    if (fraction > 0f) {
                        clipRect(0f, 0f, w * fraction, h) {
                            drawText(
                                layout,
                                brush = Brush.linearGradient(
                                    colors = IMMERSIVE_GRADIENT,
                                    start = Offset(0f, 0f),
                                    end = Offset(w, h),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 从 Context 里找 Activity（LocalContext 可能是 ContextWrapper） */
private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
