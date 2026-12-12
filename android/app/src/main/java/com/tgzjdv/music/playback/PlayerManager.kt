package com.tgzjdv.music.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.AppJson
import com.tgzjdv.music.data.Song
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 播放器 UI 状态 */
data class PlayerUiState(
    val song: Song? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val hasNext: Boolean = false,
    val hasPrev: Boolean = false,
    /** Player.REPEAT_MODE_OFF / ALL / ONE */
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    /** 当前曲目是否已收藏 —— 取自媒体元数据的 RATING，是全局唯一真源 */
    val favorited: Boolean = false,
    val connected: Boolean = false,
    val error: String? = null,
)

/**
 * 播放控制器（App 级单例）：
 * 连接 [PlaybackService]，向 Compose UI 暴露状态与控制方法。
 */
@UnstableApi
object PlayerManager {
    private const val EXTRA_SONG = "song_json"

    private var controller: MediaController? = null
    private var connectFuture: ListenableFuture<MediaController>? = null

    /** 已收藏曲目缓存（用于媒体元数据的 heart rating 状态） */
    private val favoriteIds = mutableSetOf<Int>()

    /** 同步收藏状态到当前曲目元数据（供系统媒体控件显示心形按钮状态） */
    fun setFavorite(songId: Int, favorited: Boolean) {
        val changed = if (favorited) favoriteIds.add(songId) else favoriteIds.remove(songId)
        if (!changed) return
        val c = controller ?: return
        val index = c.currentMediaItemIndex
        val item = c.currentMediaItem ?: return
        if (item.mediaId.toIntOrNull() != songId) return
        // 元数据里已经是目标状态就不要再 replaceMediaItem：
        // 它会让控制器的 timeline 短暂抖动（当前下标瞬跳到 0），UI 会闪出错误的歌
        val current = (item.mediaMetadata.userRating as? HeartRating)?.isHeart == true
        if (current == favorited) return
        val newItem = item.buildUpon()
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setUserRating(HeartRating(favorited))
                    .setOverallRating(HeartRating(favorited))
                    .build()
            )
            .build()
        c.replaceMediaItem(index, newItem)
    }

    // ---------- 原子随身听（vivo）协议 ----------

    /** Player 的循环/随机状态 → 随身听 LOOP_MODE：1=列表 2=单曲 3=随机 */
    private fun vivoLoopModeOf(player: Player): Int = when {
        player.shuffleModeEnabled -> VivoWidget.LOOP_RANDOM
        player.repeatMode == Player.REPEAT_MODE_ONE -> VivoWidget.LOOP_SINGLE
        else -> VivoWidget.LOOP_LIST
    }

    private fun currentVivoLoopMode(): Int =
        controller?.let { vivoLoopModeOf(it) } ?: VivoWidget.LOOP_LIST

    /**
     * 循环/随机变化后，把新的 LOOP_MODE 写回当前曲目元数据（原子随身听会回读）。
     *
     * ⚠️ 血泪教训：`replaceMediaItem` 在播放中会把「当前曲目」短暂替换/重置，
     *    实测播放位置会瞬间跳到列表第一首 → 播放页整页换成另一首歌（亮色封面）→ 白闪一下。
     *    所以：
     *      - **播放中一律不重建条目**，只记录待写入的标记；
     *      - 暂停时、或下一首切歌时（重建队列/换曲）再补写。
     *    代价：播放中切循环，vivo 随身听图标要等下一次暂停/切歌才更新 —— 但不会再闪。
     */
    private var pendingVivoLoopMode: Int = -1

    private fun refreshVivoLoopMode() {
        val c = controller ?: return
        val target = vivoLoopModeOf(c)
        val item = c.currentMediaItem ?: return
        if (item.mediaMetadata.extras?.getInt(VivoWidget.META_LOOP_MODE, -1) == target) return
        // 播放中先存起来，等安全时机再写
        if (c.isPlaying || c.playbackState == Player.STATE_BUFFERING) {
            pendingVivoLoopMode = target
            return
        }
        writeVivoLoopMode(item, target)
        pendingVivoLoopMode = -1
    }

    /** 真正把 LOOP_MODE 写进当前条目（仅暂停态调用） */
    private fun writeVivoLoopMode(item: MediaItem, target: Int) {
        val c = controller ?: return
        val extras = Bundle().apply {
            putAll(item.mediaMetadata.extras ?: Bundle())
            putInt(VivoWidget.META_LOOP_MODE, target)
        }
        val newItem = item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
        c.replaceMediaItem(c.currentMediaItemIndex, newItem)
    }

    /** 暂停/换曲后补写待处理的循环标记 */
    private fun flushPendingVivoLoopMode() {
        val target = pendingVivoLoopMode
        if (target < 0) return
        val c = controller ?: return
        if (c.isPlaying) return
        val item = c.currentMediaItem ?: return
        writeVivoLoopMode(item, target)
        pendingVivoLoopMode = -1
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null

    /**
     * 最近一次解析成功的曲目。
     *
     * 为什么需要：切换循环模式时 [refreshVivoLoopMode] 会 `replaceMediaItem` 重建当前曲目，
     * 这一瞬间 controller.currentMediaItem 为 null → 若直接把 song 置空，
     * 播放页会闪一帧"当前没有正在播放的歌曲"（浅色页 = 白闪）。
     */
    private var lastSong: Song? = null

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = syncState()

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _state.value = _state.value.copy(error = "播放失败：${error.errorCodeName}")
        }

        /** 循环/随机变化时，把新的 LOOP_MODE 写回曲目元数据（供原子随身听回读） */
        override fun onRepeatModeChanged(repeatMode: Int) = refreshVivoLoopMode()

        /** 睡眠定时器「播完当前曲目停止」：转场事件由 MediaController 转发过来，判定逻辑在 SleepTimerStore */
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
            SleepTimerStore.onTrackTransitioned(reason)

        /** 队列播到末尾时没有曲目转场事件，用播放状态兜底复位睡眠定时器状态 */
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) SleepTimerStore.onPlaybackEnded()
            if (playbackState == Player.STATE_READY) flushPendingVivoLoopMode()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) flushPendingVivoLoopMode()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = refreshVivoLoopMode()
    }

    /** 在 Activity/Application 中调用一次（主线程） */
    fun connect(context: Context) {
        appContext = context.applicationContext
        if (controller != null || connectFuture != null) return
        val ctx = context.applicationContext
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        connectFuture = future
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c != null) {
                controller = c
                c.addListener(listener)
                syncState()
                startTicker()
            }
        }, MoreExecutors.directExecutor())
    }

    fun release() {
        ticker?.cancel()
        controller?.removeListener(listener)
        connectFuture?.let { MediaController.releaseFuture(it) }
        connectFuture = null
        controller = null
        _state.value = PlayerUiState()
    }

    // ---------- 控制 ----------

    fun playQueue(songs: List<Song>, startIndex: Int = 0) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        val items = songs.map { toMediaItem(it) }
        c.setMediaItems(items, startIndex.coerceIn(0, songs.lastIndex), 0L)
        // 设置播放列表标题（系统媒体控件/原子随身听展示用）
        c.playlistMetadata = MediaMetadata.Builder()
            .setTitle("TGZJDV's Music 播放列表")
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()
        c.prepare()
        c.play()
        syncState()
    }

    /** 播放单曲；若当前队列已包含该曲目则直接跳转过去 */
    fun playSong(song: Song, queue: List<Song>? = null) {
        val c = controller ?: return
        val list = queue?.takeIf { it.isNotEmpty() } ?: listOf(song)
        val index = list.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        // 队列与当前一致时只切歌，避免重建播放列表打断播放
        val currentIds = (0 until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toIntOrNull() }
        if (currentIds == list.map { it.id }) {
            c.seekTo(index, 0L)
            c.play()
            syncState()
            return
        }
        playQueue(list, index)
    }

    fun toggle() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
        syncState()
    }

    /** 暂停播放（睡眠定时器到点用）。只 pause，不清队列 —— 用户点一下播放就能接着放 */
    fun pause() {
        controller?.pause()
        syncState()
    }

    fun next() {
        controller?.let {
            if (it.currentMediaItemIndex < it.mediaItemCount - 1) {
                it.seekToNextMediaItem()
            } else {
                it.seekTo(0, 0L) // 循环回第一首
            }
            it.play()
        }
    }

    fun prev() {
        controller?.let {
            if (it.currentPosition > 3000) it.seekTo(0L)
            else if (it.currentMediaItemIndex > 0) it.seekToPreviousMediaItem()
            else it.seekTo(0L)
        }
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
        syncState()
    }

    /** 循环模式：关 → 列表循环 → 单曲循环 → 关 */
    fun cycleRepeatMode() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        syncState()
    }

    fun setRepeatMode(mode: Int) {
        controller?.repeatMode = mode
        syncState()
    }

    fun currentQueue(): List<Song> {
        val c = controller ?: return emptyList()
        return (0 until c.mediaItemCount).mapNotNull { songOf(c.getMediaItemAt(it)) }
    }

    fun stop() {
        controller?.apply {
            stop()
            clearMediaItems()
        }
        syncState()
    }

    // ---------- 内部 ----------

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                if (controller?.isPlaying == true) syncState()
                delay(500)
            }
        }
    }

    private fun syncState() {
        val c = controller
        if (c == null) {
            _state.value = PlayerUiState()
            return
        }
        val curItem = c.currentMediaItem
        val parsed = curItem?.let { songOf(it) }
        if (parsed != null) lastSong = parsed
        // replaceMediaItem 过程中 curItem/parsed 会短暂为 null：只要队列还在就用缓存兜底，避免 UI 闪空
        val song = parsed ?: if (c.mediaItemCount > 0) lastSong else null

        // 探针：只在「控制器看到的当前曲目」发生变化时记录，用于排查切歌时 UI 显示错歌
        val key = "${c.currentMediaItemIndex}|${curItem?.mediaId}|${song?.id}:${song?.title}"
        if (key != lastLoggedKey) {
            lastLoggedKey = key
            probe("syncState idx=${c.currentMediaItemIndex}/${c.mediaItemCount} mediaId=${curItem?.mediaId} song=${song?.id}:${song?.title} extras=${curItem?.mediaMetadata?.extras?.keySet()}")
        } else if (song == null && curItem != null) {
            probe("syncState song=null mediaId=${curItem.mediaId} title=${curItem.mediaMetadata.title}")
        }

        val fallbackDuration = (song?.duration ?: 0).toLong() * 1000L
        _state.value = PlayerUiState(
            song = song,
            isPlaying = c.isPlaying,
            positionMs = c.currentPosition.coerceAtLeast(0L),
            durationMs = if (c.duration > 0) c.duration else fallbackDuration,
            bufferedMs = c.bufferedPosition.coerceAtLeast(0L),
            hasNext = c.currentMediaItemIndex < c.mediaItemCount - 1,
            hasPrev = c.currentMediaItemIndex > 0,
            repeatMode = c.repeatMode,
            // 收藏状态只认媒体元数据：这样 App 内点收藏、原子随身听点收藏、
            // 以及切歌后的真实状态，三者会自动保持一致
            favorited = (c.currentMediaItem?.mediaMetadata?.userRating as? HeartRating)?.isHeart == true,
            connected = true,
        )
    }

    private fun songOf(item: MediaItem): Song? {
        val raw = item.mediaMetadata.extras?.getString(EXTRA_SONG) ?: return null
        return runCatching { AppJson.instance.decodeFromString(Song.serializer(), raw) }.getOrNull()
    }

    // ---------- 临时探针（排查切歌时 UI 显示错歌） ----------

    @Volatile
    private var appContext: Context? = null
    private var lastLoggedKey: String? = null

    private fun probe(msg: String) {
        val ctx = appContext ?: return
        runCatching {
            java.io.File(ctx.getExternalFilesDir(null), "probe.log")
                .appendText("${System.currentTimeMillis()} PM $msg\n")
        }
    }

    private fun toMediaItem(song: Song): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_SONG, AppJson.instance.encodeToString(Song.serializer(), song))
            putString("genre", song.genre)
            putString("uploader", song.uploaderName ?: "")
            // 原子随身听：声明全量能力位，循环/收藏/播放列表按钮才会点亮
            putInt(VivoWidget.META_SUPPORT_EVENT, VivoWidget.SUPPORT_ALL)
            putInt(VivoWidget.META_LOOP_MODE, currentVivoLoopMode())
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.displayArtist)
            .setAlbumTitle(song.genre.ifBlank { "TGZJDV's Music" })
            .setGenre(song.genre)
            .setArtworkUri(ApiClient.coverUrl(song)?.toUri())
            .setIsBrowsable(false)
            .setIsPlayable(true)
            // 声明支持“收藏”（HEART）：系统媒体控件/原子随身听据此决定是否显示心形收藏按钮
            .setUserRating(HeartRating(favoriteIds.contains(song.id)))
            .setOverallRating(HeartRating(favoriteIds.contains(song.id)))
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(song.id.toString())
            .setUri(ApiClient.streamUrl(song.id))
            .setMediaMetadata(metadata)
            .build()
    }
}
