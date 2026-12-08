package com.zcode.imeswitcher

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Alarm
import com.intellij.util.Consumer
import java.awt.Component
import java.awt.event.MouseEvent

/**
 * 状态栏输入法指示器工厂。
 */
class ImeWidgetFactory : StatusBarWidgetFactory {

    override fun getId(): String = WIDGET_ID

    override fun getDisplayName(): String = "IME Auto Switcher"

    override fun isAvailable(project: Project): Boolean = true

    override fun createWidget(project: Project): StatusBarWidget = ImeWidget()

    override fun disposeWidget(widget: StatusBarWidget) {
        widget.dispose()
    }

    companion object {
        const val WIDGET_ID: String = "ZcodeImeWidget"
    }
}

/**
 * 状态栏输入法指示器：
 * - 实时展示当前输入法模式（`中` / `英`，暂停自动切换时显示 `⏸中` / `⏸英`）；
 * - 左键点击：立即中英互切；
 * - Shift + 左键点击：快速暂停 / 恢复自动切换；
 * - 状态轮询运行在后台线程池，并通过 [WinIme] 状态回调实现切换后毫秒级即时刷新。
 */
class ImeWidget : StatusBarWidget, StatusBarWidget.TextPresentation {

    private var statusBar: StatusBar? = null
    private val pollAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

    @Volatile
    private var currentText: String = "--"

    @Volatile
    private var disposed: Boolean = false

    private val stateListener: (ImeState) -> Unit = { state ->
        updateDisplayFromState(state)
    }

    override fun ID(): String = ImeWidgetFactory.WIDGET_ID

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
        WinIme.addStateListener(stateListener)
        WinIme.notifyStateRefresh()
        scheduleBackgroundPoll()
    }

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun getText(): String = currentText

    override fun getTooltipText(): String {
        val autoEnabled = try {
            ImeSettings.getInstance().enabled
        } catch (t: Throwable) {
            true
        }
        val statusTag = if (autoEnabled) "自动切换已启用" else "自动切换已暂停"
        return "输入法状态（$statusTag）：中 = 中文，英 = 英文 | 左键点击：中英互切（Alt+Shift+I） | Shift+左键：暂停/恢复自动切换"
    }

    override fun getAlignment(): Float = Component.CENTER_ALIGNMENT

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { event ->
        if (event != null && event.isShiftDown) {
            val settings = ImeSettings.getInstance()
            settings.enabled = !settings.enabled
            WinIme.notifyStateRefresh()
        } else {
            WinIme.toggleAsync()
        }
    }

    override fun dispose() {
        disposed = true
        WinIme.removeStateListener(stateListener)
        statusBar = null
    }

    private fun scheduleBackgroundPoll() {
        if (disposed) {
            return
        }
        pollAlarm.addRequest({
            if (!disposed) {
                val state = WinIme.queryState()
                ApplicationManager.getApplication()?.invokeLater {
                    if (!disposed) {
                        updateDisplayFromState(state)
                    }
                }
                scheduleBackgroundPoll()
            }
        }, POLL_INTERVAL_MS)
    }

    private fun updateDisplayFromState(state: ImeState) {
        val base = when (state) {
            ImeState.CHINESE -> "中"
            ImeState.ENGLISH -> "英"
            ImeState.UNKNOWN -> "--"
        }
        val autoEnabled = try {
            ImeSettings.getInstance().enabled
        } catch (t: Throwable) {
            true
        }
        val formatted = if (autoEnabled) base else "⏸$base"
        if (formatted != currentText) {
            currentText = formatted
            statusBar?.updateWidget(ID())
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS: Int = 1200
    }
}
