package com.tgzjdv.music.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.tgzjdv.music.data.AdminApplyOnlineTagsRequest
import com.tgzjdv.music.data.AdminFetchTagsResponse
import com.tgzjdv.music.data.AdminOnlineApplyFlags
import com.tgzjdv.music.data.AdminOnlineCandidate
import com.tgzjdv.music.data.AdminTagParsed
import com.tgzjdv.music.data.AdminUpdateTagsRequest
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.Song
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.util.formatDurationMs
import kotlinx.coroutines.launch
import com.tgzjdv.music.ui.theme.appCardShape
import com.tgzjdv.music.ui.theme.AppPalette

private const val TAB_LOCAL = 0
private const val TAB_ONLINE = 1

/** 「可写字段」在勾选集合里的键；PATCH / apply-online 只发被勾选的字段 */
private const val FIELD_TITLE = "title"
private const val FIELD_ARTIST = "artist"
private const val FIELD_GENRE = "genre"
private const val FIELD_COVER = "cover"

/**
 * 管理员专用「服务端标签工具」卡片。
 *
 * 两个入口，用顶部分段切换：
 *   ① 本地文件解析（ID3/FLAC，POST fetch-tags → PATCH tags）
 *   ② 网易云搜索（POST fetch-online-tags → POST apply-online-tags）
 *
 * 只在歌曲详情页且 `user.isAdmin == 1` 时才组合进来；真正鉴权在服务端（非管理员 403）。
 */
@Composable
fun AdminTagToolCard(
    songId: Int,
    currentSong: Song,
    onSongUpdated: (Song) -> Unit,
) {
    var tab by remember { mutableIntStateOf(TAB_LOCAL) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(appCardShape(18.dp))
            .padding(14.dp),
    ) {
        Text("🏷 服务端标签工具", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "本地解析音频内嵌标签，或联网搜网易云；勾选后写回服务端",
            color = AppPalette.muted,
            style = MaterialTheme.typography.labelSmall,
        )
        Spacer(Modifier.height(10.dp))
        TagSourceTabs(selected = tab, onSelect = { tab = it })
        Spacer(Modifier.height(10.dp))
        if (tab == TAB_LOCAL) {
            LocalTagSection(songId = songId, currentSong = currentSong, onSongUpdated = onSongUpdated)
        } else {
            OnlineTagSection(songId = songId, currentSong = currentSong, onSongUpdated = onSongUpdated)
        }
    }
}

/** 顶部两段切换：本地文件解析 / 网易云搜索 */
@Composable
private fun TagSourceTabs(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(AppPalette.surface3)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TagSourceTab(
            label = "本地文件解析",
            selected = selected == TAB_LOCAL,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(TAB_LOCAL) },
        )
        TagSourceTab(
            label = "网易云搜索",
            selected = selected == TAB_ONLINE,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(TAB_ONLINE) },
        )
    }
}

@Composable
private fun TagSourceTab(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) AppPrimary else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else AppPalette.muted,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

// ============================================================
// ① 本地文件解析（原有流程）
// ============================================================

