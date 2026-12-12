package com.tgzjdv.music.playback

import android.media.audiofx.Visualizer
import android.util.Log

/**
 * 真实音频频谱（FFT）采集。
 *
 * 为什么放在 service 侧：
 *   ExoPlayer 跑在 [PlaybackService] 里，`audioSessionId` 只有那边拿得到；
 *   UI 进程通过这个单例读取最新的频谱幅值即可。
 *
 * 注意：
 *   - `android.media.audiofx.Visualizer` 需要 **RECORD_AUDIO** 权限（系统隐私要求），
 *     所以由 UI 在进入沉浸歌词时申请，授权后调用 [setEnabled] 才会真正创建。
 *   - 只在沉浸歌词模式下开启，退出即释放，避免常驻耗电。
 */
object AudioSpectrum {
    private const val TAG = "AudioSpectrum"

    /** 最新一帧 FFT 幅值（0..1），空数组表示不可用 */
    @Volatile
    private var magnitudes: FloatArray = FloatArray(0)

    @Volatile
    private var visualizer: Visualizer? = null

    @Volatile
    private var sessionId: Int = 0

    @Volatile
    var enabled: Boolean = false
        private set

    /** 是否真的拿到了数据（UI 用来决定用真频谱还是回退） */
    val hasData: Boolean get() = magnitudes.isNotEmpty()

    fun snapshot(): FloatArray = magnitudes

    /** 播放服务拿到 audioSessionId 后调用（含 onAudioSessionIdChanged） */
    fun setSessionId(id: Int) {
        if (id == sessionId) return
        sessionId = id
        if (enabled) restart()
    }

    /** 进入沉浸模式且已授权时开启；退出时关闭 */
    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (value) restart() else release()
    }

    private fun restart() {
        release()
        val sid = sessionId
        if (sid == 0) return
        runCatching {
            val v = Visualizer(sid)
            runCatching {
                v.captureSize = Visualizer.getCaptureSizeRange().last()
            }
            v.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int,
                    ) = Unit

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int,
                    ) {
                        if (fft == null || fft.isEmpty()) return
                        // fft 是复数序列：[re0, im0, re1, im1, ...]，每个分量是有符号字节
                        val bins = fft.size / 2
                        val out = FloatArray(bins)
                        for (i in 0 until bins) {
                            val re = fft[2 * i].toInt() / 128f
                            val im = fft[2 * i + 1].toInt() / 128f
                            out[i] = kotlin.math.hypot(re, im).coerceIn(0f, 1f)
                        }
                        magnitudes = out
                    }
                },
                Visualizer.getMaxCaptureRate(),
                /* waveform = */ false,
                /* fft = */ true,
            )
            v.enabled = true
            visualizer = v
            Log.i(TAG, "Visualizer attached, session=$sid size=${v.captureSize}")
        }.onFailure {
            Log.w(TAG, "Visualizer unavailable: ${it.message}")
            magnitudes = FloatArray(0)
        }
    }

    private fun release() {
        runCatching {
            visualizer?.enabled = false
            visualizer?.release()
        }
        visualizer = null
        magnitudes = FloatArray(0)
    }
}
