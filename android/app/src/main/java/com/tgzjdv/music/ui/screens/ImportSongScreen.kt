@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.tgzjdv.music.ui.screens

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.ApiException
import com.tgzjdv.music.data.ImportCandidate
import com.tgzjdv.music.data.ImportCommitRequest
import com.tgzjdv.music.data.ImportPrepareResponse
import com.tgzjdv.music.data.ImportPreviewResponse
import com.tgzjdv.music.data.isNetworkFailure
import com.tgzjdv.music.data.isServerBusy
import com.tgzjdv.music.ui.components.EmptyState
import com.tgzjdv.music.ui.components.ErrorState
import com.tgzjdv.music.ui.components.GlassIconButton
import com.tgzjdv.music.ui.components.LoadingBox
import com.tgzjdv.music.ui.components.glassPanel
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.LocalBottomBarInset
import com.tgzjdv.music.util.formatDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import com.tgzjdv.music.ui.theme.appCardShape
import com.tgzjdv.music.ui.theme.AppPalette
import com.tgzjdv.music.ui.theme.LocalIsExpressive

/** 试听用的独立播放器持有者：不参与 Compose 状态，避免每次 state 变化都触发重组 */
private class PreviewAudioHolder {
    var player: MediaPlayer? = null
    var limitJob: Job? = null
}

/** 试听最多播多久（秒） */
private const val PREVIEW_SECONDS = 30

/** 保存进度阶段：直传流程 prepare → 下载 → 上传 → commit（LEGACY = 旧后端 Worker 中转） */
private enum class ImportSaveStage { IDLE, PREPARING, DOWNLOADING, UPLOADING, COMMITTING, LEGACY }

/**
 * 管理员「导入在线歌曲」页：搜索网易云 → 预览（音源状态/是否已有）→ 试听 → 保存入库。
 *
 * 试听用**独立的 MediaPlayer**，不碰 PlayerManager —— 避免打断用户正在播放的歌。
 * 离开页面、切换候选项、关闭预览时都会 release，防止后台漏音。
 */
