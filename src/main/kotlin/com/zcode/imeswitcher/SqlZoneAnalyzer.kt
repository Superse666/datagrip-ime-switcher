package com.zcode.imeswitcher

import com.intellij.openapi.editor.Editor

/**
 * 光标所在 SQL 语法区域枚举。
 */
enum class SqlZone {
    OUTSIDE,
    SINGLE_QUOTE_STRING,
    DOUBLE_QUOTE_STRING,
    LINE_COMMENT,
    HASH_COMMENT,
    BLOCK_COMMENT
}

/**
 * 基于有界前向状态机的 SQL 文本区域分析器。
 *
 * 设计说明（为什么采用前向状态机替代旧版“本行扫描 + 逆向裸搜块注释”）：
 * 1. 旧版逆向裸搜块注释起点不感知字符串与行注释上下文，一旦前文字符串或行注释中出现
 *    未闭合的块注释起始符号，后续整份文件都会被永久误判为处于块注释内；
 * 2. 直接在同步的 `CharSequence` 上做有界前向词法扫描，无需等待异步语法高亮 Token 更新，
 *    敲下开引号 `'` 的同一事件帧即可精准判定；
 * 3. 同时兼容标准 SQL 双写引号转义（`''` / `""`）、MySQL/ClickHouse 反斜杠转义（`\'` / `\\`）、
 *    跨行字符串、MySQL `#` 行注释（自动排除 PostgreSQL `#>` / `#>>` / `#-` 与 Oracle `COL#`），
 *    并保留当前输入行的拼音分音标（如 `xue's`）防误判守卫。
 */
object SqlZoneAnalyzer {

    /** 超大文件前向扫描窗口上限（字符数），兼顾 O(1) 延迟上限与跨行上下文准确性 */
    const val SCAN_WINDOW_CAP: Int = 200_000

    private const val CHAR_SINGLE_QUOTE: Char = '\''
    private const val CHAR_DOUBLE_QUOTE: Char = '"'
    private const val CHAR_BACKSLASH: Char = '\\'
    private const val CHAR_DASH: Char = '-'
    private const val CHAR_HASH: Char = '#'
    private const val CHAR_SLASH: Char = '/'
    private const val CHAR_STAR: Char = '*'
    private const val CHAR_NEWLINE: Char = '\n'
    private const val CHAR_CR: Char = '\r'

    /**
     * 判断编辑器指定光标偏移量是否处于应切换中文的区域。
     *
     * @param editor 当前焦点编辑器
     * @param offset 光标偏移量
     * @param settings 插件设置项
     * @return 若应处于中文模式则返回 `true`
     */
    fun inChineseZone(editor: Editor, offset: Int, settings: ImeSettings): Boolean {
        return inChineseZone(editor.document.charsSequence, offset, settings)
    }

    /**
     * 纯文本入口：判断给定 SQL 文本在 `offset` 处是否处于启用了自动中文的区域。
     *
     * @param text SQL 文本字符序列
     * @param offset 光标偏移量（`0..text.length`）
     * @param settings 插件设置项
     * @return 若处于已启用的中文区域则返回 `true`
     */
    fun inChineseZone(text: CharSequence, offset: Int, settings: ImeSettings): Boolean {
        if (!settings.enabled) {
            return false
        }
        return when (detectZone(text, offset)) {
            SqlZone.SINGLE_QUOTE_STRING -> settings.enableString
            SqlZone.DOUBLE_QUOTE_STRING -> settings.enableDoubleQuoteString
            SqlZone.LINE_COMMENT -> settings.enableLineComment
            SqlZone.HASH_COMMENT -> settings.enableHashComment
            SqlZone.BLOCK_COMMENT -> settings.enableBlockComment
            SqlZone.OUTSIDE -> false
        }
    }

