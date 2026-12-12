package com.tgzjdv.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 翻译歌词合并测试。
 *
 * 背景：翻译歌词候选的格式是「原文块 + 空行 + 翻译块」；
 * 想要「逐字原文 + 非逐字译文」共存，必须按**块**配对（逐字行时间和普通 LRC 行时间会差几十毫秒）。
 */
class LrcTranslationTest {

    @Test
    fun `enhanced origin plus plain translation are merged per line`() {
        val raw = """
            [00:10.00]<00:10.00>Hello <00:10.50>world <00:11.00>again
            [00:15.00]<00:15.00>Second <00:15.60>line
            [00:20.00]<00:20.00>Third

            [00:10.20]你好世界
            [00:15.30]第二行
            [00:20.10]第三行
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(3, lines.size)
        // 原文保留逐字时间轴
        assertTrue("原文应该有逐字片段", lines[0].words.isNotEmpty())
        // 译文被配上（时间差 200ms，容差内）
        assertEquals("你好世界", lines[0].translation)
        assertEquals("第二行", lines[1].translation)
        assertEquals("第三行", lines[2].translation)
        // 行时间取原文
        assertEquals(10_000L, lines[0].timeMs)
    }

    @Test
    fun `translation far away in time is not paired`() {
        val raw = """
            [00:10.00]<00:10.00>Only
            [00:30.00]<00:30.00>Line

            [00:10.10]只有
            [00:55.00]太远了（不该配对到第二行）
        """.trimIndent()

        val lines = LrcParser.parse(raw)
        assertEquals(2, lines.size)
        assertEquals("只有", lines[0].translation)
        // 差 25 秒，超出容差 → 不配
        assertEquals(null, lines[1].translation)
    }

    @Test
    fun `plain lyrics without translation still parse`() {
        val raw = """
            [00:01.00]first
            [00:02.00]second
        """.trimIndent()

        val lines = LrcParser.parse(raw)
        assertEquals(2, lines.size)
        assertEquals(null, lines[0].translation)
        assertTrue(lines[0].words.isEmpty())
    }

    @Test
    fun `same timestamp duplicate lines are merged as translation`() {
        val raw = """
            [00:05.00]Hello
            [00:05.00]你好
        """.trimIndent()

        val lines = LrcParser.parse(raw)
        assertEquals(1, lines.size)
        assertNotNull(lines[0].translation)
        assertEquals("你好", lines[0].translation)
    }

    @Test
    fun `translation block with fewer lines does not shift by one`() {
        // 原文有 credit 行，译文没有 → 以前贪心会把整段译文错开一行
        val raw = """
            [00:00.00]编曲：Someone
            [00:05.00]<00:05.00>Lost in <00:05.50>your mind
            [00:09.00]<00:09.00>I wanna <00:09.60>know

            [00:05.10]迷失于你脑海之中
            [00:09.20]此刻我只想知道
        """.trimIndent()

        val lines = LrcParser.parse(raw)
        assertEquals(3, lines.size)
        assertEquals(null, lines[0].translation)                    // credit 行没有译文
        assertEquals("迷失于你脑海之中", lines[1].translation)       // 对的是第 2 行
        assertEquals("此刻我只想知道", lines[2].translation)
    }}
