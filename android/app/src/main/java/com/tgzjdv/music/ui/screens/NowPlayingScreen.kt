package com.tgzjdv.music.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.LyricCandidate
import com.tgzjdv.music.playback.LrcLine
import com.tgzjdv.music.playback.LrcParser
import com.tgzjdv.music.playback.LyricParseCache
import com.tgzjdv.music.playback.PlayerManager
import com.tgzjdv.music.playback.SleepTimerStore
import com.tgzjdv.music.session.AppSession
import com.tgzjdv.music.ui.components.GlassIconButton
import com.tgzjdv.music.ui.components.LyricCandidateUi
import com.tgzjdv.music.ui.components.LyricPreviewBar
import com.tgzjdv.music.ui.components.LyricSourcePanel
import com.tgzjdv.music.ui.components.SleepTimerPanel
import com.tgzjdv.music.ui.components.SongCover
import com.tgzjdv.music.ui.components.glassCircle
import com.tgzjdv.music.ui.components.glassPanel
import com.tgzjdv.music.ui.components.lyricSourceLabel
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.LocalGlassBackdrop
import com.tgzjdv.music.util.formatDurationMs
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.tgzjdv.music.ui.theme.appCardShape
import com.tgzjdv.music.ui.theme.AppPalette
import com.tgzjdv.music.ui.theme.LocalIsExpressive
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.gestures.animateScrollBy

/** 预览最多渲染多少行（歌词文本可能上千行，避免一次 compose 太多 Text） */
private const val MAX_LYRIC_PREVIEW_LINES = 500

/**
 * 歌词预览态：**只影响播放页 UI，不写服务器**。
 *
 * lines 在点选候选时解析并截断到 [MAX_LYRIC_PREVIEW_LINES] 一次算好，
 * 而不是每次重组（播放进度每 500ms 刷新）都重新解析几十 KB 文本。
 */
private data class LyricPreviewState(
    val candidateId: String,
    val sourceLabel: String,
    /** 候选原文，管理员「保存到服务器」时原样回传 */
    val raw: String,
    val timed: Boolean,
    val lines: List<LrcLine>,
    val totalLines: Int,
)

