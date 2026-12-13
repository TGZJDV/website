package com.tgzjdv.music.ui.screens

import android.app.Activity
import com.tgzjdv.music.data.LyricsPrefs
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.runtime.collectAsState
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Palette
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.geometry.Size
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
import kotlin.math.sin
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.runtime.mutableIntStateOf
import com.tgzjdv.music.playback.AudioSpectrum

// ============================================================
//  歌词配色（沉浸模式专用，存 SharedPreferences）
// ============================================================
enum class LyricColorPreset(val label: String, val colors: List<Color>) {
    PINK_PURPLE(
        "粉紫青",
        listOf(Color(0xFFFF7BC6), Color(0xFFB388FF), Color(0xFF66E6FF)),
    ),
    SUNSET(
        "晚霞橙",
        listOf(Color(0xFFFFB74D), Color(0xFFFF7043), Color(0xFFFF5C8A)),
    ),
    MINT(
        "薄荷青",
        listOf(Color(0xFF7CFFB2), Color(0xFF4DD0E1), Color(0xFF3D8BFF)),
    ),
    BLUE_VIOLET(
        "蓝紫",
        listOf(Color(0xFF64B5F6), Color(0xFF7C4DFF), Color(0xFFE040FB)),
    ),
    WHITE(
        "纯白",
        listOf(Color.White, Color(0xFFE8F0FF)),
    ),
    GOLD(
        "流光金",
        listOf(Color(0xFFFFF176), Color(0xFFFFC107), Color(0xFFFF9800)),
    ),

    /** 跟随封面动态取色（实际颜色运行时用 k-means 从封面算，这里只是兜底） */
    COVER(
        "封面取色",
        listOf(Color(0xFFFF7BC6), Color(0xFFB388FF), Color(0xFF66E6FF)),
    );

    companion object {
        fun fromName(name: String?): LyricColorPreset =
            entries.firstOrNull { it.name == name } ?: PINK_PURPLE
    }
}

private const val LYRIC_PREF = "immersive_lyrics"
private const val KEY_COLOR_PRESET = "color_preset"

private fun readColorPreset(context: Context): LyricColorPreset =
    LyricColorPreset.fromName(
        context.getSharedPreferences(LYRIC_PREF, Context.MODE_PRIVATE)
            .getString(KEY_COLOR_PRESET, null)
    )

private fun saveColorPreset(context: Context, preset: LyricColorPreset) {
    context.getSharedPreferences(LYRIC_PREF, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_COLOR_PRESET, preset.name)
        .apply()
}