@Composable
fun ImportSongScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val audio = remember { PreviewAudioHolder() }

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    // 出错后「重试」要重试上一次实际搜过的词（用户可能已经改了输入框）
    var lastSearchQuery by remember { mutableStateOf("") }
    var candidates by remember { mutableStateOf<List<ImportCandidate>>(emptyList()) }

    var selectedId by remember { mutableStateOf<Long?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ImportPreviewResponse?>(null) }
    var previewError by remember { mutableStateOf<String?>(null) }

    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    // 保存失败是否可重试（网络/5xx 才给「重试保存」；409/422 这类业务错误重试没意义）
    var saveRetryable by remember { mutableStateOf(false) }
    var importedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    // 直传进度状态机：prepare → download（可取消）→ upload（可取消）→ commit
    var saveStage by remember { mutableStateOf(ImportSaveStage.IDLE) }
    var transferDone by remember { mutableStateOf(0L) }
    var transferTotal by remember { mutableStateOf<Long?>(null) }
    // 保存协程 + 下载临时文件：取消按钮 / 离开页面都靠它中断并清理
    var saveJob by remember { mutableStateOf<Job?>(null) }
    var downloadTempFile by remember { mutableStateOf<File?>(null) }

    var previewPlaying by remember { mutableStateOf(false) }
    var previewPreparing by remember { mutableStateOf(false) }

    /** 释放试听播放器（幂等） */
    fun releasePreviewAudio() {
        audio.limitJob?.cancel()
        audio.limitJob = null
        val player = audio.player ?: return
        audio.player = null
        previewPreparing = false
        previewPlaying = false
        runCatching { player.stop() }
        runCatching { player.reset() }
        runCatching { player.release() }
    }

    /** 停止试听但保留播放器（可再次播放） */
    fun stopPreviewAudio() {
        audio.limitJob?.cancel()
        audio.limitJob = null
        val player = audio.player ?: return
        runCatching { if (player.isPlaying) player.pause() }
        previewPlaying = false
    }

    /** 开始试听：直接吃音源直链；失败给 Toast（直链有时效/防盗链，不是所有歌都能播） */
    fun startPreviewAudio(url: String) {
        releasePreviewAudio()
        try {
            val player = MediaPlayer()
            audio.player = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            player.setDataSource(url)
            player.setOnPreparedListener { mp ->
                previewPreparing = false
                runCatching { mp.start() }
                previewPlaying = true
                // 只试听 30 秒：到点自动暂停，想继续听再点一次
                audio.limitJob = scope.launch {
                    delay(PREVIEW_SECONDS * 1000L)
                    val current = audio.player ?: return@launch
                    runCatching { if (current.isPlaying) current.pause() }
                    previewPlaying = false
                }
            }
            player.setOnCompletionListener {
                previewPlaying = false
                audio.limitJob?.cancel()
                audio.limitJob = null
            }
            player.setOnErrorListener { _, _, _ ->
                previewPreparing = false
                previewPlaying = false
                audio.limitJob?.cancel()
                audio.limitJob = null
                Toast.makeText(context, "试听失败：音源可能已失效", Toast.LENGTH_SHORT).show()
                true
            }
            previewPreparing = true
            previewPlaying = false
            player.prepareAsync()
        } catch (e: Exception) {
            previewPreparing = false
            previewPlaying = false
            Toast.makeText(context, "试听失败：${e.message ?: "无法播放"}", Toast.LENGTH_SHORT).show()
            runCatching { audio.player?.release() }
            audio.player = null
        }
    }

    fun search(term: String? = null) {
        val keyword = (term ?: query).trim()
        if (keyword.isEmpty()) return
        lastSearchQuery = keyword
        if (term != null) query = term
        scope.launch {
            searching = true
            searchError = null
            runCatching { ApiClient.adminImportSearch(q = keyword) }
                .onSuccess { res ->
                    candidates = res.candidates
                    searched = true
                }
                .onFailure {
                    // 文案由 ApiClient 统一给出：网络层失败 → 可操作提示；5xx → 服务器繁忙
                    searchError = it.message
                    candidates = emptyList()
                    searched = true
                }
            searching = false
        }
    }

    /** 点结果 → 拉 preview（音源直链/是否已有）；换项先释放上一首试听 */
    fun openPreview(candidate: ImportCandidate) {
        releasePreviewAudio()
        selectedId = candidate.sourceId
        preview = null
        previewError = null
        saveError = null
        scope.launch {
            previewLoading = true
            runCatching { ApiClient.adminImportPreview(source = "netease", sourceId = candidate.sourceId) }
                .onSuccess { preview = it }
                .onFailure { previewError = it.message }
            previewLoading = false
            runCatching { listState.animateScrollToItem(0) }
        }
    }

    // 进页面顺手清理上次异常退出留下的临时文件（import_*.part）
    LaunchedEffect(Unit) {
        runCatching {
            context.cacheDir
                .listFiles { f -> f.name.startsWith("import_") && f.name.endsWith(".part") }
                ?.forEach { f -> runCatching { f.delete() } }
        }
    }

    /** 直传 OSS：幂等 PUT，失败重试一次（取消则直接向上抛，让外层 finally 清理） */
    suspend fun uploadWithOneRetry(
        prepared: ImportPrepareResponse,
        file: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        var attempt = 0
        while (true) {
            try {
                ApiClient.uploadFileToPresigned(
                    url = prepared.uploadUrl,
                    file = file,
                    contentType = prepared.uploadContentType,
                    onProgress = onProgress,
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attempt++
                if (attempt >= 2) throw e
                delay(300)
            }
        }
    }

    /** 取消进行中的保存：中断下载/上传；临时文件在协程 finally 里删 */
    fun cancelSave() {
        val job = saveJob ?: return
        job.cancel()
        Toast.makeText(context, "已取消导入", Toast.LENGTH_SHORT).show()
    }

    /**
     * 保存 = prepare → 手机直接下载音频 → 预签名直传 OSS → commit 入库。
     *
     * 进度用 [saveStage] + [transferDone]/[transferTotal] 驱动，下载/上传都可取消；
     * 旧后端没有 /prepare（404）时回退到原来的 Worker 中转接口 [ApiClient.adminImportSave]。
     */
    fun save() {
        val current = preview ?: return
        if (saving || current.audioUrl == null || current.existingSongId != null) return
        saveError = null
        saveRetryable = false
        saving = true
        saveStage = ImportSaveStage.PREPARING
        transferDone = 0L
        transferTotal = current.sizeBytes
        val job = scope.launch {
            val tempFile = File(context.cacheDir, "import_${current.sourceId}_${System.currentTimeMillis()}.part")
            downloadTempFile = tempFile
            try {
                // ① 服务端准备：解析音源 + 生成 OSS 预签名 PUT
                val prepared = try {
                    ApiClient.adminImportPrepare(source = "netease", sourceId = current.sourceId)
                } catch (e: ApiException) {
                    if (e.status == 404) null else throw e
                }
                if (prepared == null || prepared.audioKey.isBlank() || prepared.uploadUrl.isBlank()) {
                    // 兼容旧后端：没有 /prepare 接口 → 退回 Worker 中转下载（慢但没有进度）
                    saveStage = ImportSaveStage.LEGACY
                    val res = ApiClient.adminImportSave(
                        source = "netease",
                        sourceId = current.sourceId,
                        saveLyric = true,
                    )
                    importedIds = importedIds + current.sourceId
                    Toast.makeText(
                        context,
                        "已导入：${res.song.title.ifBlank { current.title }}",
                        Toast.LENGTH_SHORT,
                    ).show()
                    releasePreviewAudio()
                    preview = null
                    selectedId = null
                    saveError = null
                    return@launch
                }

                // ② 手机直连音源下载音频（带进度、可取消）
                saveStage = ImportSaveStage.DOWNLOADING
                transferDone = 0L
                transferTotal = prepared.sizeBytes
                val downloadedBytes = ApiClient.downloadToFile(
                    url = prepared.audioUrl,
                    dest = tempFile,
                ) { done, total ->
                    scope.launch {
                        transferDone = done
                        transferTotal = total
                    }
                }

                // ③ 直传 OSS（带进度；幂等 PUT 失败重试一次）
                saveStage = ImportSaveStage.UPLOADING
                transferDone = 0L
                transferTotal = downloadedBytes
                uploadWithOneRetry(prepared, tempFile) { sent, total ->
                    scope.launch {
                        transferDone = sent
                        transferTotal = total
                    }
                }

                // ④ 提交入库（服务端按 sourceId 重新取详情，不信任客户端传的标题）
                saveStage = ImportSaveStage.COMMITTING
                val committed = ApiClient.adminImportCommit(
                    ImportCommitRequest(
                        source = "netease",
                        sourceId = current.sourceId,
                        audioKey = prepared.audioKey,
                        coverKey = prepared.coverKey,
                        lyricsKey = prepared.lyricsKey,
                        sizeBytes = downloadedBytes,
                    )
                )
                importedIds = importedIds + current.sourceId
                Toast.makeText(
                    context,
                    "已导入：${committed.song.title.ifBlank { current.title }}",
                    Toast.LENGTH_SHORT,
                ).show()
                releasePreviewAudio()
                preview = null
                selectedId = null
                saveError = null
            } catch (e: CancellationException) {
                // 用户取消 / 离开页面：静默收尾，临时文件在 finally 删
            } catch (e: Exception) {
                saveError = e.message
                saveRetryable = (e as? ApiException)?.let { x -> x.isNetworkFailure || x.isServerBusy } ?: false
            } finally {
                runCatching { tempFile.delete() }
                if (downloadTempFile == tempFile) downloadTempFile = null
                saving = false
                saveStage = ImportSaveStage.IDLE
                saveJob = null
                transferDone = 0L
                transferTotal = null
            }
        }
        saveJob = job
    }

    // 离开页面：释放试听播放器 + 中断进行中的下载（协程 finally 会删临时文件）
    DisposableEffect(Unit) {
        onDispose {
            releasePreviewAudio()
            saveJob?.cancel()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶栏
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack,
                tint = AppPalette.muted,
            )
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("导入在线歌曲", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "管理员 · 从网易云搜索并保存到曲库",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        // 搜索行
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜歌名 / 歌手", color = AppPalette.muted) },
                singleLine = true,
                shape = RoundedCornerShape(50),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { search() },
                enabled = query.isNotBlank() && !searching,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
            ) { Text(if (searching) "搜索中…" else "搜索") }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 6.dp,
                bottom = 24.dp + LocalBottomBarInset.current,
            ),
        ) {
            // 内联预览面板（不是 Dialog）：点结果后展开在列表顶部
            when {
                previewLoading -> item(key = "preview-loading") {
                    PreviewLoadingCard()
                }

                previewError != null -> item(key = "preview-error") {
                    PreviewErrorCard(
                        message = previewError!!,
                        onRetry = {
                            candidates.firstOrNull { it.sourceId == selectedId }?.let { openPreview(it) }
                        },
                        onDismiss = {
                            previewError = null
                            selectedId = null
                        },
                    )
                }

                preview != null -> item(key = "preview-panel") {
                    ImportPreviewPanel(
                        preview = preview!!,
                        playing = previewPlaying,
                        preparing = previewPreparing,
                        saving = saving,
                        saveStage = saveStage,
                        transferDone = transferDone,
                        transferTotal = transferTotal,
                        saveError = saveError,
                        saveRetryable = saveRetryable,
                        onTogglePlay = {
                            val url = preview?.audioUrl
                            if (url == null) return@ImportPreviewPanel
                            if (previewPlaying) stopPreviewAudio() else startPreviewAudio(url)
                        },
                        onRetryPreview = {
                            // 音源服务繁忙：重新调一次 preview（幂等接口，ApiClient 也会自动重试一次网络失败）
                            candidates.firstOrNull { it.sourceId == selectedId }?.let { openPreview(it) }
                        },
                        onCancelSave = { cancelSave() },
                        onSave = { save() },
                        onDismiss = {
                            releasePreviewAudio()
                            preview = null
                            selectedId = null
                            saveError = null
                            saveRetryable = false
                        },
                    )
                }
            }

            // 结果区
            when {
                searching -> item(key = "searching") { LoadingBox() }

                searchError != null -> item(key = "search-error") {
                    // 重试上一次实际搜过的词；文案已区分「网络连接失败」/「服务器繁忙」
                    ErrorState(searchError!!, onRetry = { search(lastSearchQuery.ifBlank { query }) })
                }

                searched && candidates.isEmpty() -> item(key = "empty") {
                    EmptyState("没有搜到结果，换个关键词试试")
                }

                !searched -> item(key = "hint") {
                    Text(
                        "输入关键词搜索网易云曲库",
                        color = AppPalette.muted,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    )
                }

                else -> items(candidates, key = { it.sourceId }) { candidate ->
                    ImportCandidateRow(
                        candidate = candidate,
                        selected = candidate.sourceId == selectedId,
                        imported = candidate.sourceId in importedIds,
                        onClick = { openPreview(candidate) },
                    )
                }
            }
        }
    }
}

