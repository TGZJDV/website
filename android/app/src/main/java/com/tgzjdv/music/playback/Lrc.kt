package com.tgzjdv.music.playback

/** 逐字时间轴的一个片段（Enhanced LRC 的 `<mm:ss.xx>片段`） */
data class LrcWord(val timeMs: Long, val text: String)

/**
 * 一行歌词。
 *
 * @param timeMs 行开始时间；< 0 表示无时间轴的纯文本歌词
 * @param text 去掉 `<..>` 字标签后的整行文本（渲染用）
 * @param words 逐字时间轴；空 = 逐行歌词（按 [timeMs] 高亮整行）
 */
data class LrcLine(
    val timeMs: Long,
    val text: String,
    val words: List<LrcWord> = emptyList(),
    /**
     * 译文（可选）。
     *
     * 来源：翻译歌词是「原文 LRC + 空行 + 翻译 LRC」两段拼起来的，
     * 解析后会出现**同一时间戳的两行**。解析时把它们合并成「原文 + translation」，
     * 这样既能逐字卡拉OK（原文），又能同时显示译文。
     */
    val translation: String? = null,
)

/**
 * LRC 歌词解析（格式真源见 docs/client-contracts.md 第 1 节）：
 * - 行标签：`[mm:ss]` / `[mm:ss.xx]` / `[mm:ss.xxx]`，支持一行多标签
 * - 字标签：`<mm:ss.xx>`，`<` 之后到下一个 `<` 或行尾的文字属于该片段
 * - 行内出现 `<数字:数字` 即按逐字处理；字标签解析失败时整行退化为逐行
 */
object LrcParser {
    private val TAG = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]")
    private val WORD_TAG = Regex("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>")
    private val WORD_HINT = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?")

    /** 文本里是否含逐字标签（旧后端没有 candidates[].type 时用它判定；契约：出现 `<数字:数字` 即逐字） */
    fun hasWordTags(raw: String): Boolean = WORD_HINT.containsMatchIn(raw)

    fun parse(raw: String): List<LrcLine> {
        val timed = mutableListOf<LrcLine>()
        val plain = mutableListOf<LrcLine>()

        raw.lines().forEach { line ->
            val matches = TAG.findAll(line).toList()
            if (matches.isEmpty()) {
                val t = stripWordTags(line).trim()
                if (t.isNotEmpty()) plain.add(LrcLine(-1, t))
                return@forEach
            }
            // 行标签之后的全部内容（可能含逐字标签）
            val content = line.substring(matches.last().range.last + 1)
            val (text, words) = parseWords(content)
            matches.forEach { m ->
                val timeMs = parseTimeMs(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: 0L
                timed.add(LrcLine(timeMs, text, words))
            }
        }

        return if (timed.isNotEmpty()) mergeTranslations(timed.sortedBy { it.timeMs }) else plain
    }

    /**
     * 合并同一时间戳的「原文行 + 译文行」。
     *
     * 翻译歌词候选的后端格式是「原文 LRC + 空行 + 翻译 LRC」，
     * 两段的时间戳通常一致；合并后：
     *   - 主行 = 有逐字标签的那行（否则取更长的）；
     *   - 其余行拼成 [LrcLine.translation]。
     * 这样带翻译（无逐字）和逐字（无翻译）两种歌词可以共存。
     */
    private fun mergeTranslations(lines: List<LrcLine>): List<LrcLine> {
        if (lines.size < 2) return lines
        val out = ArrayList<LrcLine>(lines.size)
        var i = 0
        while (i < lines.size) {
            val cur = lines[i]
            var j = i + 1
            val same = ArrayList<LrcLine>()
            while (j < lines.size && lines[j].timeMs == cur.timeMs) {
                same.add(lines[j]); j++
            }
            if (same.isEmpty()) {
                out.add(cur)
            } else {
                val group = ArrayList<LrcLine>(same.size + 1).apply { add(cur); addAll(same) }
                val main = group.maxByOrNull { (if (it.words.isNotEmpty()) 10_000 else 0) + it.text.length }
                    ?: cur
                val translation = group
                    .filter { it !== main }
                    .mapNotNull { it.text.trim().ifEmpty { null } }
                    .joinToString("\n")
                    .ifEmpty { null }
                out.add(main.copy(translation = translation))
            }
            i = j
        }
        return out
    }
    /** 当前应高亮的行索引（无匹配返回 -1） */
    fun currentIndex(lines: List<LrcLine>, positionMs: Long): Int {
        if (lines.isEmpty() || lines[0].timeMs < 0) return -1
        var idx = -1
        for (i in lines.indices) {
            val t = lines[i].timeMs
            if (t <= positionMs) idx = i else break
        }
        return idx
    }

    val isTimed: (List<LrcLine>) -> Boolean = { it.isNotEmpty() && it[0].timeMs >= 0 }

    /** 这一行是否带逐字时间轴 */
    fun isWordTimed(line: LrcLine): Boolean = line.words.isNotEmpty()

    /**
     * 当前位置已经「唱到」的字符数（0..text.length），用于卡拉OK高亮。
     *
     * 按字标签时间累计字符：遇到未到时间的片段就停；片段文本与整行文本对不上时
     * 用 coerceIn 兜底，避免越界。
     */
    fun sungCharCount(line: LrcLine, positionMs: Long): Int {
        if (line.words.isEmpty()) return 0
        var count = 0
        for (word in line.words) {
            if (word.timeMs > positionMs) break
            count += word.text.length
        }
        return count.coerceIn(0, line.text.length)
    }

    // ---------- 内部 ----------

    /** 拆出「去掉字标签的整行文本」+ 逐字片段；解析失败返回 (去标签文本, 空) */
    private fun parseWords(content: String): Pair<String, List<LrcWord>> {
        val tags = WORD_TAG.findAll(content).toList()
        if (tags.isEmpty()) return content.trim() to emptyList()

        val words = ArrayList<LrcWord>(tags.size)
        var failed = false
        tags.forEachIndexed { index, match ->
            val start = match.range.last + 1
            val end = if (index + 1 < tags.size) tags[index + 1].range.first else content.length
            val text = content.substring(start, end)
            val timeMs = parseTimeMs(match.groupValues[1], match.groupValues[2], match.groupValues[3])
            if (timeMs == null) failed = true else words.add(LrcWord(timeMs, text))
        }
        // 容错：字标签坏了 → 整行退化逐行
        if (failed) return stripWordTags(content).trim() to emptyList()
        val plain = words.joinToString("") { it.text }.trim()
        return plain to words
    }

    private fun stripWordTags(text: String): String = WORD_TAG.replace(text, "")

    /** `mm:ss.xx` 三段 → 毫秒；格式非法返回 null */
    private fun parseTimeMs(minRaw: String, secRaw: String, fracRaw: String): Long? {
        val min = minRaw.toLongOrNull() ?: return null
        val sec = secRaw.toLongOrNull() ?: return null
        if (sec >= 60) return null
        val ms = when {
            fracRaw.isEmpty() -> 0L
            fracRaw.length == 1 -> fracRaw.toLongOrNull()?.times(100) ?: return null
            fracRaw.length == 2 -> fracRaw.toLongOrNull()?.times(10) ?: return null
            else -> fracRaw.take(3).toLongOrNull() ?: return null
        }
        return min * 60_000 + sec * 1_000 + ms
    }
}
