package com.tgzjdv.music.ui.screens

import android.content.Context
import android.content.ContextWrapper
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.Song
import com.tgzjdv.music.ui.components.GlassIconButton
import com.tgzjdv.music.ui.components.LoadingBox
import com.tgzjdv.music.ui.components.SongCover
import com.tgzjdv.music.ui.components.glassPanel
import com.tgzjdv.music.ui.theme.AppMuted
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.AppSurface3
import com.tgzjdv.music.ui.theme.AppText
import java.io.IOException
import com.tgzjdv.music.ui.theme.appCardShape

/** 写进 NFC 标签的地址：装了 App 走 App Links / NDEF 直达播放，没装就落到网页版 */
private const val SONG_URL_PREFIX = "https://music.tgzjdv.cn/song/"

/** 写入页的四个状态 */
private enum class NfcPhase { IDLE, WAITING, WRITING, SUCCESS, ERROR }

/** 写入结果（失败带可读原因） */
private sealed interface NfcWriteOutcome {
    data object Success : NfcWriteOutcome
    data class Failure(val message: String) : NfcWriteOutcome
}

/**
 * 把歌曲写入 NFC 标签：贴一下标签 → 打开 App 直接播放这首歌。
 *
 * 实现要点：
 * - 只有在本页 `enableReaderMode`，离开页面（onDispose / ON_STOP）一定 `disableReaderMode`；
 * - 先走 `Ndef`（已格式化标签），再走 `NdefFormatable`（空白标签），否则给出「不支持 NDEF」；
 * - `ReaderCallback` 在 binder 线程回调，写入完成后用主线程 Handler 回传 UI 状态。
 */
