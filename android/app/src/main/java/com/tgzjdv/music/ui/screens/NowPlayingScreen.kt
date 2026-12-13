package com.tgzjdv.music.ui.screens

import android.widget.Toast
import com.tgzjdv.music.data.LyricsDiskCache
import com.tgzjdv.music.data.LyricsPrefs
import androidx.compose.material.icons.rounded.Translate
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.runtime.saveable.rememberSaveable
import com.tgzjdv.music.ui.ImmersiveUi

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
    // 横屏沉浸歌词模式
    var showImmersive by rememberSaveable { mutableStateOf(false) }

    var lyrics by remember { mutableStateOf<List<LrcLine>>(emptyList()) }
    var lyricsLoading by remember { mutableStateOf(false) }
    // 当前 lyrics 属于哪首歌：防止「切歌后上一首的歌词晚到」把界面覆盖成别的歌
    var lyricsOwnerId by remember { mutableIntStateOf(-1) }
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
            lyricsOwnerId = -1
            lyricsLoading = false
            return@LaunchedEffect
        }

        // ① 磁盘缓存优先：歌词是纯文本，落盘后切歌/冷启动都能**秒开**，不再闪"暂无歌词"
        val disk = LyricsDiskCache.get(id)
        if (disk != null) {
            lyrics = LyricParseCache.parse("lyrics:$id", disk)
            lyricsOwnerId = id
            lyricsLoading = false
        } else {
            val mem = ApiClient.cachedLyrics(id)
            if (mem != null) {
                lyrics = LyricParseCache.parse("lyrics:$id", mem)
                lyricsOwnerId = id
                lyricsLoading = false
            } else {
                lyrics = emptyList()
                lyricsOwnerId = id
                lyricsLoading = true
            }
        }

        // ② 网络刷新（带"过期才刷"策略；磁盘缓存新鲜时也刷，但界面已有内容，不会闪）
        val remote = try {
            ApiClient.lyrics(id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }

        // ③ 竞态保护：回来时如果已经切到别的歌，直接丢弃（这就是"显示成另一首"的根源）
        if (PlayerManager.state.value.song?.id != id) return@LaunchedEffect

        if (remote != null) {
            lyrics = LyricParseCache.parse("lyrics:$id", remote)
            lyricsOwnerId = id
            LyricsDiskCache.put(id, remote)
        }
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
                    // 【临时诊断】把候选原文落盘，方便排查融合格式（看完即删）
                    runCatching {
                        val sb = StringBuilder()
                        res.candidates.forEach { c ->
                            sb.appendLine("=== ${c.source} | type=${c.type} | id=${c.id} | synced=${c.synced} ===")
                            sb.appendLine(c.lrc)
                            sb.appendLine()
                        }
                        java.io.File(context.getExternalFilesDir(null), "lyric_probe.txt")
                            .writeText(sb.toString())
                    }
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

    /**
     * 融合：把「逐字原文候选」+「逐行翻译候选」在本地拼成一份 LRC。
     *
     * 翻译候选的正文是「原文块 + 空行 + 译文块」，这里只取译文块，
     * 与逐字原文拼成「逐字原文块 + 空行 + 译文块」——解析后就是
     * 逐字卡拉OK + 下方译文（两者共存）。
     */
    fun fuseLyric(word: LyricCandidate, translation: LyricCandidate) {
        // 翻译候选 = 「原文块 + 空行 + 译文块」，两块来自同一份 plain LRC → **行号一一对应**。
        // 所以：按块切分 → 块内按行号 zip 出「英文→中文」映射 → 再用英文文本去逐字原文里匹配，
        // 匹配到就在那行下面插一条**同一时间戳**的中文行。全程不依赖时间戳，幂等且可重跑。
        // 翻译候选 = 「原文块 + 空行 + 译文块」。实测两种数据都见过：
        //   A) 译文块时间戳有效（与原文差 1~2s）→ 按时间配对最准
        //   B) 译文块时间戳是固定递增的垃圾值 → 只能按位置（自适应头/尾）配对
        // 所以：先按时间配对，配上的比例太低再退回位置对齐。
        val blocks = translation.lrc.split(Regex("\\n[ \\t]*\\n")).filter { it.isNotBlank() }
        val pairs = HashMap<String, String>()
        fun blockLines(block: String): List<Triple<Long, String, String>> =
            block.lines().mapNotNull { line ->
                val tag = firstLrcTimeTag(line) ?: return@mapNotNull null
                val text = stripLrcTags(line)
                if (text.isEmpty()) null else Triple(tagToMs(tag), tag, text)
            }
        fun isCredit(s: String) = Regex("(作词|作曲|编曲|制作人|监制|和声|录音|混音|母带)\\s*[：:]").containsMatchIn(s)

        if (blocks.size >= 2) {
            val en = blockLines(blocks[0]).filter { !isCredit(it.third) && !hasCjk(it.third) }
            val zh = blockLines(blocks[1]).filter { !isCredit(it.third) }

            // ① 按时间单调配对（容差 3s）
            val tol = 3000L
            var j = 0
            var hit = 0
            for (e in en) {
                while (j < zh.size && zh[j].first < e.first - tol) j++
                val c = zh.getOrNull(j)
                if (c != null && kotlin.math.abs(c.first - e.first) <= tol) {
                    if (hasCjk(c.third)) { pairs[e.third] = c.third; hit++ }
                    j++
                }
            }

            // ② 时间配对覆盖率太低 → 退回位置对齐（自适应头/尾）
            if (hit < en.size * 0.5) {
                pairs.clear()
                val zhCn = zh.filter { hasCjk(it.third) }
                fun stddev(useTail: Boolean): Double {
                    val n = minOf(en.size, zhCn.size)
                    if (n < 3) return Double.MAX_VALUE
                    val ratios = ArrayList<Double>(n)
                    for (k in 0 until n) {
                        val e = if (useTail) en[en.size - 1 - k].third else en[k].third
                        val c = if (useTail) zhCn[zhCn.size - 1 - k].third else zhCn[k].third
                        val el = e.count { it.isLetterOrDigit() }.coerceAtLeast(1)
                        ratios.add(c.count { it.isLetterOrDigit() }.toDouble() / el)
                    }
                    val mean = ratios.average()
                    return kotlin.math.sqrt(ratios.sumOf { (it - mean) * (it - mean) } / ratios.size)
                }
                val useTail = stddev(true) <= stddev(false)
                val n = minOf(en.size, zhCn.size)
                for (k in 0 until n) {
                    val i = if (useTail) en.size - 1 - k else k
                    val q = if (useTail) zhCn.size - 1 - k else k
                    pairs[en[i].third] = zhCn[q].third
                }
            }
        }
        val emitted = HashSet<String>()
        val sb = StringBuilder()
        word.lrc.lines().forEach { raw ->
            if (raw.isBlank()) return@forEach
            // 清洗：丢掉「纯中文、且没有逐字标签」的行 —— 那是之前融合残留的译文行，
            // 不删掉会作为独立行留在列表里（末尾多出一两条）。
            val plainText = stripLrcTags(raw)
            val hasWordTags = raw.contains(Regex("<\\d{1,3}:\\d{2}"))
            if (!hasWordTags && hasCjk(plainText)) return@forEach
            sb.appendLine(raw)
            val text = stripLrcTags(raw)
            if (text.isEmpty() || hasCjk(text)) return@forEach   // 原文里已是中文 → 跳过，保证幂等
            val zh = pairs[text] ?: pairs.entries.firstOrNull { it.key.trim() == text }?.value ?: return@forEach
            val tag = firstLrcTimeTag(raw) ?: return@forEach
            val key = "$tag|$zh"
            if (!emitted.add(key)) return@forEach
            sb.appendLine("$tag$zh")
        }
        val merged = sb.toString().trim()
        val parsed = LyricParseCache.parse("fused:${song.id}:${word.id}:${translation.id}", merged)
        lyricPreview = LyricPreviewState(
            candidateId = "fused-${word.id}",
            sourceLabel = "融合（逐字 + 翻译）",
            raw = merged,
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
    // 只有「属于当前这首歌」的歌词才参与渲染（防切歌后上一首的歌词残留/晚到）
    val lyricsMatchSong = lyricPreview != null || lyricsOwnerId == song?.id
    val displayLines = lyricPreview?.lines ?: if (lyricsMatchSong) lyrics else emptyList()
    val displayTimed = lyricPreview?.timed
        ?: (lyricsMatchSong && lyrics.isNotEmpty() && LrcParser.isTimed(lyrics))

    // ⚠️ 播放位置是 500ms 轮询（PlayerManager），直接用它会「滞后半秒」——
    // 表现就是：下一行第一个字已经开始唱了，界面还停在上一句，然后突然跳。
    // 这里做帧级插值，并用 derivedStateOf 只把「行索引」暴露给重组：
    // 位置每帧在变，但行索引只在真正换行的那一刻才变 → 不会每帧重组列表。
    var smoothPositionMs by remember { mutableLongStateOf(state.positionMs) }
    var anchorPos by remember { mutableLongStateOf(state.positionMs) }
    var anchorFrame by remember { mutableLongStateOf(0L) }
    val smoothPlaying = state.isPlaying
    LaunchedEffect(state.positionMs) {
        anchorPos = state.positionMs
        anchorFrame = 0L
        smoothPositionMs = state.positionMs
    }
    LaunchedEffect(smoothPlaying) {
        if (!smoothPlaying) {
            smoothPositionMs = anchorPos
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos { now ->
                if (anchorFrame == 0L) anchorFrame = now
                smoothPositionMs = anchorPos + ((now - anchorFrame) / 1_000_000L).coerceIn(0L, 700L)
            }
        }
    }
    val lineIndex by remember(displayLines, displayTimed) {
        derivedStateOf {
            if (!displayTimed) -1 else LrcParser.currentIndex(displayLines, smoothPositionMs)
        }
    }

    // 沉浸页缓存最后一首歌：切换循环模式时 replaceMediaItem 会让 song 短暂为 null，
    // 没有兜底就会掉回"没有正在播放"的浅色页 → 白闪
    var lastSongCache by remember { androidx.compose.runtime.mutableStateOf<com.tgzjdv.music.data.Song?>(null) }
    androidx.compose.runtime.LaunchedEffect(song) { if (song != null) lastSongCache = song }
    val immersiveSong = song ?: lastSongCache

    // 沉浸模式：通知 AppNav 把 Scaffold/NavHost 的 insets 清零（否则横屏会被左侧 80px 状态栏 inset 卡住）
    androidx.compose.runtime.SideEffect { ImmersiveUi.fullscreen = showImmersive }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { ImmersiveUi.fullscreen = false }
    }

    // 沉浸歌词模式：全屏横屏渲染并提前 return（不再组合竖屏页面，省资源）
    // ⚠️ 只要 showImmersive 为 true 就必须 return —— 绝不能因为 song 短暂为 null
    //    掉回竖屏页面（竖屏页是浅色主题，会闪一帧白）。没有 song 就铺一层纯黑。
    if (showImmersive) {
        val s = immersiveSong
        if (s != null) {
            ImmersiveLyricsOverlay(
                song = s,
                lines = displayLines,
                timed = displayTimed,
                positionMs = state.positionMs,
                isPlaying = state.isPlaying,
                fallbackProgressMs = state.positionMs,
                durationMs = state.durationMs,
                loading = lyricsLoading || !lyricsMatchSong,
                onExit = { showImmersive = false },
            )
        } else {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black)
            )
        }
        return
    }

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
            // 译文开关：只有当前歌词**真的有译文**时才显示
            if (displayLines.any { !it.translation.isNullOrBlank() }) IconButton(onClick = { LyricsPrefs.toggleTranslation() }) {
                Icon(
                    Icons.Rounded.Translate,
                    contentDescription = if (LyricsPrefs.showTranslation) "隐藏译文" else "显示译文",
                    tint = if (LyricsPrefs.showTranslation) MaterialTheme.colorScheme.primary
                    else if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant
                    else AppPalette.muted,
                )
            }
            // 沉浸歌词（横屏）：全屏大字歌词 + 逐字卡拉OK
            IconButton(onClick = { showImmersive = true }) {
                Icon(
                    Icons.Rounded.ScreenRotation,
                    contentDescription = "沉浸歌词（横屏）",
                    tint = if (LocalIsExpressive.current) MaterialTheme.colorScheme.onSurfaceVariant else AppPalette.muted,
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
                    // Expressive 用 titleLarge（22sp）：headlineSmall 26sp 遇到长标题
                    // （如 "Billie Jean(SHINOHARA REMIX)"）会撑满整行、贴边，很难看
                    MaterialTheme.typography.titleLarge
                } else {
                    MaterialTheme.typography.titleMedium
                },
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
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
                    // 还在等这首歌的歌词（或正在切歌）→ 显示"加载中"，别误导成"没有歌词"
                    Text(
                        if (lyricsLoading || !lyricsMatchSong) "歌词加载中…" else "暂无歌词",
                        color = AppPalette.muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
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
                        // 最后一个词的结束时间：
                        //   下一句在 5 秒内 → 用下一句开始时间（词按实际节奏推进完）
                        //   下一句超过 5 秒（间奏/结尾）→ 只用 5 秒，避免最后那个词被拉得极慢
                        val lineStart = displayLines[i].timeMs
                        val nextStart = displayLines.getOrNull(i + 1)?.timeMs
                        val fiveSec = lineStart + 5_000L
                        val lineEndMs = when {
                            nextStart != null && nextStart > lineStart && nextStart - lineStart <= 5_000L -> nextStart
                            else -> fiveSec
                        }
                        LyricLineItem(
                            line = displayLines[i],
                            active = i == lineIndex,
                            positionProvider = { smoothPositionMs },
                            lineEndMs = lineEndMs,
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
                    onFuse = { word, trans -> fuseLyric(word, trans) },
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
internal fun LyricLineItem(
    line: LrcLine,
    active: Boolean,
    positionProvider: () -> Long,
    /** 这一行的结束时间（= 下一行开始）；用于最后一个词的进度 */
    lineEndMs: Long,
) {
    val verticalPadding = if (active) 4.dp else 3.dp
    // 译文：翻译歌词解析后被合并进 LrcLine.translation，开关在 LyricsPrefs
    val translation = line.translation?.takeIf { LyricsPrefs.showTranslation && it.isNotBlank() }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (active && line.words.isNotEmpty() && line.text.isNotEmpty()) {
            KaraokeWordLine(
                line = line,
                positionProvider = positionProvider,
                verticalPadding = verticalPadding,
                lineEndMs = lineEndMs,
            )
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
        if (translation != null) {
            Text(
                text = translation,
                color = AppPalette.muted.copy(alpha = if (active) 0.85f else 0.5f),
                style = if (active) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .padding(bottom = if (active) 3.dp else 1.dp),
            )
        }
    }
}

/** 去掉 LRC 时间标签与逐字标签，只留文本 */
private fun stripLrcTags(raw: String): String =
    raw.replace(Regex("\\[[^\\]]*\\]"), "").replace(Regex("<[^>]*>"), "").trim()

/** 取一行里的第一个 `[mm:ss.xx]` 时间标签原文 */
private fun firstLrcTimeTag(raw: String): String? =
    Regex("\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?\\]").find(raw)?.value

/** `[mm:ss.xx]` → 毫秒 */
private fun tagToMs(tag: String): Long {
    val m = Regex("\\\\[(\\\\d{1,3}):(\\\\d{2})(?:[.:](\\\\d{1,3}))?\\\\]").find(tag) ?: return 0L
    val min = m.groupValues[1].toLongOrNull() ?: 0L
    val sec = m.groupValues[2].toLongOrNull() ?: 0L
    val frac = m.groupValues[3]
    val ms = when {
        frac.isEmpty() -> 0L
        frac.length == 1 -> (frac.toLongOrNull() ?: 0L) * 100
        frac.length == 2 -> (frac.toLongOrNull() ?: 0L) * 10
        else -> frac.take(3).toLongOrNull() ?: 0L
    }
    return min * 60_000 + sec * 1_000 + ms
}
/** 是否含中日韩文字（用来判定「译文行」） */
private fun hasCjk(text: String): Boolean =
    Regex("[\\u3040-\\u30ff\\u4e00-\\u9fff]").containsMatchIn(text)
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
    /** 播放位置提供者：**只在 draw 阶段调用**，避免每帧读 state 触发整页重组 */
    positionProvider: () -> Long,
    verticalPadding: Dp,
    lineEndMs: Long,
) {
    // 架构说明（1.1.27 重写）：
    // 之前是「整行排版成一份 layout，再用 clipRect 逐词画」——跨行时词的包围盒会把两行都框进去，
    // 结果同一段文字被放大画两遍（截图里第二行明显比第一行大、蓝色还压在 M 上）。
    // 现在改成：**每个词各自一个 Canvas**，由 FlowRow 负责换行与居中。
    //   ① 词不会被拆到两行 ② 每个词只需处理自己的矩形 ③ 居中由 FlowRow 负责
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val wordLayouts = remember(line.words, style) {
        line.words.map { w -> measurer.measure(text = AnnotatedString(w.text), style = style) }
    }
    val density = LocalDensity.current
    val baseColor = AppPalette.text
    val sungColor = MaterialTheme.colorScheme.primary
    val words = line.words

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = verticalPadding, horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
    ) {
        words.forEachIndexed { index, word ->
            val layout = wordLayouts[index]
            val wDp = with(density) { layout.size.width.toDp() }
            Canvas(modifier = Modifier.padding(vertical = 1.dp).size(width = wDp, height = with(density) { layout.size.height.toDp() })) {
                val pos = positionProvider()
                val startMs = word.timeMs
                // 最后一个词以前用 Long.MAX_VALUE → 一到就开始就算 100%（半秒就"唱完"）。
                // 现在用「行结束时间」（下一行开始）当它的结束，按比例推进。
                val endMs = if (index + 1 < words.size) words[index + 1].timeMs else lineEndMs
                val fraction = when {
                    endMs <= startMs -> if (pos >= startMs) 1f else 0f
                    else -> ((pos - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
                }
                val into = ((pos - startMs) / 130f).coerceIn(0f, 1f)
                val leave = if (endMs == Long.MAX_VALUE) 0f else ((pos - endMs) / 170f).coerceIn(0f, 1f)
                val pop = easeOutBack(into) * (1f - easeOutCubic(leave))
                val scale = 1f + 0.12f * pop

                val w = size.width
                val h = size.height
                withTransform({
                    translate(w / 2f, h / 2f)
                    scale(scale, scale, pivot = Offset.Zero)
                    translate(-w / 2f, -h / 2f)
                }) {
                    drawText(layout, color = baseColor)
                    if (fraction > 0f) {
                        clipRect(0f, 0f, w * fraction, h) {
                            drawText(layout, color = sungColor)
                        }
                    }
                }
            }
        }
    }
}
/** easeOutBack：先冲过头再回弹（q 弹的关键） */
private fun easeOutBack(t: Float): Float {
    if (t <= 0f) return 0f
    if (t >= 1f) return 1f
    val c1 = 1.70158f
    val c3 = c1 + 1f
    val p = t - 1f
    return 1f + c3 * p * p * p + c1 * p * p
}

/** easeOutCubic：平滑回落 */
private fun easeOutCubic(t: Float): Float {
    if (t <= 0f) return 0f
    if (t >= 1f) return 1f
    val p = 1f - t
    return 1f - p * p * p
}
/** 卡拉OK 用：一个词的字符区间与时间区间 */
private data class WordRange(
    val startChar: Int,
    val endChar: Int,
    val startMs: Long,
    val endMs: Long,
)