    /**
     * 识别 `offset` 处所属的精确 SQL 词法区域。
     *
     * @param text SQL 文本字符序列
     * @param offset 光标偏移量
     * @return 对应的 [SqlZone]
     */
    fun detectZone(text: CharSequence, offset: Int): SqlZone {
        if (offset <= 0 || offset > text.length) {
            return SqlZone.OUTSIDE
        }

        val startPos = computeAlignedStart(text, offset)
        val currentLineStart = findLineStart(text, offset)

        var zone = SqlZone.OUTSIDE
        var i = startPos
        while (i < offset) {
            val c = text[i]
            when (zone) {
                SqlZone.OUTSIDE -> {
                    if (c == CHAR_SINGLE_QUOTE) {
                        zone = SqlZone.SINGLE_QUOTE_STRING
                        i++
                    } else if (c == CHAR_DOUBLE_QUOTE) {
                        zone = SqlZone.DOUBLE_QUOTE_STRING
                        i++
                    } else if (c == CHAR_DASH && i + 1 < offset && text[i + 1] == CHAR_DASH) {
                        zone = SqlZone.LINE_COMMENT
                        i += 2
                    } else if (c == CHAR_SLASH && i + 1 < offset && text[i + 1] == CHAR_STAR) {
                        zone = SqlZone.BLOCK_COMMENT
                        i += 2
                    } else if (c == CHAR_HASH && isMysqlHashCommentStart(text, i, startPos)) {
                        zone = SqlZone.HASH_COMMENT
                        i++
                    } else {
                        i++
                    }
                }

                SqlZone.SINGLE_QUOTE_STRING -> {
                    if (c == CHAR_BACKSLASH) {
                        // 反斜杠转义（如 \' 或 \\）：若转义目标仍在光标左侧则整对跳过
                        i += if (i + 1 < offset) 2 else 1
                    } else if (c == CHAR_SINGLE_QUOTE) {
                        if (i + 1 < offset && text[i + 1] == CHAR_SINGLE_QUOTE) {
                            // 标准 SQL 双单引号转义 ''（仅当两枚引号均位于光标左侧时跳过，确保空串 '<caret>' 正常入区）
                            i += 2
                        } else if (isPinyinSyllableApostrophe(text, i, currentLineStart, offset)) {
                            // 仅在光标当前行的字母间单引号（如 xue's）视为输入法拼音分音符
                            i++
                        } else {
                            zone = SqlZone.OUTSIDE
                            i++
                        }
                    } else {
                        i++
                    }
                }

                SqlZone.DOUBLE_QUOTE_STRING -> {
                    if (c == CHAR_BACKSLASH) {
                        i += if (i + 1 < offset) 2 else 1
                    } else if (c == CHAR_DOUBLE_QUOTE) {
                        if (i + 1 < offset && text[i + 1] == CHAR_DOUBLE_QUOTE) {
                            i += 2
                        } else {
                            zone = SqlZone.OUTSIDE
                            i++
                        }
                    } else {
                        i++
                    }
                }

                SqlZone.LINE_COMMENT, SqlZone.HASH_COMMENT -> {
                    if (c == CHAR_NEWLINE || c == CHAR_CR) {
                        zone = SqlZone.OUTSIDE
                    }
                    i++
                }

                SqlZone.BLOCK_COMMENT -> {
                    if (c == CHAR_STAR && i + 1 < offset && text[i + 1] == CHAR_SLASH) {
                        zone = SqlZone.OUTSIDE
                        i += 2
                    } else {
                        i++
                    }
                }
            }
        }
        return zone
    }

    private fun computeAlignedStart(text: CharSequence, offset: Int): Int {
        if (offset <= SCAN_WINDOW_CAP) {
            return 0
        }
        var pos = offset - SCAN_WINDOW_CAP
        while (pos > 0 && text[pos - 1] != CHAR_NEWLINE) {
            pos--
        }
        return pos
    }

    private fun findLineStart(text: CharSequence, offset: Int): Int {
        var pos = offset
        while (pos > 0 && text[pos - 1] != CHAR_NEWLINE && text[pos - 1] != CHAR_CR) {
            pos--
        }
        return pos
    }

    private fun isPinyinSyllableApostrophe(
        text: CharSequence,
        index: Int,
        currentLineStart: Int,
        offset: Int
    ): Boolean {
        if (index <= currentLineStart || index + 1 >= offset) {
            return false
        }
        return isAsciiLetter(text[index - 1]) && isAsciiLetter(text[index + 1])
    }

    /**
     * 判定 `#` 是否为 MySQL 行注释起点（排除 Oracle 标识符尾 `#` 与 PostgreSQL `#>` / `#>>` / `#-` / `##` 运算符）。
     */
    private fun isMysqlHashCommentStart(text: CharSequence, index: Int, scanStart: Int): Boolean {
        if (index > scanStart) {
            val prev = text[index - 1]
            if (isIdentifierPart(prev) || isOperatorPrefix(prev)) {
                return false
            }
        }
        if (index + 1 < text.length) {
            val next = text[index + 1]
            if (next == '>' || next == CHAR_HASH || next == '=') {
                return false
            }
            if (next == CHAR_DASH) {
                val isDecorativeBanner = index + 2 < text.length && text[index + 2] == CHAR_DASH
                if (!isDecorativeBanner && !isAtLineHead(text, index)) {
                    return false
                }
            }
        }
        return true
    }

    private fun isAtLineHead(text: CharSequence, index: Int): Boolean {
        var p = index - 1
        while (p >= 0 && text[p] != CHAR_NEWLINE && text[p] != CHAR_CR) {
            if (text[p] != ' ' && text[p] != '\t') {
                return false
            }
            p--
        }
        return true
    }

    private fun isAsciiLetter(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z')

    private fun isIdentifierPart(c: Char): Boolean =
        isAsciiLetter(c) || (c in '0'..'9') || c == '_' || c == '$'

    private fun isOperatorPrefix(c: Char): Boolean =
        c == '=' || c == '<' || c == '>' || c == '!' || c == '~' || c == '@' || c == '?' || c == CHAR_HASH
}
