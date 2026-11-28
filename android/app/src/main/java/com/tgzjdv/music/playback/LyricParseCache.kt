package com.tgzjdv.music.playback

/**
 * 歌词解析缓存（按候选/歌曲 id）。
 *
 * 为什么需要：播放页每 500ms 刷新一次进度会触发重组，如果歌词在组合里解析，
 * 几十 KB 的文本会被反复 parse（逐字歌词尤其贵）。这里按 key 缓存解析结果，
 * 最多保留 8 条（LRU），歌词文本变化时用文本长度+hash 作为 key 的一部分。
 */
object LyricParseCache {
    private const val MAX_ENTRIES = 8

    private val cache = object : LinkedHashMap<String, List<LrcLine>>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LrcLine>>): Boolean =
            size > MAX_ENTRIES
    }

    /** 用候选 id（或 "lyrics:<songId>"）+ 文本指纹做 key，命中直接返回 */
    @Synchronized
    fun parse(key: String, raw: String): List<LrcLine> {
        val fingerprint = "$key#${raw.length}#${raw.hashCode()}"
        cache[fingerprint]?.let { return it }
        val parsed = LrcParser.parse(raw)
        cache[fingerprint] = parsed
        return parsed
    }

    @Synchronized
    fun clear() {
        cache.clear()
    }
}
