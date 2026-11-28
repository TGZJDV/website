package com.tgzjdv.music.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 深链（NFC 标签 / App Links / 自定义 scheme）→ UI 的中转站。
 *
 * 为什么用 StateFlow 而不是回调：`MainActivity.onCreate` 里解析到的深链可能早于
 * `AppRoot` 组合完成（冷启动贴标签场景），必须先把 id 存下来，等 UI 起来再消费。
 * 消费后立刻置 null，避免 Activity 重建/重组时重复触发播放。
 */
object DeepLinkBus {
    private val _pendingSongId = MutableStateFlow<Int?>(null)
    val pendingSongId: StateFlow<Int?> = _pendingSongId.asStateFlow()

    /** MainActivity 解析到歌曲 id 后调用 */
    fun push(songId: Int) {
        if (songId > 0) _pendingSongId.value = songId
    }

    /** UI 处理完（或放弃）后清空，返回之前待处理的 id */
    fun consume(): Int? {
        val id = _pendingSongId.value
        if (id != null) _pendingSongId.value = null
        return id
    }
}