@Composable
private fun LocalTagSection(
    songId: Int,
    currentSong: Song,
    onSongUpdated: (Song) -> Unit,
) {
    var loading by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AdminFetchTagsResponse?>(null) }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    /** 让服务端解析音频标签；每次读取都重新拿一遍 coverUrl（服务端预签名 1 小时后失效） */
    fun fetch() {
        scope.launch {
            loading = true
            error = null
            runCatching { ApiClient.adminFetchTags(songId) }
                .onSuccess { res ->
                    result = res
                    // 默认勾选「解析到且与当前值不同」的字段，避免把等价的值再写一遍
                    picked = defaultPicks(res.parsed, currentSong)
                }
                .onFailure { error = it.message }
            loading = false
        }
    }

    fun apply() {
        val res = result ?: return
        val parsed = res.parsed
        val req = AdminUpdateTagsRequest(
            title = parsed.title?.trim()?.takeIf { it.isNotEmpty() && FIELD_TITLE in picked },
            artist = parsed.artist?.trim()?.takeIf { it.isNotEmpty() && FIELD_ARTIST in picked },
            genre = parsed.genre?.trim()?.takeIf { it.isNotEmpty() && FIELD_GENRE in picked },
            // 只发 key：coverUrl 只用于预览，发过去后端也不认
            coverKey = parsed.coverKey?.takeIf { it.isNotBlank() && FIELD_COVER in picked },
        )
        if (req.title == null && req.artist == null && req.genre == null && req.coverKey == null) {
            error = "请至少勾选一个要应用的字段"
            return
        }
        scope.launch {
            applying = true
            error = null
            runCatching { ApiClient.adminUpdateTags(songId, req) }
                .onSuccess { _ ->
                    // 用详情接口重新取整行：PATCH 返回的是服务端原始行，字段集合和 Song 不完全一致
                    runCatching { ApiClient.songDetail(songId) }
                        .onSuccess { onSongUpdated(it.song) }
                    result = null
                    picked = emptySet()
                    Toast.makeText(context, "标签已应用", Toast.LENGTH_SHORT).show()
                }
                .onFailure { error = it.message }
            applying = false
        }
    }

    error?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }

    when {
        loading -> {
            Spacer(Modifier.height(8.dp))
            Text(
                "服务端解析中…（要读文件头，最多十几秒）",
                color = AppPalette.muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        result == null -> {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = { fetch() },
                enabled = !applying,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
            ) { Text("读取服务端标签") }
        }

        else -> {
            val res = result!!
            val parsed = res.parsed
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { fetch() }, enabled = !loading && !applying) {
                    Text("重新读取", color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
                }
            }

            TagFieldRow(
                label = "标题",
                current = res.current.title,
                parsed = parsed.title,
                checked = FIELD_TITLE in picked,
                enabled = !applying,
                onCheckedChange = { picked = togglePick(picked, FIELD_TITLE, it) },
            )
            TagFieldRow(
                label = "歌手",
                current = res.current.artist,
                parsed = parsed.artist,
                checked = FIELD_ARTIST in picked,
                enabled = !applying,
                onCheckedChange = { picked = togglePick(picked, FIELD_ARTIST, it) },
            )
            TagFieldRow(
                label = "流派",
                current = res.current.genre,
                parsed = parsed.genre,
                checked = FIELD_GENRE in picked,
                enabled = !applying,
                onCheckedChange = { picked = togglePick(picked, FIELD_GENRE, it) },
            )
            TagCoverRow(
                parsed = parsed,
                currentSong = currentSong,
                checked = FIELD_COVER in picked,
                enabled = !applying,
                onCheckedChange = { picked = togglePick(picked, FIELD_COVER, it) },
            )

            // 服务端解析到、但 PATCH 契约里没有的字段：只读展示，方便管理员核对
            val readOnly = buildList {
                parsed.album?.takeIf { it.isNotBlank() }?.let { add("专辑 $it") }
                parsed.year?.takeIf { it.isNotBlank() }?.let { add("年份 $it") }
                parsed.track?.takeIf { it.isNotBlank() }?.let { add("音轨 $it") }
            }
            if (readOnly.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "其它解析结果：" + readOnly.joinToString(" · "),
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            // 应用前效果预览：封面左右对比 + 字段前后对照（随勾选实时更新）
            val previewFields = listOf(
                TagPreviewField("标题", res.current.title, parsed.title?.trim(), FIELD_TITLE in picked),
                TagPreviewField("歌手", res.current.artist, parsed.artist?.trim(), FIELD_ARTIST in picked),
                TagPreviewField("流派", res.current.genre, parsed.genre?.trim(), FIELD_GENRE in picked),
            )
            val coverChange = FIELD_COVER in picked && !parsed.coverKey.isNullOrBlank()
            val changeCount = previewFields.count { it.countsAsChange() } + if (coverChange) 1 else 0

            Spacer(Modifier.height(12.dp))
            TagEffectPreview(
                currentCoverUrl = ApiClient.coverUrl(currentSong),
                nextCoverUrl = parsed.coverUrl,
                coverApplied = coverChange,
                coverUnchanged = parsed.coverKey != null && parsed.coverKey == currentSong.coverKey,
                fields = previewFields,
            )

            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { apply() },
                enabled = changeCount > 0 && !applying,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
            ) {
                if (applying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = Color.White,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        applying -> "应用中…"
                        changeCount > 0 -> "应用 $changeCount 项修改"
                        else -> "应用选中字段"
                    },
                )
            }
            if (changeCount == 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    if (picked.isEmpty()) "请先勾选要修改的字段" else "勾选的字段没有实际变化",
                    color = AppPalette.muted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

// ============================================================
// ② 网易云搜索
// ============================================================

@Composable
private fun OnlineTagSection(
    songId: Int,
    currentSong: Song,
    onSongUpdated: (Song) -> Unit,
) {
    // 默认关键词：标题 + 歌手（artist 为空时只用标题）
    var keyword by remember { mutableStateOf(defaultOnlineKeyword(currentSong)) }
    var searching by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<AdminOnlineCandidate>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var pickTitle by remember { mutableStateOf(true) }
    var pickArtist by remember { mutableStateOf(true) }
    var pickCover by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun search() {
        scope.launch {
            searching = true
            error = null
            // keyword 传空 → 服务端用「标题 + 歌手」自动拼
            runCatching { ApiClient.adminFetchOnlineTags(songId, keyword) }
                .onSuccess { res ->
                    candidates = res.candidates
                    query = res.query
                    selectedId = null
                    if (res.candidates.isEmpty()) {
                        error = "网易云没有搜到「${res.query}」，换个关键词试试"
                    }
                }
                .onFailure {
                    error = it.message
                    candidates = emptyList()
                }
            searching = false
        }
    }

    fun applySelected() {
        val candidate = candidates.firstOrNull { it.sourceId == selectedId } ?: return
        if (!pickTitle && !pickArtist && !pickCover) {
            error = "请至少勾选一个要应用的字段"
            return
        }
        val req = AdminApplyOnlineTagsRequest(
            source = "netease",
            sourceId = candidate.sourceId,
            // 显式发 true/false：后端按字段出现与否决定要不要更新
            apply = AdminOnlineApplyFlags(title = pickTitle, artist = pickArtist, cover = pickCover),
        )
        scope.launch {
            applying = true
            error = null
            runCatching { ApiClient.adminApplyOnlineTags(songId, req) }
                .onSuccess { _ ->
                    // 详情页拿最新整行（含新 cover_key，配合 coverUrl 的 ?v= 缓存戳让封面立即刷新）
                    runCatching { ApiClient.songDetail(songId) }
                        .onSuccess { onSongUpdated(it.song) }
                    candidates = emptyList()
                    selectedId = null
                    query = ""
                    Toast.makeText(context, "已应用网易云标签", Toast.LENGTH_SHORT).show()
                }
                .onFailure { error = it.message }
            applying = false
        }
    }

    Text(
        "当前：${currentSong.title} · ${currentSong.displayArtist}",
        color = AppPalette.muted,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(6.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = keyword,
            onValueChange = { keyword = it },
            placeholder = { Text("歌名 + 歌手", color = AppPalette.muted) },
            singleLine = true,
            shape = RoundedCornerShape(50),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = { search() },
            enabled = !searching && !applying,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
        ) { Text(if (searching) "搜索中…" else "搜索") }
    }

    error?.let {
        Spacer(Modifier.height(6.dp))
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }

    if (query.isNotBlank() && candidates.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(
            "「$query」的候选（${candidates.size}）",
            color = AppPalette.muted,
            style = MaterialTheme.typography.labelSmall,
        )
    }

    candidates.forEach { candidate ->
        OnlineCandidateRow(
            candidate = candidate,
            selected = candidate.sourceId == selectedId,
            onClick = {
                selectedId = candidate.sourceId
                pickTitle = true
                pickArtist = candidate.artist.isNotBlank()
                // 服务端拿不到封面地址就可能下载失败，默认只在有 coverUrl 时勾上
                pickCover = candidate.coverUrl != null
            },
        )
    }

    val selectedCandidate = candidates.firstOrNull { it.sourceId == selectedId }
    if (selectedCandidate != null) {
        Spacer(Modifier.height(8.dp))
        Text("应用哪些字段", color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
        OnlinePickRow(
            label = "标题",
            value = selectedCandidate.title,
            checked = pickTitle,
            enabled = !applying,
            onCheckedChange = { pickTitle = it },
        )
        OnlinePickRow(
            label = "歌手",
            value = selectedCandidate.artist,
            checked = pickArtist,
            enabled = !applying,
            onCheckedChange = { pickArtist = it },
        )
        OnlinePickRow(
            label = "封面",
            value = if (selectedCandidate.coverUrl != null) "已获取网易云封面" else "服务端按详情下载封面",
            checked = pickCover,
            enabled = !applying,
            onCheckedChange = { pickCover = it },
        )

        // 应用前效果预览：与本地 Tab 共用同一个组件，只是数据源换成候选
        val previewFields = listOf(
            TagPreviewField("标题", currentSong.title, selectedCandidate.title, pickTitle),
            TagPreviewField("歌手", currentSong.artist, selectedCandidate.artist, pickArtist),
        )
        val changeCount = previewFields.count { it.countsAsChange() } + if (pickCover) 1 else 0

        Spacer(Modifier.height(12.dp))
        TagEffectPreview(
            currentCoverUrl = ApiClient.coverUrl(currentSong),
            nextCoverUrl = selectedCandidate.coverUrl,
            coverApplied = pickCover,
            fields = previewFields,
        )

        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { applySelected() },
            enabled = changeCount > 0 && !applying,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
        ) {
            if (applying) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                when {
                    applying -> "应用中…"
                    changeCount > 0 -> "应用 $changeCount 项修改"
                    else -> "应用网易云标签"
                },
            )
        }
        if (changeCount == 0) {
            Spacer(Modifier.height(4.dp))
            Text(
                if (!pickTitle && !pickArtist && !pickCover) "请先勾选要修改的字段" else "勾选的字段没有实际变化",
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** 候选单选行：radio + 封面缩略图 + 歌名/歌手/专辑 + 时长 */
@Composable
private fun OnlineCandidateRow(
    candidate: AdminOnlineCandidate,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val durationText = candidate.durationMs
        ?.takeIf { it > 0 }
        ?.let { formatDurationMs(it) }
        ?: "—"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) AppPrimary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = AppPrimary, unselectedColor = AppPalette.muted),
        )
        Box(
            modifier = Modifier
                .size(44.dp)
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
            Text(
                text = candidate.title,
                color = if (selected) AppPrimary else AppPalette.text,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${candidate.artist} · ${candidate.album ?: "未知专辑"}",
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(durationText, color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
    }
}

/** 网易云要应用的字段勾选行 */
@Composable
private fun OnlinePickRow(
    label: String,
    value: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = AppPrimary, uncheckedColor = AppPalette.muted),
        )
        Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
            Text(label, color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
            Text(
                text = value.ifBlank { "（空）" },
                color = AppPrimary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ============================================================
// 共用小组件 / 工具函数
// ============================================================

/** 可写文本字段：勾选框 + 「当前值 / 解析值」对比；服务端没解析到就置灰 */
@Composable
private fun TagFieldRow(
    label: String,
    current: String,
    parsed: String?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val parsedValue = parsed?.trim()?.takeIf { it.isNotEmpty() }
    val hasValue = parsedValue != null
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked && hasValue,
            onCheckedChange = onCheckedChange,
            enabled = enabled && hasValue,
            colors = CheckboxDefaults.colors(checkedColor = AppPrimary, uncheckedColor = AppPalette.muted),
        )
        Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
            Text(
                text = "$label 当前：${current.ifBlank { "（空）" }}",
                color = AppPalette.muted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (parsedValue == null) {
                Text("未解析到", color = AppPalette.muted, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    text = "解析：$parsedValue",
                    color = AppPrimary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 封面字段：勾选框 + 缩略图预览（新封面优先用服务端现签的 coverUrl） */
@Composable
private fun TagCoverRow(
    parsed: AdminTagParsed,
    currentSong: Song,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val hasNewCover = !parsed.coverKey.isNullOrBlank()
    val previewUrl = parsed.coverUrl?.takeIf { it.isNotBlank() }
    // 没有新封面预览时退回当前封面，至少能看出「换的是哪首的封面」
    val thumbUrl = previewUrl ?: ApiClient.coverUrl(currentSong)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled && hasNewCover) { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked && hasNewCover,
            onCheckedChange = onCheckedChange,
            enabled = enabled && hasNewCover,
            colors = CheckboxDefaults.colors(checkedColor = AppPrimary, uncheckedColor = AppPalette.muted),
        )
        Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
            Text("封面", color = AppPalette.muted, style = MaterialTheme.typography.labelSmall)
            Text(
                text = when {
                    !hasNewCover -> "未解析到内嵌封面"
                    previewUrl != null -> "解析到新封面（${parsed.coverMime ?: "图片"}）"
                    else -> "解析到新封面，应用后生效"
                },
                color = if (hasNewCover) AppPrimary else AppPalette.muted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (thumbUrl != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(AppPalette.surface3),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = thumbUrl,
                    contentDescription = "封面预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** 首次勾选：解析到且和当前值不同的字段 */
private fun defaultPicks(parsed: AdminTagParsed, current: Song): Set<String> = buildSet {
    if (parsed.title?.trim()?.let { it.isNotEmpty() && it != current.title } == true) add(FIELD_TITLE)
    if (parsed.artist?.trim()?.let { it.isNotEmpty() && it != current.artist } == true) add(FIELD_ARTIST)
    if (parsed.genre?.trim()?.let { it.isNotEmpty() && it != current.genre } == true) add(FIELD_GENRE)
    if (!parsed.coverKey.isNullOrBlank()) add(FIELD_COVER)
}

private fun togglePick(picks: Set<String>, field: String, checked: Boolean): Set<String> =
    if (checked) picks + field else picks - field

/** 网易云默认搜索词：标题 + 歌手（歌手为空就只用标题） */
private fun defaultOnlineKeyword(song: Song): String =
    listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" ").ifBlank { song.title }
