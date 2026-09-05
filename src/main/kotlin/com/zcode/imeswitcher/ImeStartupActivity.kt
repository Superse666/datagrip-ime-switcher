package com.zcode.imeswitcher

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * 项目启动时安装光标监听:光标进入字符串/注释区域自动切中文,
 * 移出后自动切回英文。
 */
class ImeStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        withContext(Dispatchers.EDT) {
            AutoSwitchHandler.install(project)
        }
    }
}

object AutoSwitchHandler {

    /** 上一个焦点编辑器(弱引用,防泄漏),用于检测焦点编辑器切换 */
    private var lastEditorRef: WeakReference<Editor>? = null

    /** 焦点编辑器上次是否处于中文区域 */
    private var lastInZone: Boolean = false

    fun install(project: Project) {
        WinIme.init()

        val listener = object : CaretListener {
            override fun caretAdded(event: CaretEvent) = handle(project, event.editor)
            override fun caretRemoved(event: CaretEvent) = handle(project, event.editor)
            override fun caretPositionChanged(event: CaretEvent) = handle(project, event.editor)
        }
        EditorFactory.getInstance().eventMulticaster.addCaretListener(listener, project)
    }

    private fun handle(project: Project, editor: Editor) {
        val settings = ImeSettings.getInstance()
        if (!settings.enabled) return
        // 只响应本项目的编辑器,且输入焦点必须真的在它上面
        if (editor.project !== project) return
        if (!editor.contentComponent.hasFocus()) return

        val offset = editor.caretModel.offset
        val inZone = SqlZoneAnalyzer.inChineseZone(editor, offset, settings)

        // 焦点编辑器发生变化时重建基线:视为一次"进入",立即按当前区域状态切换
        if (lastEditorRef?.get() !== editor) {
            lastEditorRef = WeakReference(editor)
            lastInZone = !inZone
        }

        // 边沿触发:只在"进入/离开区域"的瞬间自动切换一次。
        // 在同一区域内(或外)停留期间不干预,尊重用户的手动切换。
        if (inZone == lastInZone) return
        lastInZone = inZone

        if (inZone) {
            WinIme.ensureChinese()
        } else if (settings.autoEnglishOutside) {
            WinIme.ensureEnglish()
        }
    }
}
