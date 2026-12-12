package com.tgzjdv.music.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 沉浸歌词「是否占满整屏」的全局标记。
 *
 * 为什么需要它：
 *   AppNav 里的 `NavHost` 带 `padding(Scaffold innerPadding)`，
 *   横屏时 innerPadding 含**左侧 80px 的状态栏 inset**，
 *   于是沉浸覆盖层被挤在这 80px 里，左边露出页面底色（截图那条白）。
 *   沉浸开启时把 Scaffold 的 contentWindowInsets / NavHost padding 清零，
 *   覆盖层就能真正铺满整屏 —— 和游戏一样画到挖孔区。
 */
object ImmersiveUi {
    var fullscreen by mutableStateOf(false)
}