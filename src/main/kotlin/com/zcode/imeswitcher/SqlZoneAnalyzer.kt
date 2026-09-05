package com.zcode.imeswitcher

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx

/**
 * 判断光标位置是否处于"应使用中文"的区域:
 * - 字符串字面量内部(单引号/双引号等,闭引号处视为已离开)
 * - 行注释内部("--" 开头的注释,行尾仍视为注释内)
 * - 块注释内部(斜杠星开头、星斜杠结尾的注释,结束符之后视为已离开)
 *
 * 基于语法高亮的 token 判断,不依赖具体 SQL 方言的 PSI,适用于
 * SQL 编辑器、数据库控制台以及其他任何文件的编辑器。
 */
object SqlZoneAnalyzer {

    fun inChineseZone(editor: Editor, offset: Int, settings: ImeSettings): Boolean {
        if (!settings.enabled) return false
        val ex = editor as? EditorEx ?: return false
        val doc = ex.document
        if (offset <= 0 || offset > doc.textLength) return false

        val iterator = try {
            ex.highlighter.createIterator(offset - 1)
        } catch (t: Throwable) {
            return false
        }
        val tokenType = iterator.tokenType?.toString()?.uppercase() ?: return false
        val start = iterator.start
        val end = iterator.end
        // token 必须覆盖光标左侧字符
        if (offset - 1 < start || offset - 1 >= end) return false

        // token 文本前缀,用于个别方言 token 命名不规范时的兜底判断
        val tokenText = try {
            val prefixLen = minOf(2, end - start, doc.textLength - start)
            if (prefixLen > 0) doc.charsSequence.subSequence(start, start + prefixLen).toString() else ""
        } catch (t: Throwable) {
            ""
        }

        val isString = settings.enableString && tokenType.contains("STRING")
        val isBlockComment = settings.enableBlockComment &&
                (tokenType.contains("BLOCK_COMMENT") || tokenType.startsWith("/*"))
        val isLineComment = settings.enableLineComment &&
                (tokenType.contains("LINE_COMMENT") ||
                        (tokenType.contains("COMMENT") && !isBlockComment) ||
                        tokenType.startsWith("--"))

        return when {
            isBlockComment -> start < offset && offset < end
            isLineComment -> start < offset && offset <= end
            isString -> start < offset && offset < end
            else -> false
        }
    }
}
