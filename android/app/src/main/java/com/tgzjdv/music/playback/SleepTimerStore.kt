package com.tgzjdv.music.playback

import android.os.SystemClock
import androidx.media3.common.Player
import com.tgzjdv.music.util.formatDurationMs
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

/**
 * 睡眠定时器状态。
 *
 * @param active 定时器是否生效中
 * @param remainingMs 剩余毫秒（「播完当前曲目」模式不倒计时，恒为 0）
 * @param minutes 选中的分钟数；「播完当前曲目」模式为 null
 * @param stopAfterCurrent 播完当前曲目后暂停
 */
data class SleepTimerState(
    val active: Boolean = false,
    val remainingMs: Long = 0L,
    val minutes: Int? = null,
    val stopAfterCurrent: Boolean = false,
) {
    /** 顶栏小标签文案；未启用时为 null */
    val label: String? get() = when {
        !active -> null
        stopAfterCurrent -> "播完本曲停止"
        else -> "还剩 ${formatDurationMs(remainingMs)}"
    }
}

/**
 * 睡眠定时器：到点暂停播放（不清队列），或「播完当前曲目」后暂停。
 *
 * 为什么不放在 PlaybackService 里：Media3 的会话协议要为此新增自定义 command，
 * 而定时器只需活着到点调一次 `Player.pause()` —— 同进程的 MediaController 足够。
 * 进程被杀时服务本身也没了，所以不做持久化。
 */
object SleepTimerStore {
    private const val TICK_MS = 500L

    /** 分钟倒计时 ticker；用它而不是 Handler，是为了跟 PlayerManager 一样用 StateFlow 驱动 UI */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private var countdown: Job? = null

    /** 按分钟倒计时；到点 `player.pause()` 并复位 */
    fun start(minutes: Int) {
        if (minutes <= 0) return
        cancel()
        val totalMs = minutes * 60_000L
        // 用 elapsedRealtime 而不是 currentTimeMillis：用户手动改系统时间不该让定时器跳变
        val deadline = SystemClock.elapsedRealtime() + totalMs
        _state.value = SleepTimerState(active = true, remainingMs = totalMs, minutes = minutes)
        countdown = scope.launch {
            while (isActive) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0L) {
                    PlayerManager.pause()
                    countdown = null
                    reset()
                    return@launch
                }
                _state.value = _state.value.copy(remainingMs = left)
                delay(TICK_MS)
            }
        }
    }

    /** 播完当前曲目后暂停：不立即暂停，等 PlayerManager 收到曲目转场回调再动手 */
    fun startStopAfterCurrent() {
        cancel()
        _state.value = SleepTimerState(active = true, stopAfterCurrent = true)
    }

    /** 取消定时器（用户点「取消」或到点后复位） */
    fun cancel() {
        countdown?.cancel()
        countdown = null
        reset()
    }

    /**
     * PlayerManager 在曲目转场时调用（MediaController 会把 Player.Listener 回调转发到 App 进程）。
     *
     * 只认「自然播完」：AUTO（播完自动切下一首）与 REPEAT（单曲循环重新开始）。
     * SEEK（用户手动切歌）和 PLAYLIST_CHANGED（替换队列）不算播完，定时器继续等着。
     */
    fun onTrackTransitioned(reason: Int) {
        val s = _state.value
        if (!s.active || !s.stopAfterCurrent) return
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ) {
            return
        }
        PlayerManager.pause()
        reset()
    }

    private fun reset() {
        _state.value = SleepTimerState()
    }

    /** 播放到队列末尾自然结束（此时没有曲目转场回调）：把「播完本曲」状态复位，别留个假倒计时 */
    fun onPlaybackEnded() {
        val s = _state.value
        if (s.active && s.stopAfterCurrent) reset()
    }
}
