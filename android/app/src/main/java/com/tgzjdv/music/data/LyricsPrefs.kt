package com.tgzjdv.music.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 歌词显示偏好。
 *
 * 目前只有一项：译文开关。用 [mutableStateOf] 暴露，Compose 直接读即可自动重组，
 * 竖屏播放页与横屏沉浸页共用同一个状态，改一处两边同时生效。
 */
object LyricsPrefs {
    private const val PREF = "lyrics_prefs"
    private const val KEY_TRANSLATION = "show_translation"

    /** 是否显示歌词译文 */
    var showTranslation by mutableStateOf(true)
        private set

    private var appContext: Context? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        showTranslation = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_TRANSLATION, true)
    }

    fun update(value: Boolean) {
        showTranslation = value
        appContext?.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            ?.edit()
            ?.putBoolean(KEY_TRANSLATION, value)
            ?.apply()
    }

    fun toggleTranslation() = update(!showTranslation)
}
