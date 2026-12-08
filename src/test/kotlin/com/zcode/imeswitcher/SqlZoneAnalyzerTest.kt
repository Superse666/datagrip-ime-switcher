package com.zcode.imeswitcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlZoneAnalyzerTest {

    private fun defaultSettings(): ImeSettings = ImeSettings()

    private fun offsetAtMarker(sqlWithMarker: String, marker: String = "|"): Pair<String, Int> {
        val idx = sqlWithMarker.indexOf(marker)
        require(idx >= 0) { "Marker '$marker' not found in sample SQL" }
        val clean = sqlWithMarker.removeRange(idx, idx + marker.length)
        return clean to idx
    }

    @Test
    fun `outside SQL tokens stay outside`() {
        val (sql, offset) = offsetAtMarker("SELECT id, name FROM users WHERE| status = 1")
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(sql, offset))
        assertFalse(SqlZoneAnalyzer.inChineseZone(sql, offset, defaultSettings()))
    }

    @Test
    fun `single quoted string open inside auto-paired and closed`() {
        val settings = defaultSettings()

        val (openSql, openPos) = offsetAtMarker("SELECT * FROM users WHERE name = '|")
        assertTrue(SqlZoneAnalyzer.inChineseZone(openSql, openPos, settings))

        val (pairedSql, pairedPos) = offsetAtMarker("SELECT * FROM users WHERE name = '|'")
        assertEquals(SqlZone.SINGLE_QUOTE_STRING, SqlZoneAnalyzer.detectZone(pairedSql, pairedPos))
        assertTrue(SqlZoneAnalyzer.inChineseZone(pairedSql, pairedPos, settings))

        val (afterSql, afterPos) = offsetAtMarker("SELECT * FROM users WHERE name = '张三'| AND age > 18")
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(afterSql, afterPos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(afterSql, afterPos, settings))
    }

    @Test
    fun `standard SQL doubled single quote escapes work accurately`() {
        val settings = defaultSettings()
        val (insideSql, insidePos) = offsetAtMarker("SELECT 'it''s |ok' FROM dual")
        assertTrue(SqlZoneAnalyzer.inChineseZone(insideSql, insidePos, settings))

        val (afterSql, afterPos) = offsetAtMarker("SELECT 'it''s ok'| FROM dual")
        assertFalse(SqlZoneAnalyzer.inChineseZone(afterSql, afterPos, settings))
    }

    @Test
    fun `backslash escapes inside single quoted strings work accurately`() {
        val settings = defaultSettings()

        val (escapedQuoteSql, escapedQuotePos) = offsetAtMarker("SELECT 'foo\\'bar |baz' FROM t")
        assertEquals(SqlZone.SINGLE_QUOTE_STRING, SqlZoneAnalyzer.detectZone(escapedQuoteSql, escapedQuotePos))
        assertTrue(SqlZoneAnalyzer.inChineseZone(escapedQuoteSql, escapedQuotePos, settings))

        // 连续两个反斜杠 \\ 表示字面量反斜杠本身，其后的单引号正常闭合字符串
        val (escapedSlashSql, escapedSlashPos) = offsetAtMarker("SELECT 'C:\\\\temp\\\\'| FROM t")
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(escapedSlashSql, escapedSlashPos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(escapedSlashSql, escapedSlashPos, settings))
    }

    @Test
    fun `multiline single quoted strings keep inner lines in string zone`() {
        val (sql, offset) = offsetAtMarker(
            """
            INSERT INTO notes (body) VALUES ('第一行
            第二行|内容
            第三行');
            """.trimIndent()
        )
        assertEquals(SqlZone.SINGLE_QUOTE_STRING, SqlZoneAnalyzer.detectZone(sql, offset))
        assertTrue(SqlZoneAnalyzer.inChineseZone(sql, offset, defaultSettings()))
    }

    @Test
    fun `pinyin syllable apostrophe on active line does not close string`() {
        val (sql, offset) = offsetAtMarker("SELECT 'xue's|")
        assertEquals(SqlZone.SINGLE_QUOTE_STRING, SqlZoneAnalyzer.detectZone(sql, offset))
        assertTrue(SqlZoneAnalyzer.inChineseZone(sql, offset, defaultSettings()))
    }

    @Test
    fun `slash star inside string or line comment never poisons following SQL`() {
        val settings = defaultSettings()

        val (afterStringSql, afterStringPos) = offsetAtMarker(
            """
            SELECT path FROM files WHERE path LIKE '/*%';
            SELECT |id FROM files;
            """.trimIndent()
        )
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(afterStringSql, afterStringPos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(afterStringSql, afterStringPos, settings))

        val (afterCommentSql, afterCommentPos) = offsetAtMarker(
            """
            -- 路径前缀 /* 示例
            SELECT |id FROM files;
            """.trimIndent()
        )
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(afterCommentSql, afterCommentPos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(afterCommentSql, afterCommentPos, settings))
    }

    @Test
    fun `quotes inside block comment do not leak out of block comment`() {
        val settings = defaultSettings()

        val (insideBlockSql, insideBlockPos) = offsetAtMarker(
            """
            /* 多行块注释：don't treat ' or -- as closing
               继续说明 | */
            SELECT 1;
            """.trimIndent()
        )
        assertEquals(SqlZone.BLOCK_COMMENT, SqlZoneAnalyzer.detectZone(insideBlockSql, insideBlockPos))
        assertTrue(SqlZoneAnalyzer.inChineseZone(insideBlockSql, insideBlockPos, settings))

        val (afterBlockSql, afterBlockPos) = offsetAtMarker(
            """
            /* 'unclosed quote inside comment */
            SELECT |1;
            """.trimIndent()
        )
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(afterBlockSql, afterBlockPos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(afterBlockSql, afterBlockPos, settings))
    }

    @Test
    fun `dash line comment enters on double dash and resets on newline`() {
        val settings = defaultSettings()

        val (inCommentSql, inCommentPos) = offsetAtMarker("SELECT 1 -- |说明")
        assertEquals(SqlZone.LINE_COMMENT, SqlZoneAnalyzer.detectZone(inCommentSql, inCommentPos))
        assertTrue(SqlZoneAnalyzer.inChineseZone(inCommentSql, inCommentPos, settings))

        val (nextLineSql, nextLinePos) = offsetAtMarker("SELECT 1 -- 说明\nSELECT |2")
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(nextLineSql, nextLinePos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(nextLineSql, nextLinePos, settings))
    }

    @Test
    fun `mysql hash comments and postgres jsonb operator disambiguation`() {
        val settingsWithHash = defaultSettings().apply { enableHashComment = true }
        val settingsNoHash = defaultSettings().apply { enableHashComment = false }

        val (hashCommentSql, hashCommentPos) = offsetAtMarker("SELECT 1 # |MySQL注释")
        assertEquals(SqlZone.HASH_COMMENT, SqlZoneAnalyzer.detectZone(hashCommentSql, hashCommentPos))
        assertTrue(SqlZoneAnalyzer.inChineseZone(hashCommentSql, hashCommentPos, settingsWithHash))
        assertFalse(SqlZoneAnalyzer.inChineseZone(hashCommentSql, hashCommentPos, settingsNoHash))

        val (pgArrowSql, pgArrowPos) = offsetAtMarker("SELECT payload #>> '{user,name}'| FROM events")
        // payload #>> '...|' -> outside after closing single quote
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(pgArrowSql, pgArrowPos))

        val (pgRemoveSql, pgRemovePos) = offsetAtMarker("SELECT payload #- '{a}' AS |col FROM events")
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(pgRemoveSql, pgRemovePos))

        val (oracleColSql, oracleColPos) = offsetAtMarker("SELECT col# FROM |tab")
        assertEquals(SqlZone.OUTSIDE, SqlZoneAnalyzer.detectZone(oracleColSql, oracleColPos))
    }

    @Test
    fun `double quote strings honor setting toggle`() {
        val defaultCfg = defaultSettings()
        val enabledCfg = defaultSettings().apply { enableDoubleQuoteString = true }

        val (dqSql, dqPos) = offsetAtMarker("SELECT \"中文|\" FROM t")
        assertEquals(SqlZone.DOUBLE_QUOTE_STRING, SqlZoneAnalyzer.detectZone(dqSql, dqPos))
        assertFalse(SqlZoneAnalyzer.inChineseZone(dqSql, dqPos, defaultCfg))
        assertTrue(SqlZoneAnalyzer.inChineseZone(dqSql, dqPos, enabledCfg))
    }

    @Test
    fun `master and per-zone switches disable chinese switching`() {
        val (sql, pos) = offsetAtMarker("SELECT '你好|'")

        val masterOff = defaultSettings().apply { enabled = false }
        assertFalse(SqlZoneAnalyzer.inChineseZone(sql, pos, masterOff))

        val stringOff = defaultSettings().apply { enableString = false }
        assertFalse(SqlZoneAnalyzer.inChineseZone(sql, pos, stringOff))
    }

    @Test
    fun `large file beyond scan window still analyzes tail context`() {
        val fillerLine = "SELECT 1, 2, 3 FROM dummy_table;\n"
        val repeatCount = (SqlZoneAnalyzer.SCAN_WINDOW_CAP / fillerLine.length) + 100
        val prefix = fillerLine.repeat(repeatCount)
        val (tail, relPos) = offsetAtMarker("SELECT '超大文件尾|'")
        val fullSql = prefix + tail
        val fullOffset = prefix.length + relPos

        assertEquals(SqlZone.SINGLE_QUOTE_STRING, SqlZoneAnalyzer.detectZone(fullSql, fullOffset))
        assertTrue(SqlZoneAnalyzer.inChineseZone(fullSql, fullOffset, defaultSettings()))
    }
}
