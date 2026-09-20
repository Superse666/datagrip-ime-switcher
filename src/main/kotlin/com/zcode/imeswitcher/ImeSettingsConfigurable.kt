package com.zcode.imeswitcher

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.panel.ComponentPanelBuilder
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.border.EmptyBorder

/**
 * 设置页:Settings → Other Settings → IME Auto Switcher
 */
class ImeSettingsConfigurable : Configurable {

    private var enabledBox: JBCheckBox? = null
    private var stringBox: JBCheckBox? = null
    private var lineCommentBox: JBCheckBox? = null
    private var blockCommentBox: JBCheckBox? = null
    private var autoEnglishBox: JBCheckBox? = null
    private var stateLabel: JBLabel? = null

    override fun getDisplayName(): String = "IME Auto Switcher"

    override fun createComponent(): JComponent {
        val settings = ImeSettings.getInstance()

        enabledBox = JBCheckBox("启用自动切换(总开关)", settings.enabled)
        stringBox = JBCheckBox("字符串内部自动切中文('xxx' 等引号字符串)", settings.enableString)
        lineCommentBox = JBCheckBox("行注释内自动切中文(-- 注释)", settings.enableLineComment)
        blockCommentBox = JBCheckBox("块注释内自动切中文(/* 注释 */)", settings.enableBlockComment)
        autoEnglishBox = JBCheckBox("光标移出上述区域后自动切回英文", settings.autoEnglishOutside)

        // 诊断用:一键测试输入法切换本身是否可用(不经过光标判断)
        val testZhButton = JButton("测试:立即切到中文").apply {
            addActionListener { refreshStateLabel(WinIme.ensureChinese()) }
        }
        val testEnButton = JButton("测试:立即切到英文").apply {
            addActionListener { refreshStateLabel(WinIme.ensureEnglish()) }
        }
        val testShiftButton = JButton("测试:模拟 Shift 切换").apply {
            addActionListener {
                WinIme.toggle()
                refreshStateLabel(Unit)
            }
        }
        stateLabel = JBLabel("当前输入法状态: " + stateText(WinIme.queryState()))

        val note = ComponentPanelBuilder.createCommentComponent(
            "本插件只切换微软拼音内部的中/英模式(托盘「中」字图标),不改变 Windows 键盘布局;" +
                    "手动切换:Alt+Shift+I 或点击状态栏指示器", true
        )
        val diagNote = ComponentPanelBuilder.createCommentComponent(
            "自动切换不生效时:先点“切到中文/切到英文”按钮——按钮有效说明切换功能正常,问题在区域判断;" +
                    "按钮无效而“模拟 Shift”有效,说明需要改用按键模拟方式。诊断日志见 idea.log 的 IME-SWITCHER 关键字", true
        )

        return JBPanel<JBPanel<*>>().apply {
            border = EmptyBorder(10, 10, 10, 10)
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            for (box in listOf(
                enabledBox!!, stringBox!!, lineCommentBox!!, blockCommentBox!!, autoEnglishBox!!
            )) {
                add(box)
                add(Box.createVerticalStrut(6))
            }
            add(Box.createVerticalStrut(8))
            add(note)
            add(Box.createVerticalStrut(12))
            val buttonRow = JBPanel<JBPanel<*>>().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                add(testZhButton)
                add(Box.createHorizontalStrut(8))
                add(testEnButton)
                add(Box.createHorizontalStrut(8))
                add(testShiftButton)
                add(Box.createHorizontalStrut(12))
                add(stateLabel!!)
                add(Box.createHorizontalGlue())
            }
            add(buttonRow)
            add(Box.createVerticalStrut(8))
            add(diagNote)
        }
    }

    private fun stateText(state: ImeState): String = when (state) {
        ImeState.CHINESE -> "中"
        ImeState.ENGLISH -> "英"
        ImeState.UNKNOWN -> "--"
    }

    private fun refreshStateLabel(@Suppress("UNUSED_PARAMETER") ignored: Unit) {
        stateLabel?.text = "当前输入法状态: " + stateText(WinIme.queryState())
    }

    override fun isModified(): Boolean {
        val s = ImeSettings.getInstance()
        return enabledBox?.isSelected != s.enabled ||
                stringBox?.isSelected != s.enableString ||
                lineCommentBox?.isSelected != s.enableLineComment ||
                blockCommentBox?.isSelected != s.enableBlockComment ||
                autoEnglishBox?.isSelected != s.autoEnglishOutside
    }

    override fun apply() {
        val s = ImeSettings.getInstance()
        enabledBox?.let { s.enabled = it.isSelected }
        stringBox?.let { s.enableString = it.isSelected }
        lineCommentBox?.let { s.enableLineComment = it.isSelected }
        blockCommentBox?.let { s.enableBlockComment = it.isSelected }
        autoEnglishBox?.let { s.autoEnglishOutside = it.isSelected }
    }

    override fun reset() {
        val s = ImeSettings.getInstance()
        enabledBox?.isSelected = s.enabled
        stringBox?.isSelected = s.enableString
        lineCommentBox?.isSelected = s.enableLineComment
        blockCommentBox?.isSelected = s.enableBlockComment
        autoEnglishBox?.isSelected = s.autoEnglishOutside
        stateLabel?.text = "当前输入法状态: " + stateText(WinIme.queryState())
    }

    override fun disposeUIResources() {
        enabledBox = null
        stringBox = null
        lineCommentBox = null
        blockCommentBox = null
        autoEnglishBox = null
        stateLabel = null
    }
}
