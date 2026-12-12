package com.tgzjdv.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcTranslationTest {

    @Test
    fun enhancedOriginPlusPlainTranslationAreMergedPerLine() {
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
        assertTrue(lines[0].words.isNotEmpty())
        assertEquals("你好世界", lines[0].translation)
        assertEquals("第二行", lines[1].translation)
        assertEquals("第三行", lines[2].translation)
        assertEquals(10_000L, lines[0].timeMs)
    }

    @Test
    fun mirrorTranslationPairsByIndexEvenIfTimestampsDrift() {
        val raw = """
            [00:00.00]作曲：Someone
            [00:10.00]<00:10.00>I still <00:10.50>remember
            [00:14.00]<00:14.00>Loving <00:14.60>in danger

            [00:00.00]作曲：某人
            [00:08.50]我依然记得
            [00:12.50]在危难中也坚持着爱情
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(3, lines.size)
        assertEquals("作曲：某人", lines[0].translation)
        assertEquals("我依然记得", lines[1].translation)
        assertEquals("在危难中也坚持着爱情", lines[2].translation)
        assertTrue(lines[1].words.isNotEmpty())
    }

    @Test
    fun translationBlockWithFewerLinesDoesNotShiftByOne() {
        val raw = """
            [00:00.00]编曲：Someone
            [00:05.00]<00:05.00>Lost in <00:05.50>your mind
            [00:09.00]<00:09.00>I wanna <00:09.60>know

            [00:05.10]迷失于你脑海之中
            [00:09.20]此刻我只想知道
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(3, lines.size)
        assertEquals("迷失于你脑海之中", lines[1].translation)
        assertEquals("此刻我只想知道", lines[2].translation)
    }

    @Test
    fun translationFarAwayInTimeIsNotPaired() {
        val raw = """
            [00:10.00]<00:10.00>Only
            [00:30.00]<00:30.00>Line

            [00:10.10]只有
            [00:55.00]太远了
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(2, lines.size)
        assertEquals("只有", lines[0].translation)
        assertEquals(null, lines[1].translation)
    }

    @Test
    fun plainLyricsWithoutTranslationStillParse() {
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
    fun sameTimestampDuplicateLinesAreMergedAsTranslation() {
        val raw = """
            [00:05.00]Hello
            [00:05.00]你好
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(1, lines.size)
        assertNotNull(lines[0].translation)
        assertEquals("你好", lines[0].translation)
    }
}