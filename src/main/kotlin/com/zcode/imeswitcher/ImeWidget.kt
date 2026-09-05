package com.zcode.imeswitcher

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Alarm
import java.awt.Component

/**
 * 状态栏指示器:显示当前输入法状态(中 / EN),点击切换。
 */
class ImeWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = "ZcodeImeWidget"
    override fun getDisplayName(): String = "IME Auto Switcher"
    override fun isAvailable(project: Project): Boolean = true
    override fun createWidget(project: Project): StatusBarWidget = ImeWidget(project)
    override fun disposeWidget(widget: StatusBarWidget) {
        widget.dispose()
    }
}

class ImeWidget(project: Project) : StatusBarWidget, StatusBarWidget.TextPresentation {

    private var statusBar: StatusBar? = null
    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)

    @Volatile
    private var currentText: String = "--"

    override fun ID(): String = "ZcodeImeWidget"

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
        scheduleRefresh()
    }

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun getText(): String = currentText

    override fun getTooltipText(): String =
        "输入法状态:中 = 微软拼音,EN = 英文(点击切换,快捷键 Alt+Shift+I)"

    override fun getAlignment(): Float = Component.CENTER_ALIGNMENT

    override fun dispose() {
        // alarm 以 this 为 parentDisposable,自动销毁
    }

    private fun scheduleRefresh() {
        alarm.addRequest({ refresh() }, 1000)
    }

    private fun refresh() {
        val text = when (WinIme.queryState()) {
            ImeState.CHINESE -> "中"
            ImeState.ENGLISH -> "EN"
            ImeState.UNKNOWN -> "--"
        }
        if (text != currentText) {
            currentText = text
            statusBar?.updateWidget(ID())
        }
        scheduleRefresh()
    }
}