/**
 * 横屏沉浸歌词模式。
 *
 * 设计参考（**只借思路，不使用 Folia 的任何代码** —— 它是 AGPL-3.0）：
 *   排版与动画分离（文本只排一次，每帧只裁剪绘制）、只有当前行活跃、
 *   以当前行为锚点缓动居中、封面模糊作氛围背景、底部可视化。
 *
 * 交互：
 *   - 左栏：封面 + 歌名 + 进度 + 播放控制
 *   - 右栏：沉浸歌词（当前行彩色渐变逐字推进；非当前行压暗）
 *   - 右上：调色板按钮 → 选歌词配色（6 种，含渐变，持久化）
 *   - 底部：**光晕频谱条**（跟随播放/暂停起伏，颜色跟配色走）
 *   - 点击空白：隐藏/显示控制；✕ 退出并恢复竖屏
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
    /** 歌词是否还在加载（用于区分「加载中」和「真的没有歌词」） */
    loading: Boolean = false,
    onExit: () -> Unit,
) {
    val listState = rememberLazyListState()
    // 换歌/换歌词时滚回顶部，避免停留在上一首的位置
    LaunchedEffect(lines) { runCatching { listState.scrollToItem(0) } }
    var controlsVisible by remember { mutableStateOf(true) }
    val isExpressive = LocalIsExpressive.current
    // 循环模式来自全局播放状态（沉浸页不直接持有播放器）
    val playerState by PlayerManager.state.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    var preset by remember { mutableStateOf(readColorPreset(context)) }
    var showColorPanel by remember { mutableStateOf(false) }

    // ---- 真频谱（Visualizer 需要 RECORD_AUDIO）：进入时申请/开启，退出释放 ----
    val spectrumPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> AudioSpectrum.setEnabled(granted) }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            AudioSpectrum.setEnabled(true)
        } else {
            spectrumPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    DisposableEffect(Unit) {
        onDispose { AudioSpectrum.setEnabled(false) }
    }

    // ⚠️ 关键补丁：Activity 的 enableEdgeToEdge()/系统在旋转后会**重新写回**
    //    LIGHT_STATUS_BAR 等窗口标记，导致我们设的「深色系统栏 + 隐藏系统栏」被覆盖，
    //    横屏左侧那条白（状态栏窗口，84px）就会一直保留。这里连续抢几轮，稳定为止。
    LaunchedEffect(Unit) {
        val activity = context.findActivity() ?: return@LaunchedEffect
        val window = activity.window ?: return@LaunchedEffect
        val wic = WindowInsetsControllerCompat(window, window.decorView)
        repeat(10) {
            wic.isAppearanceLightStatusBars = false
            wic.isAppearanceLightNavigationBars = false
            wic.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            wic.hide(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            run {
                window.decorView.systemUiVisibility = (
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                        or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    )
            }
            kotlinx.coroutines.delay(120)
        }
    }

    // ---- 横屏 + 全屏：锁横屏、隐藏系统栏、允许画进刘海区 ----
    // ⚠️ 绝对不要动 WindowCompat.setDecorFitsSystemWindows：
    //    整个 App 是 enableEdgeToEdge()（decorFits=false）的，
    //    这里改成 true 再改回去会把竖屏页面的 insets 搞坏（页面被顶下去/右移）。
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window
        val previousOrientation = activity?.requestedOrientation
        val previousCutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window?.attributes?.layoutInDisplayCutoutMode
        } else null

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window?.attributes = window.attributes.apply {
                // 横屏时刘海/状态栏在**左侧**，SHORT_EDGES 不够，30+ 用 ALWAYS
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        // 部分 OEM（vivo/OPPO）只认 FLAG_LAYOUT_NO_LIMITS + 传统 systemUiVisibility
        window?.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        @Suppress("DEPRECATION")
        run {
            view.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        // ⚠️ 白条根因：enableEdgeToEdge() 按浅色主题给系统栏铺了一层浅色遮罩
        //    （dumpsys 里 vsysui=LIGHT_STATUS_BAR，mAppBounds 左侧被切掉 80px）。
        //    横屏时状态栏在左侧 → 那条白就是遮罩。这里强制深色外观，遮罩变黑/透明。
        // 横屏时系统把状态栏放在**左侧**（dumpsys: mAppBounds=Rect(80,0-2400,1080)），
        // 这块是 SystemUI 画的，App 覆盖不到 → 只能把系统栏颜色直接设成黑色。
        @Suppress("DEPRECATION")
        val prevStatusColor = window?.statusBarColor
        @Suppress("DEPRECATION")
        val prevNavColor = window?.navigationBarColor
        @Suppress("DEPRECATION")
        run {
            window?.statusBarColor = AndroidColor.BLACK
            window?.navigationBarColor = AndroidColor.BLACK
        }

        val prevLightStatus = controller?.isAppearanceLightStatusBars
        val prevLightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            run {
                if (prevStatusColor != null) window?.statusBarColor = prevStatusColor
                if (prevNavColor != null) window?.navigationBarColor = prevNavColor
            }
            if (prevLightStatus != null) controller.isAppearanceLightStatusBars = prevLightStatus
            if (prevLightNav != null) controller.isAppearanceLightNavigationBars = prevLightNav
            window?.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            @Suppress("DEPRECATION")
            run { view.systemUiVisibility = 0 }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && previousCutout != null) {
                window?.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = previousCutout
                }
            }
            activity?.requestedOrientation =
                previousOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // ---- 帧级插值位置（进度 500ms 轮询）----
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
            ) {
                // 点空白：先关配色面板，再切控制区
                if (showColorPanel) showColorPanel = false else controlsVisible = !controlsVisible
            },
    ) {

        // ---------- 背景：封面模糊 + 暗色氛围 ----------
        val bgCover = ApiClient.coverUrl(song)
        var coverColors by remember { mutableStateOf<List<Color>>(emptyList()) }
        LaunchedEffect(bgCover) {
            if (!bgCover.isNullOrBlank()) coverColors = extractCoverColors(context, bgCover)
        }
        // 「封面取色」这一档：用从封面 k-means 出来的颜色做歌词渐变
        val lyricColors = if (preset == LyricColorPreset.COVER && coverColors.size >= 2) {
            coverColors
        } else {
            preset.colors
        }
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

        // ---------- 频谱层：放在封面/遮罩之后、内容之前 → 才看得见且不挡控件 ----------
        BackgroundSpectrum(
            playing = isPlaying,
            colors = lyricColors,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(180.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 36.dp, end = 32.dp, top = 6.dp, bottom = 24.dp),
        ) {
            // ---------- 左栏 ----------
            Column(
                modifier = Modifier.fillMaxHeight().width(300.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SongCover(song = song, size = 178.dp, corner = if (isExpressive) 28.dp else 16.dp)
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
                // 进度条下方的时间（当前 / 总时长）
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        formatClock(pos),
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        formatClock(total),
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { PlayerManager.prev() }) {
                        Icon(Icons.Rounded.SkipPrevious, "上一首", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(32.dp))
                    }
                    IconButton(onClick = { PlayerManager.toggle() }) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(42.dp),
                        )
                    }
                    IconButton(onClick = { PlayerManager.next() }) {
                        Icon(Icons.Rounded.SkipNext, "下一首", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(32.dp))
                    }
                    // 循环模式：关 → 列表循环 → 单曲循环
                    val repeatActive = playerState.repeatMode != androidx.media3.common.Player.REPEAT_MODE_OFF
                    IconButton(onClick = { PlayerManager.cycleRepeatMode() }) {
                        Icon(
                            if (playerState.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE) {
                                Icons.Rounded.RepeatOne
                            } else {
                                Icons.Rounded.Repeat
                            },
                            contentDescription = when (playerState.repeatMode) {
                                androidx.media3.common.Player.REPEAT_MODE_ONE -> "单曲循环"
                                androidx.media3.common.Player.REPEAT_MODE_ALL -> "列表循环"
                                else -> "循环已关闭"
                            },
                            tint = if (repeatActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.width(24.dp))

            // ---------- 右栏：沉浸歌词 ----------
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                if (lines.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            when {
                                loading -> "歌词加载中…"
                                timed -> "暂无歌词"
                                else -> "这首歌没有时间轴歌词"
                            },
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
                        item { Spacer(Modifier.height(150.dp)) }
                        items(lines.size) { i ->
                            val lineStart = lines[i].timeMs
                            // 同竖屏：下一句 5 秒内用下一句开始，否则只用 5 秒
                            val nextStart = lines.getOrNull(i + 1)?.timeMs
                            val fiveSec = lineStart + 5_000L
                            val lineEndMs = when {
                                nextStart != null && nextStart > lineStart && nextStart - lineStart <= 5_000L -> nextStart
                                else -> fiveSec
                            }
                            ImmersiveLyricLine(
                                line = lines[i],
                                active = i == lineIndex,
                                positionProvider = { smoothPos },
                                colors = lyricColors,
                                lineEndMs = lineEndMs,
                            )
                        }
                        item { Spacer(Modifier.height(150.dp)) }
                    }
                }

                // 右上：垂直排列 —— 关闭（最上）/ 译文（有译文才出现）/ 调色板
                if (controlsVisible) {
                    val hasTranslation = lines.any { !it.translation.isNullOrBlank() }
                    Column(
                        modifier = Modifier.align(Alignment.TopEnd),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = onExit,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color.Black.copy(alpha = 0.35f)),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "退出沉浸歌词", tint = Color.White)
                        }
                        if (hasTranslation) {
                            IconButton(
                                onClick = { LyricsPrefs.toggleTranslation() },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.Black.copy(alpha = 0.35f)),
                            ) {
                                Icon(
                                    Icons.Rounded.Translate,
                                    contentDescription = if (LyricsPrefs.showTranslation) "隐藏译文" else "显示译文",
                                    tint = if (LyricsPrefs.showTranslation) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        Color.White.copy(alpha = 0.6f)
                                    },
                                )
                            }
                        }
                        IconButton(
                            onClick = { showColorPanel = !showColorPanel },
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color.Black.copy(alpha = 0.35f)),
                        ) {
                            Icon(Icons.Rounded.Palette, contentDescription = "歌词配色", tint = Color.White)
                        }
                    }
                }

                // 配色面板
                if (showColorPanel) {
                    FlowRow(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 168.dp, end = 4.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LyricColorPreset.entries.forEach { option ->
                            val selected = option == preset
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (selected) Color.White.copy(alpha = 0.22f)
                                        else Color.White.copy(alpha = 0.06f)
                                    )
                                    .clickable {
                                        preset = option
                                        saveColorPreset(context, option)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 26.dp, height = 12.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Brush.horizontalGradient(option.colors)),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    option.label,
                                    color = if (selected) Color.White else Color.White.copy(alpha = 0.75f),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================
//  沉浸歌词行：彩色渐变逐字推进（无上下错位）
// ============================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImmersiveLyricLine(
    line: LrcLine,
    active: Boolean,
    positionProvider: () -> Long,
    colors: List<Color>,
    lineEndMs: Long,
) {
    val words = line.words
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current

    // 译文：翻译歌词已合并进 line.translation；开关 LyricsPrefs 对沉浸页同样生效
    val translation = line.translation?.takeIf { LyricsPrefs.showTranslation && it.isNotBlank() }

    if (!active || words.isEmpty()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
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
        if (translation != null) {
            Text(
                text = translation,
                color = Color.White.copy(alpha = if (active) 0.8f else 0.35f),
                style = if (active) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        }
        return
    }

    val style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
    val wordLayouts = remember(words) {
        words.map { w -> measurer.measure(AnnotatedString(w.text), style) }
    }
    val brushColors = remember(colors) { colors }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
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
                modifier = Modifier.size(width = wDp, height = hDp),
            ) {
                val pos = positionProvider()
                val startMs = word.timeMs
                // 最后一个词用「行结束时间」当终点，避免一到就 100%（半秒唱完的 bug）
                val endMs = if (index + 1 < words.size) words[index + 1].timeMs else lineEndMs
                val fraction = when {
                    endMs <= startMs -> if (pos >= startMs) 1f else 0f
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
                                    colors = brushColors,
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
    if (translation != null) {
        Text(
            text = translation,
            color = Color.White.copy(alpha = 0.8f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        )
    }
    }
}

// ============================================================
//  背景光晕频谱（真 FFT，藏在内容背后）
// ============================================================
//  - 数据来自 AudioSpectrum（PlaybackService 里的 ExoPlayer audioSessionId + Visualizer）
//  - 视觉：细条 + 大半径模糊(blur) + 低透明度 → "晕染在背景里"，不抢内容、不挡控件
//  - 上方叠一层黑色渐隐，让频谱向上自然溶解进背景
//  - 未授权/无数据时回退为极轻的缓慢起伏（不假装是频谱，幅度压得很低）
@Composable
private fun BackgroundSpectrum(
    playing: Boolean,
    colors: List<Color>,
    modifier: Modifier = Modifier,
) {
    val barCount = 72
    val smoothed = remember { FloatArray(barCount) }
    var frame by remember { mutableIntStateOf(0) }
    val phase = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last == 0L) last = now
                phase.floatValue += (now - last) / 1_000_000_000f
                last = now
                val raw = AudioSpectrum.snapshot()
                val hasReal = raw.isNotEmpty() && playing
                for (i in 0 until barCount) {
                    val target = if (hasReal) {
                        // 对数取 bin：低频占更多条，符合听感
                        val norm = i.toFloat() / (barCount - 1)
                        val binF = (Math.pow(norm.toDouble(), 2.2) * (raw.size - 1)).toInt()
                        val v = raw.getOrElse(binF) { 0f }
                        (v * 2.2f).coerceIn(0f, 1f)
                    } else {
                        // 无数据：极轻的呼吸感（不冒充频谱，幅度很小）
                        val s = 0.5f + 0.5f * sin(phase.floatValue * 0.8f + i * 0.35f)
                        if (playing) s * 0.16f else 0f
                    }
                    // 平滑跟随（上升快、下落慢，像真的电平表）
                    val cur = smoothed[i]
                    smoothed[i] = if (target > cur) cur + (target - cur) * 0.55f
                    else cur + (target - cur) * 0.12f
                }
                frame++
            }
        }
    }

    // 关键：blur 到很大半径 + 低 alpha，做出"晕染在背景里"的观感
    Canvas(
        modifier = modifier
            .alpha(0.85f)
            .blur(14.dp),
    ) {
        @Suppress("UNUSED_EXPRESSION")
        frame // 读 state → 每帧重绘（但只重绘这一层，不重组）
        val n = barCount
        val barW = size.width / (n * 2.2f)
        val gap = (size.width - barW * n) / (n + 1)
        val maxH = size.height
        for (i in 0 until n) {
            val v = smoothed[i].coerceIn(0f, 1f)
            val h = (maxH * (0.04f + 0.96f * v)).coerceAtLeast(1.5f)
            val x = gap + i * (barW + gap)
            val c = lerpColor(colors, i.toFloat() / (n - 1) * (colors.size - 1))
            // 外层：宽而淡 → 晕染光晕（同样竖向渐变）
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(c.copy(alpha = 0f), c.copy(alpha = 0.26f)),
                    startY = maxH - h,
                    endY = maxH,
                ),
                topLeft = Offset(x - barW * 0.9f, maxH - h),
                size = Size(barW * 2.8f, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW * 1.4f),
            )
            // 内层：细而实，但竖向渐变（顶部透明 → 底部实）→ 自然溶解，不需要黑色底板
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(c.copy(alpha = 0f), c.copy(alpha = 0.9f)),
                    startY = maxH - h,
                    endY = maxH,
                ),
                topLeft = Offset(x, maxH - h),
                size = Size(barW, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW),
            )
        }
        // 注意：这里**不能**再画整块黑色渐隐（那会形成一条黑色底板）。
        // 溶解感由每根条自身的竖向渐变实现（底部实、顶部透明）。
    }
}
/** 在色带里按 float 索引插值取色 */
private fun lerpColor(colors: List<Color>, index: Float): Color {
    if (colors.isEmpty()) return Color.White
    if (colors.size == 1) return colors[0]
    val clamped = index.coerceIn(0f, (colors.size - 1).toFloat())
    val i = clamped.toInt().coerceAtMost(colors.size - 2)
    val f = clamped - i
    val a = colors[i]
    val b = colors[i + 1]
    return Color(
        red = a.red + (b.red - a.red) * f,
        green = a.green + (b.green - a.green) * f,
        blue = a.blue + (b.blue - a.blue) * f,
        alpha = a.alpha + (b.alpha - a.alpha) * f,
    )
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
/** 毫秒 → m:ss */
private fun formatClock(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
}

/**
 * 从封面图里取主色调（简易 k-means，3 个簇），用于「封面取色」配色。
 * 失败返回空列表（调用方回退到默认配色）。
 */
private suspend fun extractCoverColors(context: Context, url: String): List<Color> = runCatching {
    // 直接拉封面字节并解码（比走 Coil 的 Drawable 转换简单可靠），IO 线程执行
    val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            val bytes = conn.inputStream.use { it.readBytes() }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    } ?: return@runCatching emptyList<Color>()

    data class P(val r: Int, val g: Int, val b: Int)
    val pts = ArrayList<P>(800)
    for (y in 0 until bmp.height step 2) {
        for (x in 0 until bmp.width step 2) {
            val c = bmp.getPixel(x, y)
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            if (lum in 40..230) pts.add(P(r, g, b))
        }
    }
    if (pts.size < 24) return@runCatching emptyList<Color>()

    var centers = listOf(pts[0], pts[pts.size / 2], pts[pts.size - 1])
    repeat(6) {
        val buckets = Array(3) { ArrayList<P>() }
        for (p in pts) {
            var best = 0
            var bestD = Int.MAX_VALUE
            centers.forEachIndexed { i, s ->
                val d = (p.r - s.r) * (p.r - s.r) + (p.g - s.g) * (p.g - s.g) + (p.b - s.b) * (p.b - s.b)
                if (d < bestD) { bestD = d; best = i }
            }
            buckets[best].add(p)
        }
        centers = buckets.mapIndexed { i, bucket ->
            if (bucket.isEmpty()) centers[i]
            else P(bucket.sumOf { it.r } / bucket.size, bucket.sumOf { it.g } / bucket.size, bucket.sumOf { it.b } / bucket.size)
        }
    }
    // 按「更亮更彩」排序，保证渐变的层次
    centers.sortedByDescending { (it.r * 299 + it.g * 587 + it.b * 114) / 1000 }
        .map { Color(it.r, it.g, it.b) }
}.getOrElse { emptyList() }