/** 预览加载中：一张轻量卡片，说明正在取音源 */
@Composable
private fun PreviewLoadingCard() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(appCardShape(18.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = AppPrimary,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            "正在获取音源信息…（VIP/无版权会稍慢）",
            color = AppPalette.muted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun PreviewErrorCard(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(appCardShape(18.dp))
            .padding(16.dp),
    ) {
        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = AppPalette.surface3),
            ) { Text("关闭", color = AppPalette.muted) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onRetry,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
            ) { Text("重试") }
        }
    }
}

/**
 * 内联预览面板：大封面 + 元数据 + 音源状态 + 试听 + 保存。
 *
 * 保存按钮在「无音源」或「曲库已有」时禁用（任务硬要求）。
 */
@Composable
private fun ImportPreviewPanel(
    preview: ImportPreviewResponse,
    playing: Boolean,
    preparing: Boolean,
    saving: Boolean,
    saveStage: ImportSaveStage,
    transferDone: Long,
    transferTotal: Long?,
    saveError: String?,
    saveRetryable: Boolean,
    onTogglePlay: () -> Unit,
    onRetryPreview: () -> Unit,
    onCancelSave: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val audioState = audioStateOf(preview)
    // 只有 status=ok 且真有直链才允许试听/保存
    val hasAudio = audioState == AudioState.OK
    val alreadyExists = preview.existingSongId != null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .glassPanel(appCardShape(18.dp))
            .padding(14.dp),
    ) {
        Row {
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppPalette.surface3),
                contentAlignment = Alignment.Center,
            ) {
                if (preview.coverUrl != null) {
                    AsyncImage(
                        model = preview.coverUrl,
                        contentDescription = "封面",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text("♪", color = AppPalette.muted, style = MaterialTheme.typography.headlineSmall)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = preview.title.ifBlank { "（未知歌名）" },
                        color = AppPalette.text,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, enabled = !saving) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭预览", tint = AppPalette.muted)
                    }
                }
                Text(
                    text = preview.artist.ifBlank { "未知歌手" },
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = preview.album ?: "未知专辑",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "时长 ${durationText(preview.durationMs)}",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // 音源状态（三态：ok / 无版权 / 服务繁忙）
        when (audioState) {
            AudioState.OK -> Text(
                // 大小未知时给完整说明，别出现「约 未知大小」这种半截文案
                text = "✅ 有可用音源（" + listOfNotNull(
                    preview.br?.let { "${it}k" },
                    preview.sizeBytes?.takeIf { it > 0 }?.let { "约 ${formatMb(it)}" }
                        ?: "大小未知，下载时以实际为准",
                ).joinToString(" · ") + "）",
                color = AppPrimary,
                style = MaterialTheme.typography.bodySmall,
            )

            AudioState.UNAVAILABLE -> Text(
                text = "⚠️ 无可用音源（VIP/版权限制）",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )

            AudioState.ERROR -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    // 服务故障 ≠ 没版权，这里绝不能说「无版权」
                    text = "⏱ " + (preview.audioError?.takeIf { it.isNotBlank() } ?: "音源服务繁忙，请稍后重试"),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onRetryPreview,
                    enabled = !saving,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppPalette.surface3,
                        contentColor = AppPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) { Text("重试", style = MaterialTheme.typography.labelSmall) }
            }
        }
        if (alreadyExists) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "📚 曲库已有：id ${preview.existingSongId}，无需重复导入",
                color = AppPrimary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        saveError?.let {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                // 网络中断 / 服务器繁忙才提供重试；409/422 是业务结论，重试无意义
                if (saveRetryable) {
                    Button(
                        onClick = onSave,
                        enabled = !saving,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppPalette.surface3,
                            contentColor = AppPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) { Text("重试保存", style = MaterialTheme.typography.labelSmall) }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        if (saving) {
            // 直传流程进行中：显示具体阶段 + 百分比 + 取消，而不是只有一个转圈
            SaveProgressBlock(
                stage = saveStage,
                done = transferDone,
                total = transferTotal,
                onCancel = onCancelSave,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasAudio) {
                    if (preparing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = AppPrimary,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("准备中…", color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
                    } else {
                        Button(
                            onClick = onTogglePlay,
                            enabled = true,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AppPrimary.copy(alpha = 0.18f),
                                contentColor = AppPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (playing) "暂停试听" else "试听 ${PREVIEW_SECONDS} 秒",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onSave,
                    enabled = hasAudio && !alreadyExists,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppPrimary,
                        disabledContainerColor = AppPrimary.copy(alpha = 0.35f),
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = when {
                            alreadyExists -> "曲库已有"
                            audioState == AudioState.ERROR -> "音源繁忙"
                            !hasAudio -> "无可用音源"
                            else -> "保存到服务器"
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/**
 * 保存进度块：阶段文案 + 百分比进度条 + 取消。
 *
 * 下载/上传有总量时画确定性进度条；prepare/commit（服务端处理）无法量化，用转圈 + 文案。
 */
@Composable
private fun SaveProgressBlock(
    stage: ImportSaveStage,
    done: Long,
    total: Long?,
    onCancel: () -> Unit,
) {
    val quantifiable = (stage == ImportSaveStage.DOWNLOADING || stage == ImportSaveStage.UPLOADING) &&
        total != null && total > 0
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!quantifiable) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = AppPrimary,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = saveProgressText(stage, done, total),
                color = AppPrimary,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            // 取消：中断下载/上传（临时文件由保存协程的 finally 清理）
            Button(
                onClick = onCancel,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AppPalette.surface3,
                    contentColor = AppPalette.muted,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            ) { Text("取消", style = MaterialTheme.typography.labelSmall) }
        }
        if (stage == ImportSaveStage.DOWNLOADING || stage == ImportSaveStage.UPLOADING) {
            val totalForBar = total?.takeIf { it > 0 }
            if (totalForBar != null) {
                Spacer(Modifier.height(6.dp))
                val fraction = (done.toFloat() / totalForBar.toFloat()).coerceIn(0f, 1f)
                if (LocalIsExpressive.current) {
                    // M3 Expressive：带进度的「波浪」进度条
                    androidx.compose.material3.LinearWavyProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = AppPrimary,
                        trackColor = AppPalette.surface3,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(AppPalette.surface3),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(50))
                                .background(AppPrimary),
                        )
                    }
                }
            }
        }
    }
}

/** 搜索结果行：封面 + 歌名/歌手/专辑 + 时长；保存过的标「已入库」 */
@Composable
private fun ImportCandidateRow(
    candidate: ImportCandidate,
    selected: Boolean,
    imported: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) AppPrimary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(AppPalette.surface3),
            contentAlignment = Alignment.Center,
        ) {
            if (candidate.coverUrl != null) {
                AsyncImage(
                    model = candidate.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text("♪", color = AppPalette.muted, style = MaterialTheme.typography.titleMedium)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = candidate.title.ifBlank { "（未知歌名）" },
                    color = if (selected) AppPrimary else AppPalette.text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (imported) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "已入库",
                        color = AppPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(AppPrimary.copy(alpha = 0.16f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = candidate.artist.ifBlank { "未知歌手" },
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = candidate.album ?: "未知专辑",
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = durationText(candidate.durationMs),
            color = AppPalette.muted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** 毫秒时长 → mm:ss（null / 0 显示 —） */
private fun durationText(durationMs: Long?): String =
    durationMs?.takeIf { it > 0 }?.let { formatDurationMs(it) } ?: "—"

/** 字节 → "X.X MB"（预览大小与传输进度共用） */
private fun formatMb(bytes: Long): String {
    val mb = bytes / 1048576.0
    return if (mb >= 0.1) String.format(java.util.Locale.US, "%.1f MB", mb) else "<0.1 MB"
}

private fun transferPercent(done: Long, total: Long): Int {
    if (total <= 0L) return 0
    return ((done.coerceAtMost(total) * 100) / total).toInt().coerceIn(0, 100)
}

/** 保存各阶段的进度文案（下载/上传给出百分比与实际字节数） */
private fun saveProgressText(stage: ImportSaveStage, done: Long, total: Long?): String = when (stage) {
    ImportSaveStage.PREPARING -> "准备中…（解析音源 + 生成上传地址）"
    ImportSaveStage.DOWNLOADING -> if (total != null && total > 0) {
        "下载中 ${transferPercent(done, total)}%（${formatMb(done)} / ${formatMb(total)}）"
    } else {
        "下载中 ${formatMb(done)}"
    }
    ImportSaveStage.UPLOADING -> if (total != null && total > 0) {
        "上传中 ${transferPercent(done, total)}%（${formatMb(done)} / ${formatMb(total)}）"
    } else {
        "上传中…"
    }
    ImportSaveStage.COMMITTING -> "入库中…"
    ImportSaveStage.LEGACY -> "服务端处理中…（旧版接口，约 10~40 秒）"
    ImportSaveStage.IDLE -> ""
}

/**
 * 音源三态。
 *
 * `ok` = 有直链；`unavailable` = 上游明确没有（VIP/无版权）；`error` = 音源服务故障（可以重试）。
 * 旧版后端没有 `audioStatus` 字段时按 `audioUrl == null` 兜底成 unavailable（保持向后兼容）。
 */
private enum class AudioState { OK, UNAVAILABLE, ERROR }

private fun audioStateOf(preview: ImportPreviewResponse): AudioState = when (preview.audioStatus) {
    "error" -> AudioState.ERROR
    "unavailable" -> AudioState.UNAVAILABLE
    "ok" -> if (preview.audioUrl != null) AudioState.OK else AudioState.UNAVAILABLE
    else -> if (preview.audioUrl != null) AudioState.OK else AudioState.UNAVAILABLE
}