@Composable
fun NfcWriteScreen(songId: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val nfcAdapter = remember(context) {
        context.getSystemService(NfcManager::class.java)?.defaultAdapter
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var song by remember { mutableStateOf<Song?>(null) }
    var loading by remember { mutableStateOf(true) }
    var phase by remember { mutableStateOf(NfcPhase.IDLE) }
    var resultMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(songId) {
        loading = true
        runCatching { ApiClient.songDetail(songId) }
            .onSuccess { song = it.song }
            .onFailure {
                phase = NfcPhase.ERROR
                resultMessage = "歌曲不存在或已删除"
            }
        loading = false
    }

    /** 关闭读取模式（幂等；离开页面/取消/写完后都调） */
    fun stopReading() {
        val act = activity ?: return
        runCatching { nfcAdapter?.disableReaderMode(act) }
    }

    fun startReading() {
        val adapter = nfcAdapter
        val act = activity
        if (adapter == null || act == null) {
            phase = NfcPhase.ERROR
            resultMessage = "此设备不支持 NFC"
            return
        }
        resultMessage = null
        phase = NfcPhase.WAITING
        // 常见标签类型都收（A/B/F/V）。
        // 注意这里**不能**加 FLAG_READER_SKIP_NDEF_CHECK：跳过系统 NDEF 检测后，
        // 回调里的 Tag 不会带 Ndef/NdefFormatable 技术对象，Ndef.get(tag) 会一直为 null。
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V
        val callback = NfcAdapter.ReaderCallback { tag ->
            mainHandler.post { phase = NfcPhase.WRITING }
            val outcome = writeSongUri(tag, songId)
            mainHandler.post {
                phase = if (outcome is NfcWriteOutcome.Success) NfcPhase.SUCCESS else NfcPhase.ERROR
                resultMessage = (outcome as? NfcWriteOutcome.Failure)?.message
                // 一次只写一张：写完（无论成败）都关掉读取，想再来一次点「重新写入」
                stopReading()
            }
        }
        val ok = runCatching { adapter.enableReaderMode(act, callback, flags, null) }.isSuccess
        if (!ok) {
            phase = NfcPhase.ERROR
            resultMessage = "无法开启 NFC 读取，请确认系统 NFC 开关已打开"
        }
    }

    // 页面生命周期：停止/离开时必须关掉 reader mode，避免后台一直读卡
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stopReading()
                if (phase == NfcPhase.WAITING || phase == NfcPhase.WRITING) phase = NfcPhase.IDLE
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            stopReading()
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
                tint = AppMuted,
            )
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("写入 NFC 标签", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("贴一下标签，打开 App 播放这首歌", color = AppMuted, style = MaterialTheme.typography.labelSmall)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (loading) {
                LoadingBox()
            } else {
                val target = song
                if (target != null) {
                    // 目标歌曲卡片
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassPanel(appCardShape(16.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SongCover(song = target, size = 72.dp, corner = 10.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = target.title,
                                color = AppText,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = target.displayArtist,
                                color = AppMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // 说明
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(34.dp).clip(CircleShape).background(AppPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Nfc, contentDescription = null, tint = AppPrimary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("把标签贴到手机背面的 NFC 感应区", color = AppText, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "写入后，任何支持 NFC 的手机一贴就会打开这首歌（没装 App 会打开网页版）",
                            color = AppMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // 状态卡片
                val statusText = when (phase) {
                    NfcPhase.IDLE -> null
                    NfcPhase.WAITING -> "等待贴标签…（把标签贴到手机背面）"
                    NfcPhase.WRITING -> "正在写入…（请保持标签贴住几秒）"
                    NfcPhase.SUCCESS -> "✅ 写入成功，贴一下试试"
                    NfcPhase.ERROR -> "❌ " + (resultMessage ?: "写入失败")
                }
                if (statusText != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassPanel(appCardShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (phase == NfcPhase.WAITING || phase == NfcPhase.WRITING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = AppPrimary,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(
                            text = statusText,
                            color = when (phase) {
                                NfcPhase.SUCCESS -> AppPrimary
                                NfcPhase.ERROR -> MaterialTheme.colorScheme.error
                                else -> AppText
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // 标签地址（方便排查写进去的内容）
                Text(
                    text = "将写入：" + SONG_URL_PREFIX + songId,
                    color = AppMuted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(16.dp))

                val nfcUnavailable = nfcAdapter == null
                if (nfcUnavailable) {
                    Text(
                        "此设备不支持 NFC，无法写入标签",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                }

                when (phase) {
                    NfcPhase.WAITING, NfcPhase.WRITING -> {
                        Button(
                            onClick = {
                                stopReading()
                                phase = NfcPhase.IDLE
                            },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = AppSurface3),
                        ) { Text("取消", color = AppText) }
                    }

                    else -> {
                        Button(
                            onClick = { startReading() },
                            enabled = !nfcUnavailable && song != null,
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AppPrimary,
                                disabledContainerColor = AppPrimary.copy(alpha = 0.35f),
                            ),
                        ) {
                            Text(
                                when (phase) {
                                    NfcPhase.SUCCESS, NfcPhase.ERROR -> "重新写入"
                                    else -> "开始写入"
                                },
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/**
 * 写 NDEF：优先已格式化标签（Ndef），空白标签走 NdefFormatable，其余明确报不支持。
 *
 * 写**两条 URI 记录**（按优先级）：
 *   1) `tgzjdvmusic://song/<id>`  —— 自定义 scheme，不需要 App Links 验证，装了 App 就一定进 App
 *   2) `https://music.tgzjdv.cn/song/<id>` —— 没装 App 时由浏览器打开网页版兜底
 * 实测 App Links 在部分机型上验证状态会停在 1024（未通过），所以不能只依赖 https 记录。
 */
private fun writeSongUri(tag: Tag, songId: Int): NfcWriteOutcome {
    val message = try {
        NdefMessage(
            arrayOf(
                NdefRecord.createUri("tgzjdvmusic://song/$songId"),
                NdefRecord.createUri("https://music.tgzjdv.cn/song/$songId"),
            )
        )
    } catch (e: Exception) {
        return NfcWriteOutcome.Failure("生成 NDEF 消息失败：${e.message ?: e.javaClass.simpleName}")
    }
    return try {
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            if (!ndef.isWritable) {
                return NfcWriteOutcome.Failure("该标签是只读的，无法写入（换一张可写标签）")
            }
            ndef.connect()
            try {
                // 容量校验要放在 connect 之后：部分标签未连接时 maxSize 不可靠
                val needed = message.toByteArray().size
                val capacity = ndef.maxSize
                if (needed > capacity) {
                    return NfcWriteOutcome.Failure("标签容量不足：需要 $needed 字节，标签只有 $capacity 字节")
                }
                ndef.writeNdefMessage(message)
                NfcWriteOutcome.Success
            } finally {
                runCatching { ndef.close() }
            }
        } else {
            val formatable = NdefFormatable.get(tag)
            if (formatable == null) {
                NfcWriteOutcome.Failure("该标签不支持 NDEF（不是 NFC Forum 标准标签）")
            } else {
                try {
                    formatable.connect()
                    formatable.format(message)
                    NfcWriteOutcome.Success
                } finally {
                    runCatching { formatable.close() }
                }
            }
        }
    } catch (e: TagLostException) {
        NfcWriteOutcome.Failure("写入中断：标签离开太早，请贴稳后重试")
    } catch (e: IOException) {
        NfcWriteOutcome.Failure("写入失败：${e.message ?: "I/O 错误"}（标签可能被移走或为只读）")
    } catch (e: FormatException) {
        NfcWriteOutcome.Failure("该标签格式不支持写入（FormatException）")
    } catch (e: SecurityException) {
        NfcWriteOutcome.Failure("没有 NFC 权限或被系统限制")
    } catch (e: Exception) {
        NfcWriteOutcome.Failure("写入失败：${e.message ?: e.javaClass.simpleName}")
    }
}

/** 从任意 Context 找到宿主 Activity（enableReaderMode 需要 Activity） */
private fun Context.findActivity(): ComponentActivity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is ComponentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
