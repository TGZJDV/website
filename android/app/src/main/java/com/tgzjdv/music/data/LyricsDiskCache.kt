package com.tgzjdv.music.data

import android.content.Context
import java.io.File

/**
 * 歌词**磁盘**缓存。
 *
 * 为什么需要：
 *   - 之前只有内存缓存（DataCache），冷启动/切歌后要等网络，期间会短暂显示"暂无歌词"，
 *     看起来像"没歌词"。
 *   - 歌词是纯文本（几 KB），落盘几乎没有成本，但能保证**秒开 + 离线可看**。
 *
 * 结构：filesDir/lyrics_cache/<songId>.lrc，写入时带 mtime 便于以后做过期策略。
 */
object LyricsDiskCache {
    private const val DIR = "lyrics_cache"
    /** 缓存有效期 30 天；过期仍可用（只是会顺便刷新一次） */
    private const val MAX_AGE_MS = 30L * 24 * 3600 * 1000

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun dir(): File? {
        val ctx = appContext ?: return null
        return File(ctx.filesDir, DIR).apply { if (!exists()) mkdirs() }
    }

    private fun fileOf(songId: Int): File? = dir()?.let { File(it, "$songId.lrc") }

    /** 读缓存；不存在或损坏返回 null */
    fun get(songId: Int): String? {
        val f = fileOf(songId) ?: return null
        if (!f.exists() || f.length() == 0L) return null
        return runCatching { f.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** 是否过期（用于决定要不要顺便刷新） */
    fun isStale(songId: Int): Boolean {
        val f = fileOf(songId) ?: return true
        if (!f.exists()) return true
        return System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS
    }

    /** 写缓存（原子替换，避免半截文件） */
    fun put(songId: Int, lrc: String) {
        if (lrc.isBlank()) return
        val f = fileOf(songId) ?: return
        runCatching {
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(lrc)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        }
    }

    fun clear() {
        runCatching { dir()?.listFiles()?.forEach { it.delete() } }
    }

    /** 缓存占用（给设置页显示/清理用） */
    fun sizeBytes(): Long = runCatching {
        dir()?.listFiles()?.sumOf { it.length() } ?: 0L
    }.getOrDefault(0L)
}
