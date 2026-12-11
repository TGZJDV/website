package com.tgzjdv.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.tgzjdv.music.data.DeepLinkBus
import com.tgzjdv.music.playback.PlayerManager
import com.tgzjdv.music.session.AppSession
import com.tgzjdv.music.ui.AppRoot
import com.tgzjdv.music.ui.theme.FamousMusicTheme
import com.tgzjdv.music.ui.theme.NavStyleStore
import com.tgzjdv.music.ui.theme.ThemeModeStore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 连接后台播放服务（MediaSession）
        PlayerManager.connect(this)
        // 冷启动入口：NFC 标签 / App Links / 自定义 scheme 都会走到这里
        handleDeepLink(intent)
        setContent {
            // 外观风格：经典 / 液态玻璃 / M3 Expressive（设置页可切，NavStyleStore 持久化）
            val navStyle by NavStyleStore.style.collectAsState()
            // 明暗模式（只作用于 M3 Expressive）
            val themeMode by ThemeModeStore.mode.collectAsState()
            FamousMusicTheme(style = navStyle, themeMode = themeMode) {
                LaunchedEffect(Unit) { AppSession.refresh() }
                NotificationPermission()
                AppRoot()
            }
        }
    }

    /** singleTop：App 已在运行时贴标签走这里（不会重建 Activity） */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 必须 setIntent：否则后续 getIntent() 拿到的还是旧 intent
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val songId = extractSongId(intent) ?: return
        DeepLinkBus.push(songId)
    }

    /**
     * 解析三种形态：
     *   ① App Links / 普通链接：`https://music.tgzjdv.cn/song/123`
     *   ② 自定义 scheme 兜底：`tgzjdvmusic://song/123`
     *   ③ NFC `NDEF_DISCOVERED`：URI 记录在 intent.data，或需要从 EXTRA_NDEF_MESSAGES 里取
     */
    private fun extractSongId(intent: Intent?): Int? {
        if (intent == null) return null

        // ① intent.data：App Links / 自定义 scheme / NDEF 的 URI 记录都会放在这里
        parseSongUri(intent.data)?.let { return it }

        // ③ 兜底：从 NDEF 消息的第一条 URI 记录里取
        @Suppress("DEPRECATION")
        val messages = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES) ?: return null
        for (item in messages) {
            val message = item as? NdefMessage ?: continue
            for (record in message.records) {
                val uri = runCatching { record.toUri() }.getOrNull() ?: continue
                parseSongUri(uri)?.let { return it }
            }
        }
        return null
    }

    /** 从 URI 里取歌曲 id：只认 `/song/<id>` 这一种路径 */
    private fun parseSongUri(uri: Uri?): Int? {
        if (uri == null) return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val segments = uri.pathSegments
        val candidate: String? = when (scheme) {
            // https://music.tgzjdv.cn/song/123
            "https", "http" -> {
                if (segments.size >= 2 && segments[0] == "song") segments[1] else null
            }
            // tgzjdvmusic://song/123（host = song，path = /123）
            "tgzjdvmusic" -> {
                when {
                    uri.host == "song" -> segments.firstOrNull()
                    segments.size >= 2 && segments[0] == "song" -> segments[1]
                    else -> null
                }
            }
            else -> null
        }
        return candidate?.toIntOrNull()?.takeIf { it > 0 }
    }
}

/** Android 13+ 需要运行时请求通知权限（否则播放通知不显示） */
@Composable
private fun NotificationPermission() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