/** 全屏播放页：封面 + LRC 歌词同步 + 控制 */
@Composable
fun NowPlayingScreen(
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onEqualizer: () -> Unit = {},
) {
    val state by PlayerManager.state.collectAsState()
    val song = state.song
    val user by AppSession.user.collectAsState()
    // 睡眠定时器状态（到点暂停 / 播完本曲停止），挂在 PlayerManager 之外的独立 Store 上
    val sleepTimer by SleepTimerStore.state.collectAsState()
    // 面板内联在播放页里展开/收起；不用 ModalBottomSheet（跨 window 采样玻璃会画错/崩）
    var showSleepPanel by remember { mutableStateOf(false) }

    var lyrics by remember { mutableStateOf<List<LrcLine>>(emptyList()) }
    var lyricsLoading by remember { mutableStateOf(false) }
    // 歌词来源面板 / 预览态（纯 UI 层：预览不写服务器，切歌或保存后清空）
    var showLyricSources by remember { mutableStateOf(false) }
    var lyricCandidatesLoading by remember { mutableStateOf(false) }
    var lyricCandidates by remember { mutableStateOf<List<LyricCandidateUi>>(emptyList()) }
    var lyricCandidatesError by remember { mutableStateOf<String?>(null) }
    var lyricPreview by remember { mutableStateOf<LyricPreviewState?>(null) }
    var savingLyric by remember { mutableStateOf(false) }
    // 管理员保存成功后 +1，触发重新拉取服务器歌词
    var lyricReloadKey by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    // 收藏状态取自媒体元数据（PlayerManager 会根据元数据 RATING 同步），
    // 这样 App 内收藏 / 原子随身听收藏 / 切歌 三种情况都能自动一致
    val favorited = state.favorited
    val listState = rememberLazyListState()

    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // 加载歌词（切歌或管理员保存后 lyricReloadKey++ 会重跑）
    LaunchedEffect(song?.id, lyricReloadKey) {
        // 切歌 / 保存后重拉：预览态和候选列表都属于上一份歌词，全部作废
        lyricPreview = null
        showLyricSources = false
        lyricCandidates = emptyList()
        lyricCandidatesError = null
        val id = song?.id ?: run {
            lyrics = emptyList()
            return@LaunchedEffect
        }
        // 先把缓存歌词铺上，避免每次进播放页都空一下
        val cached = ApiClient.cachedLyrics(id)
        if (cached != null) {
            lyrics = LyricParseCache.parse("lyrics:$id", cached)
            lyricsLoading = false
        } else {
            lyrics = emptyList()
            lyricsLoading = true
        }
        runCatching { ApiClient.lyrics(id) }
            .onSuccess { lyrics = LyricParseCache.parse("lyrics:$id", it) }
        lyricsLoading = false
        if (user != null) {
            // 拉到真实收藏状态后写回元数据（随身听与 App 界面都据此刷新）
            runCatching { ApiClient.songDetail(id) }
                .onSuccess { PlayerManager.setFavorite(id, it.favorited) }
        }
    }

    if (song == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("当前没有正在播放的歌曲", color = AppPalette.muted)
            Spacer(Modifier.height(12.dp))
            Text("返回", color = AppPrimary, modifier = Modifier.clickable(onClick = onBack))
        }
        return
    }

    /** 拉取歌词候选来源（打开面板时调用；失败可重试） */
    fun openLyricSources() {
        val id = song.id
        showLyricSources = true
        // 服务端该接口要求登录：未登录直接给提示，别白跑一次 401
        if (user == null) {
            lyricCandidates = emptyList()
            lyricCandidatesError = "登录后才能切换歌词来源"
            return
        }
        scope.launch {
            lyricCandidatesLoading = true
            lyricCandidatesError = null
            runCatching { ApiClient.lyricCandidates(id) }
                .onSuccess { res ->
                    lyricCandidates = res.candidates.map { candidate ->
                        LyricCandidateUi(
                            candidate = candidate,
                            label = lyricSourceLabel(candidate.source),
                            // 行数只数一次：歌词文本可能几十 KB，别放进组合里反复算
                            lineCount = candidate.lrc.count { it == '\n' } + 1,
                            // 逐字标记：优先读服务端 type；旧后端没有该字段时按文本自判
                            wordByWord = when (candidate.type) {
                                "word" -> true
                                "line" -> false
                                else -> LrcParser.hasWordTags(candidate.lrc)
                            },
                        )
                    }
                    if (res.candidates.isEmpty()) lyricCandidatesError = "没有可用的歌词来源"
                }
                .onFailure { lyricCandidatesError = it.message }
            lyricCandidatesLoading = false
        }
    }

    /** 点选候选 → 进入预览（只改本地 state，不写服务器） */
    fun previewLyric(candidate: LyricCandidate) {
        // 解析结果按候选 id 缓存：预览里反复重组（进度每 500ms 刷新）不再重新 parse
        val parsed = LyricParseCache.parse("candidate:${song.id}:${candidate.id}", candidate.lrc)
        lyricPreview = LyricPreviewState(
            candidateId = candidate.id,
            sourceLabel = lyricSourceLabel(candidate.source),
            raw = candidate.lrc,
            timed = parsed.isNotEmpty() && LrcParser.isTimed(parsed),
            lines = parsed.take(MAX_LYRIC_PREVIEW_LINES),
            totalLines = parsed.size,
        )
        showLyricSources = false
        scope.launch { runCatching { listState.scrollToItem(0) } }
    }

    /** 管理员：把预览的歌词原文保存到服务器 → Toast + 退出预览 + 重拉歌词 */
    fun saveLyricPreview() {
        val preview = lyricPreview ?: return
        val id = song.id
        if (savingLyric) return
        scope.launch {
            savingLyric = true
            runCatching { ApiClient.adminSaveLyric(id, preview.raw) }
                .onSuccess {
                    Toast.makeText(context, "歌词已保存", Toast.LENGTH_SHORT).show()
                    lyricPreview = null
                    showLyricSources = false
                    lyricCandidates = emptyList()
                    // sendRaw 成功后清过 DataCache，重跑加载拿到的就是刚保存的歌词
                    lyricReloadKey++
                }
                .onFailure {
                    Toast.makeText(context, it.message ?: "保存失败", Toast.LENGTH_SHORT).show()
                }
            savingLyric = false
        }
    }

    // 预览态优先显示候选歌词；否则显示服务器当前歌词
    val displayLines = lyricPreview?.lines ?: lyrics
    val displayTimed = lyricPreview?.timed ?: (lyrics.isNotEmpty() && LrcParser.isTimed(lyrics))
    val lineIndex = if (displayTimed) LrcParser.currentIndex(displayLines, state.positionMs) else -1

    // 手动滚动歌词后暂停自动跟随，4 秒无操作再恢复（用 DragInteraction 区分「用户拖动」和程序滚动）
    var followPaused by remember { mutableStateOf(false) }
    var pauseTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                followPaused = true
                pauseTick++
            }
        }
    }
    LaunchedEffect(pauseTick) {
        if (followPaused) {
            delay(4000)
            followPaused = false
        }
    }

    LaunchedEffect(lineIndex, followPaused, displayTimed) {
        // +1：LazyColumn 第一项是顶部 40dp 占位
        if (!followPaused && lineIndex >= 0 && displayTimed) {
            runCatching {
                // ⚠️ 不能用 animateScrollToItem：它把目标项滚到**顶部**，而列表是垂直居中的，
                // 于是每换一句都会先顶一下（观感就是"卡一下"）。改成「平滑滚到视口正中」。
                val targetIndex = lineIndex + 1
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
                if (item != null) {
                    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                    val itemCenter = item.offset + item.size / 2f
                    listState.animateScrollBy(
                        value = itemCenter - viewportCenter,
                        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
                    )
                } else {
                    listState.animateScrollToItem(targetIndex)
                }
            }
        }
    }

    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val durationMs = state.durationMs.coerceAtLeast(1L)
    val progressValue = if (dragging) dragValue else state.positionMs.toFloat().coerceIn(0f, durationMs.toFloat())

    // 本页自己的玻璃采样层。⚠️ 必须在玻璃元素**外面**，否则自引用成环 → HWUI 栈溢出闪退
    val expressiveTheme = LocalIsExpressive.current
    val pageBackdrop = rememberLayerBackdrop()

    Box(modifier = Modifier.fillMaxSize()) {
        // ① 背景层：渐变 + 放大模糊的封面 —— 页内玻璃控件折射它。
        //    M3 Expressive：完全不用玻璃，直接铺官方背景色（避免残留模糊/折射观感）
        if (expressiveTheme) {
            Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        } else {
        Box(modifier = Modifier.fillMaxSize().layerBackdrop(pageBackdrop)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(listOf(AppPalette.surface2, AppPalette.surface, Color.Black)),
                    ),
            )
            val bgCover = ApiClient.coverUrl(song)
            if (bgCover != null) {
                AsyncImage(
                    model = bgCover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(80.dp)
                        .alpha(0.45f),
                )
            }
        }
        }

        // ② 前景：文字 + 歌词 + 控件（玻璃元素采 ①；Expressive 下 backdrop 传 null → 全部走 Material 材质）
        CompositionLocalProvider(LocalGlassBackdrop provides if (expressiveTheme) null else pageBackdrop) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
        // 顶栏
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (LocalIsExpressive.current) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                GlassIconButton(
                    icon = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "返回",
                    onClick = onBack,
                    tint = AppPalette.muted,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text("正在播放", color = if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.weight(1f))
            Text(song.genre, color = if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted, style = MaterialTheme.typography.bodySmall)
            // 睡眠定时器入口（月亮图标）：点开/收起下方的分段滑块面板；定时生效时高亮
            IconButton(onClick = { showSleepPanel = !showSleepPanel }) {
                Icon(
                    Icons.Rounded.Bedtime,
                    contentDescription = "睡眠定时器",
                    tint = if (sleepTimer.active || showSleepPanel) MaterialTheme.colorScheme.primary else if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted,
                )
            }
            // 音效 / 均衡器入口
            IconButton(onClick = onEqualizer) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = "均衡器与音效", tint = if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted)
            }
        }

        // 睡眠定时器倒计时标签：放顶栏下面单独一行，别去挤顶栏宽度；点一下直接取消
        sleepTimer.label?.let { label ->
            Text(
                text = "⏳ $label · 取消",
                color = AppPrimary,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .padding(start = 4.dp, bottom = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(AppPalette.surface3)
                    .clickable { SleepTimerStore.cancel() }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        // 睡眠定时器面板：内联展开（不是弹窗），收起时用动画滑出
        AnimatedVisibility(
            visible = showSleepPanel,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            SleepTimerPanel(
                onClose = { showSleepPanel = false },
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
        }

        // 封面 + 信息
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(12.dp))
            // Expressive：封面更大、圆角更大（28dp）；老样式保持原尺寸
            SongCover(
                song = song,
                size = if (LocalIsExpressive.current) 264.dp else 240.dp,
                corner = if (LocalIsExpressive.current) 28.dp else 18.dp,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                song.title,
                style = if (LocalIsExpressive.current) {
                    MaterialTheme.typography.headlineSmall
                } else {
                    MaterialTheme.typography.titleMedium
                },
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(song.displayArtist, color = AppPalette.muted, style = MaterialTheme.typography.bodySmall)
        }

        // 歌词
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                lyricsLoading && lyricPreview == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("歌词加载中…", color = AppPalette.muted, style = MaterialTheme.typography.bodySmall)
                }
                displayLines.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无歌词", color = AppPalette.muted, style = MaterialTheme.typography.bodySmall)
                }
                else -> LazyColumn(
                    state = listState,
                    // 顶部留 26dp：歌词区右上角叠着「切换歌词」图标，
                    // 当前行换成两行后会整体变高并上顶，不留白就会压到图标上。
                    modifier = Modifier.fillMaxSize().padding(top = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    item { Spacer(Modifier.height(40.dp)) }
                    items(displayLines.size) { i ->
                        LyricLineItem(
                            line = displayLines[i],
                            active = i == lineIndex,
                            positionMs = state.positionMs,
                        )
                    }
                    // 预览截断提示（歌词可能上千行，只渲染前 500 行）
                    val truncated = lyricPreview?.takeIf { it.totalLines > displayLines.size }
                    if (truncated != null) {
                        item {
                            Text(
                                "……仅预览前 ${displayLines.size} 行（共 ${truncated.totalLines} 行）",
                                color = AppPalette.muted,
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 8.dp),
                            )
                        }
                    }
                    item { Spacer(Modifier.height(40.dp)) }
                }
            }

            // 手动滚动后暂停跟随的提示（4 秒后自动恢复）
            if (followPaused && displayTimed) {
                Text(
                    text = "已暂停跟随 · 4 秒后恢复",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(AppPalette.surface3)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }

            // 歌词区顶部：左侧预览提示条（预览中才出现）+ 右侧「切换歌词」入口
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val preview = lyricPreview
                if (preview != null) {
                    LyricPreviewBar(
                        sourceLabel = preview.sourceLabel,
                        timed = preview.timed,
                        isAdmin = user?.isAdmin == 1,
                        saving = savingLyric,
                        truncatedNote = if (preview.totalLines > preview.lines.size) {
                            "共 ${preview.totalLines} 行，仅预览前 ${preview.lines.size} 行"
                        } else {
                            null
                        },
                        onBackToCurrent = {
                            lyricPreview = null
                            showLyricSources = false
                        },
                        onSave = { saveLyricPreview() },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (expressiveTheme) {
                    IconButton(
                        onClick = {
                            if (showLyricSources) showLyricSources = false else openLyricSources()
                        },
                    ) {
                        Icon(
                            Icons.Rounded.Subtitles,
                            contentDescription = "切换歌词来源",
                            tint = if (showLyricSources || lyricPreview != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                } else {
                    GlassIconButton(
                        icon = Icons.Rounded.Subtitles,
                        contentDescription = "切换歌词来源",
                        onClick = {
                            if (showLyricSources) showLyricSources = false else openLyricSources()
                        },
                        tint = if (showLyricSources || lyricPreview != null) AppPrimary else AppPalette.muted,
                        size = 34.dp,
                        iconSize = 18.dp,
                    )
                }
            }

            // 歌词来源面板：内联覆盖在歌词上方（不用 Dialog / ModalBottomSheet）
            // 注意：这里在 Box 里、外层又是 Column，AnimatedVisibility 的 Row/ColumnScope 重载
            // 会和外层 ColumnScope 打架（implicit receiver 冲突），所以用普通 if 展开
            if (showLyricSources) {
                LyricSourcePanel(
                    candidates = lyricCandidates,
                    loading = lyricCandidatesLoading,
                    error = lyricCandidatesError,
                    previewingId = lyricPreview?.candidateId,
                    onSelect = { previewLyric(it) },
                    onRetry = { openLyricSources() },
                    onClose = { showLyricSources = false },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 2.dp),
                )
            }
        }

        // ① 进度条背板（独立的一块液态玻璃）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glassPanel(appCardShape(20.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Slider(
                value = progressValue,
                onValueChange = { dragging = true; dragValue = it },
                onValueChangeFinished = {
                    PlayerManager.seekTo(dragValue.toLong())
                    dragging = false
                },
                valueRange = 0f..durationMs.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = AppPrimary,
                    activeTrackColor = AppPrimary,
                    inactiveTrackColor = AppPalette.surface3,
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(formatDurationMs(progressValue.toLong()), color = if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted, style = MaterialTheme.typography.labelSmall)
                Text(formatDurationMs(state.durationMs), color = if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted, style = MaterialTheme.typography.labelSmall)
            }
        }

        Spacer(Modifier.height(8.dp))

        // ② 控制按钮（与进度条背板分离的另一块液态玻璃）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp)
                .glassPanel(appCardShape(26.dp)),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
                IconButton(onClick = {
                    if (user == null) {
                        onLogin()
                        return@IconButton
                    }
                    scope.launch {
                        runCatching {
                            if (favorited) ApiClient.unfavorite(song.id) else ApiClient.favorite(song.id)
                        }.onSuccess {
                            // 写回媒体元数据 → App 界面与原子随身听同时刷新
                            PlayerManager.setFavorite(song.id, it.favorite)
                        }
                    }
                }) {
                    Icon(
                        imageVector = if (favorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "收藏",
                        tint = if (favorited) AppPrimary else AppPalette.muted,
                    )
                }
                IconButton(onClick = { PlayerManager.prev() }) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一首", tint = AppPalette.text, modifier = Modifier.size(34.dp))
                }
                Box(
                    modifier = Modifier
                        // Expressive：实心主色大圆钮（官方 FilledIconButton 观感）；老样式保持原样
                        .then(
                            if (LocalIsExpressive.current) {
                                Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable { PlayerManager.toggle() }
                            } else {
                                Modifier
                                    .size(62.dp)
                                    .glassCircle(fallback = AppPalette.text)
                                    .clickable { PlayerManager.toggle() }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (state.isPlaying) "暂停" else "播放",
                        tint = if (LocalIsExpressive.current) {
                            MaterialTheme.colorScheme.onPrimary
                        } else if (LocalGlassBackdrop.current != null) {
                            Color.White
                        } else {
                            AppPalette.surface
                        },
                        modifier = Modifier.size(if (LocalIsExpressive.current) 38.dp else 34.dp),
                    )
                }
                IconButton(onClick = { PlayerManager.next() }) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", tint = AppPalette.text, modifier = Modifier.size(34.dp))
                }
                // 循环模式：关 → 列表循环 → 单曲循环
                IconButton(onClick = { PlayerManager.cycleRepeatMode() }) {
                    Icon(
                        imageVector = if (state.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE) {
                            Icons.Rounded.RepeatOne
                        } else {
                            Icons.Rounded.Repeat
                        },
                        contentDescription = "循环模式",
                        tint = if (state.repeatMode == androidx.media3.common.Player.REPEAT_MODE_OFF) AppPalette.muted else AppPrimary,
                    )
                }
            }
        }
        }
    }
}

