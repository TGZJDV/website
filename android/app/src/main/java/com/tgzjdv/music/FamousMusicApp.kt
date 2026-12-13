package com.tgzjdv.music

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.BackgroundStore
import com.tgzjdv.music.data.TokenStore
import com.tgzjdv.music.data.UapiKeyStore
import com.tgzjdv.music.data.LyricsDiskCache
import com.tgzjdv.music.data.LyricsPrefs
import com.tgzjdv.music.ui.theme.GlassTuningStore
import com.tgzjdv.music.ui.theme.NavStyleStore
import com.tgzjdv.music.ui.theme.ThemeModeStore
import java.io.File

/**
 * 应用入口。
 *
 * 实现 [ImageLoaderFactory] 显式配置 Coil 的**内存 + 磁盘**两级缓存：
 * 切页面 / 切 tab 时封面直接从缓存取，不再重复下载（默认配置的磁盘缓存只有 2%，
 * 歌单多的时候容易把封面挤掉，这里给到 128MB）。
 */
class FamousMusicApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        TokenStore.init(this)
        // HTTP 响应缓存（磁盘层放在 cacheDir/http，冷启动也能秒出列表）
        ApiClient.initCache(this)
        // 底部导航栏样式（经典 / 液态玻璃 / M3 Expressive）
        NavStyleStore.init(this)
        // 明暗模式（仅 M3 Expressive 生效）
        ThemeModeStore.init(this)
        // 玻璃通透度
        GlassTuningStore.init(this)
        // 自定义背景（本地相册 / UAPI 随机图片）与 UAPI 密钥
        BackgroundStore.init(this)
        UapiKeyStore.init(this)
        // 歌词译文开关（竖屏播放页与横屏沉浸页共用）
        LyricsPrefs.init(this)
        // 歌词磁盘缓存（秒开 + 离线可看）
        LyricsDiskCache.init(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache {
            MemoryCache.Builder(this)
                // 内存缓存占可用堆的 20%：滚动列表时封面命中率高，不反复解码
                .maxSizePercent(0.20)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                // ⚠️ 用 filesDir 而不是 cacheDir：cacheDir 会被系统「清理缓存」清掉，
                //     filesDir 只有卸载才会没 → 封面真正做到**持久缓存**
                .directory(File(filesDir, "image_cache"))
                // 512MB：歌单多的时候封面也不会被挤掉
                .maxSizeBytes(512L * 1024 * 1024)
                .build()
        }
        // 封面是 OSS 签名 URL，响应头多为 private/no-store；
        // 默认策略会把它们排除在磁盘缓存之外 → 关掉缓存头限制，按 URL 缓存
        .respectCacheHeaders(false)
        .crossfade(120)
        .build()
}
