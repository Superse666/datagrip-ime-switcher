package com.zcode.imeswitcher

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.panel.ComponentPanelBuilder
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBPanel
import javax.swing.JComponent
import javax.swing.BoxLayout
import javax.swing.Box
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

    override fun getDisplayName(): String = "IME Auto Switcher"

    override fun createComponent(): JComponent {
        val settings = ImeSettings.getInstance()

        enabledBox = JBCheckBox("启用自动切换(总开关)", settings.enabled)
        stringBox = JBCheckBox("字符串内部自动切中文('xxx' 等引号字符串)", settings.enableString)
        lineCommentBox = JBCheckBox("行注释内自动切中文(-- 注释)", settings.enableLineComment)
        blockCommentBox = JBCheckBox("块注释内自动切中文(/* 注释 */)", settings.enableBlockComment)
        autoEnglishBox = JBCheckBox("光标移出上述区域后自动切回英文", settings.autoEnglishOutside)

        val note = ComponentPanelBuilder.createCommentComponent(
            "中文 = 微软拼音,英文 = 美式键盘;手动切换:Alt+Shift+I 或点击状态栏指示器", true
        )

        return JBPanel<JBPanel<*>>().apply {
            border = EmptyBorder(10, 10, 10, 10)
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            for (box in listOf(enabledBox!!, stringBox!!, lineCommentBox!!, blockCommentBox!!, autoEnglishBox!!)) {
                add(box)
                add(Box.createVerticalStrut(6))
            }
            add(Box.createVerticalStrut(8))
            add(note)
        }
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
    }

    override fun disposeUIResources() {
        enabledBox = null
        stringBox = null
        lineCommentBox = null
        blockCommentBox = null
        autoEnglishBox = null
    }
}