/**
 * 一行歌词。
 *
 * - 当前行放大加粗、上下行弱化（同时至少能看到 上一行/当前行/下一行）；
 * - 长行最多两行换行（不再用单行省略号一刀切），行高自适应；
 * - 逐字行（Enhanced LRC）在当前行做卡拉OK高亮：已唱完的字用主色加粗。
 */
@Composable
private fun LyricLineItem(
    line: LrcLine,
    active: Boolean,
    positionMs: Long,
) {
    val verticalPadding = if (active) 4.dp else 3.dp
    if (active && line.words.isNotEmpty() && line.text.isNotEmpty()) {
        KaraokeWordLine(line = line, positionMs = positionMs, verticalPadding = verticalPadding)
    } else {
        Text(
            text = line.text.ifBlank { "♪" },
            color = if (active) AppPalette.text else AppPalette.muted.copy(alpha = 0.55f),
            style = if (active) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodySmall,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = verticalPadding, horizontal = 8.dp),
        )
    }
}

/**
 * 逐字卡拉OK行（仅当前行使用）。
 *
 * 视觉效果：
 * 1. **当前正在唱的词平滑放大**（1.0 → 1.12，弹簧动画，换词时回弹）；
 * 2. 主色填充**在词内按时间比例从左到右推进**（不是整个词瞬间变色）；
 * 3. 已唱完的词保持主色加粗，未唱的词保持正文色。
 *
 * 实现：用 [rememberTextMeasurer] 排版一次整行，再逐词 `clipRect` + `drawText` 画同一份
 * layout —— 词的左右边界直接取自官方排版结果，不用自己估算字宽。
 */
