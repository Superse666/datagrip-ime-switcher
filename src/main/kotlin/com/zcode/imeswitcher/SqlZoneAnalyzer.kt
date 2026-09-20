package com.zcode.imeswitcher

import com.intellij.openapi.editor.Editor

/**
 * 判断光标是否处于"应使用中文"的区域(字符串 / 行注释 / 块注释)。
 *
 * 直接读取文档文本做判断,不依赖语法高亮 token——高亮是异步的,
 * 敲下开引号的瞬间 token 还没更新,会慢一个字符才识别到,因此弃用旧方案。
 * 文本读取与输入同步,可在光标事件里立即得到准确结果。
 */
object SqlZoneAnalyzer {

    /** 块注释向前查找的上限(字符数),避免超大文件全量扫描 */
    private const val BLOCK_SCAN_CAP = 200_000

    private fun isAsciiLetter(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z')

    fun inChineseZone(editor: Editor, offset: Int, settings: ImeSettings): Boolean {
        if (!settings.enabled) return false
        val doc = editor.document
        if (offset <= 0 || offset > doc.textLength) return false
        val text = doc.charsSequence

        // ---------- 1. 本行扫描:字符串 / "--" 行注释 ----------
        var lineStart = offset - 1
        while (lineStart > 0 && text[lineStart - 1] != '\n') lineStart--

        var inString = false
        var i = lineStart
        while (i < offset) {
            val c = text[i]
            if (c == '\'') {
                // '' 表示字符串内部的转义单引号,不改变状态
                if (inString && i + 1 < offset && text[i + 1] == '\'') {
                    i += 2
                    continue
                }
                // 拼音分音标守卫:字符串内"字母'字母"(如 xue's)是输入法组合串的
                // 音节分隔符,不是 SQL 引号——忽略它,否则打拼音会被误判出区
                if (inString && i > lineStart && isAsciiLetter(text[i - 1]) &&
                    i + 1 < offset && isAsciiLetter(text[i + 1])
                ) {
                    i++
                    continue
                }
                inString = !inString
            } else if (!inString && c == '-' && i + 1 < offset && text[i + 1] == '-') {
                // 光标位于 "--" 之后 → 行注释内
                return settings.enableLineComment
            }
            i++
        }
        // 光标左侧未闭合的引号 → 字符串内(刚敲下开引号时立即命中)
        if (inString) return settings.enableString

        // ---------- 2. 块注释:从光标处向前找最近的定界符 ----------
        // 注意方向:窗口 (text[j-1], text[j]) 在文本里是"先 text[j-1] 后 text[j]",
        // 因此 "*/" 是 (text[j-1]=='*' && text[j]=='/'),"/*" 是 (text[j-1]=='/' && text[j]=='*')。
        if (!settings.enableBlockComment) return false
        var j = offset - 1
        val lower = maxOf(1, offset - BLOCK_SCAN_CAP)
        while (j >= lower) {
            if (text[j - 1] == '*' && text[j] == '/') return false  // 最近的定界符是 */ → 在块注释外
            if (text[j - 1] == '/' && text[j] == '*') return true   // 最近的定界符是 /* → 在块注释内
            j--
        }
        return false
    }
}