@Composable
private fun KaraokeWordLine(
    line: LrcLine,
    positionMs: Long,
    verticalPadding: Dp,
) {
    val plain = remember(line.words) { line.words.joinToString("") { it.text } }
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    val measurer = rememberTextMeasurer()
    // ⚠️ 必须给 measure 传最大宽度：不传时它会按「单行自然宽度」排版，
    // 长句就超出屏幕（用户截图里那行英文被切在右边）。这里按屏宽减去页面 + 本行水平边距估算。
    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxTextWidthPx = with(density) { (screenWidthDp.dp - 56.dp).roundToPx() }.coerceAtLeast(64)
    // 当前逐字行排 **2 行**（超长按 Clip 截断，不用省略号）：
    // ① 词内扫光/缩放依赖逐词的水平包围盒，折行时同一个词会被拆到两行，几何会错乱；
    // ② 2 行的当前行整体变高、向上顶到「切换歌词」图标，观感很乱。
    // 超长时按省略号收尾（非当前行仍然是两行换行）。
    val layout = remember(plain, style, maxTextWidthPx) {
        measurer.measure(
            text = AnnotatedString(plain),
            style = style,
            maxLines = 2,
            overflow = TextOverflow.Clip,
            softWrap = true,
            constraints = Constraints(maxWidth = maxTextWidthPx),
        )
    }

    val baseColor = AppPalette.text
    val sungColor = MaterialTheme.colorScheme.primary

    // (起始字符, 结束字符, 起始毫秒, 结束毫秒)
    val wordRanges = remember(line.words) {
        var offset = 0
        line.words.mapIndexed { index, w ->
            val startChar = offset
            offset += w.text.length
            val endMs = if (index + 1 < line.words.size) line.words[index + 1].timeMs else Long.MAX_VALUE
            WordRange(startChar, offset, w.timeMs, endMs)
        }
    }

    // ⚠️ 播放进度每 500ms 才更新一次（PlayerManager 的轮询间隔），直接用它算词内进度会
    // 「每半秒突然推进一下」。这里做帧级插值：每次收到新 positionMs 就重置锚点，
    // 帧间按真实经过时间推进（上限 +700ms，避免卡顿后冲过头）。
    val isPlaying = PlayerManager.state.collectAsState().value.isPlaying
    var anchorPos by remember { mutableLongStateOf(positionMs) }
    var anchorFrame by remember { mutableLongStateOf(0L) }
    var smoothPos by remember { mutableLongStateOf(positionMs) }
    LaunchedEffect(positionMs) {
        anchorPos = positionMs
        anchorFrame = 0L
    }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            smoothPos = anchorPos
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos { now ->
                if (anchorFrame == 0L) anchorFrame = now
                smoothPos = if (isPlaying) {
                    anchorPos + ((now - anchorFrame) / 1_000_000L).coerceIn(0L, 700L)
                } else {
                    anchorPos
                }
            }
        }
    }

    var activeIndex = -1
    var wordProgress = 0f
    wordRanges.forEachIndexed { i, r ->
        if (smoothPos >= r.startMs) {
            activeIndex = i
            wordProgress = if (r.endMs == Long.MAX_VALUE || r.endMs <= r.startMs) {
                1f
            } else {
                ((smoothPos - r.startMs).toFloat() / (r.endMs - r.startMs).toFloat()).coerceIn(0f, 1f)
            }
        }
    }

    // 只保留 **两个** 动画：当前词弹上去、上一个词回落。
    // ⚠️ 之前是「每个词各建一个 animateFloatAsState，并在 composition 里读值」：
    //    ① 换句时一次新建 N 个动画；② 每帧读 animated value → 整行重组。
    //    这是「换句歌词卡一下」的主因。现在在 Canvas 的 draw 里读 Animatable.value，
    //    只触发重绘、不触发重组。
    val inScale = remember { Animatable(1f) }
    val outScale = remember { Animatable(1f) }
    var prevActiveIndex by remember { mutableIntStateOf(-1) }
    LaunchedEffect(activeIndex) {
        val prev = prevActiveIndex
        prevActiveIndex = activeIndex
        if (prev >= 0 && prev != activeIndex) {
            outScale.snapTo(1.12f)
            outScale.animateTo(1f, tween(durationMillis = 150, easing = FastOutSlowInEasing))
        }
        if (activeIndex >= 0) {
            inScale.snapTo(1f)
            inScale.animateTo(
                targetValue = 1.12f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }

    val heightDp = with(LocalDensity.current) { layout.size.height.toDp() }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp + verticalPadding * 2)
            .padding(vertical = verticalPadding, horizontal = 8.dp),
    ) {
        val textLen = layout.layoutInput.text.length
        // 居中排版后每行自身居中；这里再整体居中一次
        val dx = ((size.width - layout.size.width) / 2f).coerceAtLeast(0f)
        fun wordFraction(index: Int): Float = when {
            index < activeIndex -> 1f
            index == activeIndex -> wordProgress
            else -> 0f
        }
        translate(dx, 0f) {
            wordRanges.forEachIndexed { index, r ->
                if (r.startChar >= textLen) return@forEachIndexed
                val endChar = r.endChar.coerceAtMost(textLen)
                if (endChar <= r.startChar) return@forEachIndexed
                val wordLen = (endChar - r.startChar).toFloat()
                val fraction = wordFraction(index)

                val firstBox = layout.getBoundingBox(r.startChar)
                val lastBox = layout.getBoundingBox(endChar - 1)
                // 同一个词被折行拆到两行时，缩放会把两行字符一起放大 → 位置错乱，所以折行不缩放
                val sameLine = kotlin.math.abs(firstBox.top - lastBox.top) < 1f
                val targetScale = when {
                    !sameLine -> 1f
                    index == activeIndex -> inScale.value
                    index == prevActiveIndex -> outScale.value
                    else -> 1f
                }

                val left = firstBox.left
                val right = lastBox.right
                val top = minOf(firstBox.top, lastBox.top)
                val bottom = maxOf(firstBox.bottom, lastBox.bottom)
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f

                withTransform({
                    if (targetScale != 1f) {
                        translate(cx, cy)
                        scale(targetScale, targetScale, pivot = Offset.Zero)
                        translate(-cx, -cy)
                    }
                }) {
                    clipRect(left, top, right, bottom) {
                        drawText(layout, color = baseColor)
                    }
                    // 主色**逐字**推进：折行时每个字只在自己的行内被裁剪，不会跨行错位
                    val sungChars = fraction * wordLen
                    for (ci in r.startChar until endChar) {
                        val local = (sungChars - (ci - r.startChar)).coerceIn(0f, 1f)
                        if (local <= 0f) continue
                        val box = layout.getBoundingBox(ci)
                        val clipRight = box.left + (box.right - box.left) * local
                        clipRect(box.left, box.top, clipRight, box.bottom) {
                            drawText(layout, color = sungColor)
                        }
                    }
                }
            }
        }
    }
}

/** 卡拉OK 用：一个词的字符区间与时间区间 */
private data class WordRange(
    val startChar: Int,
    val endChar: Int,
    val startMs: Long,
    val endMs: Long,
)

