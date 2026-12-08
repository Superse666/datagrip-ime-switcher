package com.zcode.imeswitcher

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.util.ui.JBUI
import java.awt.Component
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.border.EmptyBorder

/**
 * 插件设置页面：`Settings → Other Settings → IME Auto Switcher`。
 */
class ImeSettingsConfigurable : Configurable {

    private data class ToggleKeyOption(val mode: String, val label: String) {
        override fun toString(): String = label
    }

    private val toggleKeyOptions = arrayOf(
        ToggleKeyOption(ImeSettings.TOGGLE_MODE_AUTO, "自动校准（推荐：优先 Ctrl+Space，失败回退 Shift）"),
        ToggleKeyOption(ImeSettings.TOGGLE_MODE_CTRL_SPACE, "强制使用 Ctrl+Space"),
        ToggleKeyOption(ImeSettings.TOGGLE_MODE_SHIFT, "强制使用 Shift")
    )

    private var enabledBox: JBCheckBox? = null
    private var sqlFilesOnlyBox: JBCheckBox? = null
    private var stringBox: JBCheckBox? = null
    private var doubleQuoteBox: JBCheckBox? = null
    private var lineCommentBox: JBCheckBox? = null
    private var hashCommentBox: JBCheckBox? = null
    private var blockCommentBox: JBCheckBox? = null
    private var autoEnglishBox: JBCheckBox? = null
    private var verboseLoggingBox: JBCheckBox? = null
    private var toggleKeyCombo: ComboBox<ToggleKeyOption>? = null
    private var stateLabel: JBLabel? = null

    override fun getDisplayName(): String = "IME Auto Switcher"

    override fun createComponent(): JComponent {
        val settings = ImeSettings.getInstance()

        enabledBox = JBCheckBox("启用自动切换（总开关）", settings.enabled)
        sqlFilesOnlyBox = JBCheckBox("仅在 SQL 文件与数据库控制台中生效（推荐）", settings.sqlFilesOnly)
        stringBox = JBCheckBox("单引号字符串内自动切中文（'...'）", settings.enableString)
        doubleQuoteBox = JBCheckBox("双引号字符串内自动切中文（\"...\"，标准 SQL 标识符默认不勾选）", settings.enableDoubleQuoteString)
        lineCommentBox = JBCheckBox("双横线行注释内自动切中文（-- 注释）", settings.enableLineComment)
        hashCommentBox = JBCheckBox("井号行注释内自动切中文（# MySQL 注释，SQL Server 请关闭）", settings.enableHashComment)
        blockCommentBox = JBCheckBox("块注释内自动切中文（/* 注释 */）", settings.enableBlockComment)
        autoEnglishBox = JBCheckBox("光标移出上述中文区域后自动切回英文", settings.autoEnglishOutside)
        verboseLoggingBox = JBCheckBox("记录详细诊断日志（输出到 idea.log 的 IME-SWITCHER）", settings.verboseLogging)

        toggleKeyCombo = ComboBox(toggleKeyOptions).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = preferredSize
            selectedItem = findOption(settings.toggleKeyMode)
        }

        val testZhButton = JButton("切到中文").apply {
            addActionListener { WinIme.ensureChineseAsync { refreshStateLabel(it) } }
        }
        val testEnButton = JButton("切到英文").apply {
            addActionListener { WinIme.ensureEnglishAsync { refreshStateLabel(it) } }
        }
        val testToggleButton = JButton("中英互切").apply {
            addActionListener { WinIme.toggleAsync { refreshStateLabel(it) } }
        }
        val recalibrateButton = JButton("重新校准切换键").apply {
            addActionListener {
                WinIme.resetCalibration()
                refreshStateLabel(WinIme.queryState())
            }
        }
        stateLabel = JBLabel(buildStatusLine(WinIme.queryState()))

        val usageNote = createHintLabel(
            "本插件只在「微软拼音」布局内切换中/英模式，不改变 Windows 键盘布局；" +
                "手工切换快捷键 Alt+Shift+I，状态栏左键直接互切、Shift+左键暂停/恢复。"
        )

        val diagNote = createHintLabel(
            "排查提示：若状态栏显示为 --，请先确保当前输入法为微软拼音；若上方按钮点击无效，" +
                "请在“切换键方式”中强制选择与系统设置一致的按键（Ctrl+Space 或 Shift）。"
        )

        return JBPanel<JBPanel<*>>().apply {
            border = EmptyBorder(10, 10, 10, 10)
            layout = BoxLayout(this, BoxLayout.Y_AXIS)

            for (box in listOf(
                enabledBox!!,
                sqlFilesOnlyBox!!,
                stringBox!!,
                doubleQuoteBox!!,
                lineCommentBox!!,
                hashCommentBox!!,
                blockCommentBox!!,
                autoEnglishBox!!,
                verboseLoggingBox!!
            )) {
                box.alignmentX = Component.LEFT_ALIGNMENT
                add(box)
                add(Box.createVerticalStrut(5))
            }

            add(Box.createVerticalStrut(8))
            val keyRow = JBPanel<JBPanel<*>>().apply {
                alignmentX = Component.LEFT_ALIGNMENT
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                add(JBLabel("中英切换键方式："))
                add(Box.createHorizontalStrut(8))
                add(toggleKeyCombo!!)
                add(Box.createHorizontalGlue())
            }
            add(keyRow)

            add(Box.createVerticalStrut(8))
            add(usageNote)
            add(Box.createVerticalStrut(12))

            val buttonRow = JBPanel<JBPanel<*>>().apply {
                alignmentX = Component.LEFT_ALIGNMENT
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                add(testZhButton)
                add(Box.createHorizontalStrut(8))
                add(testEnButton)
                add(Box.createHorizontalStrut(8))
                add(testToggleButton)
                add(Box.createHorizontalStrut(8))
                add(recalibrateButton)
                add(Box.createHorizontalStrut(12))
                add(stateLabel!!)
                add(Box.createHorizontalGlue())
            }
            add(buttonRow)
            add(Box.createVerticalStrut(8))
            add(diagNote)
        }
    }

    private fun createHintLabel(text: String): JBLabel =
        JBLabel("<html><body style='width:580px'>$text</body></html>").apply {
            alignmentX = Component.LEFT_ALIGNMENT
            foreground = JBColor.GRAY
            font = JBUI.Fonts.smallFont()
        }

    private fun findOption(mode: String): ToggleKeyOption {
        return toggleKeyOptions.firstOrNull { it.mode == mode } ?: toggleKeyOptions[0]
    }

    private fun selectedToggleMode(): String {
        val selected = toggleKeyCombo?.selectedItem as? ToggleKeyOption
        return selected?.mode ?: ImeSettings.TOGGLE_MODE_AUTO
    }

    private fun buildStatusLine(state: ImeState): String {
        val text = when (state) {
            ImeState.CHINESE -> "中"
            ImeState.ENGLISH -> "英"
            ImeState.UNKNOWN -> "--"
        }
        return "当前状态: $text | 通道: ${WinIme.activeToggleKeySummary()}"
    }

    private fun refreshStateLabel(state: ImeState) {
        stateLabel?.text = buildStatusLine(state)
    }

    override fun isModified(): Boolean {
        val s = ImeSettings.getInstance()
        return enabledBox?.isSelected != s.enabled ||
            sqlFilesOnlyBox?.isSelected != s.sqlFilesOnly ||
            stringBox?.isSelected != s.enableString ||
            doubleQuoteBox?.isSelected != s.enableDoubleQuoteString ||
            lineCommentBox?.isSelected != s.enableLineComment ||
            hashCommentBox?.isSelected != s.enableHashComment ||
            blockCommentBox?.isSelected != s.enableBlockComment ||
            autoEnglishBox?.isSelected != s.autoEnglishOutside ||
            verboseLoggingBox?.isSelected != s.verboseLogging ||
            selectedToggleMode() != s.toggleKeyMode
    }

    override fun apply() {
        val s = ImeSettings.getInstance()
        val prevKeyMode = s.toggleKeyMode
        enabledBox?.let { s.enabled = it.isSelected }
        sqlFilesOnlyBox?.let { s.sqlFilesOnly = it.isSelected }
        stringBox?.let { s.enableString = it.isSelected }
        doubleQuoteBox?.let { s.enableDoubleQuoteString = it.isSelected }
        lineCommentBox?.let { s.enableLineComment = it.isSelected }
        hashCommentBox?.let { s.enableHashComment = it.isSelected }
        blockCommentBox?.let { s.enableBlockComment = it.isSelected }
        autoEnglishBox?.let { s.autoEnglishOutside = it.isSelected }
        verboseLoggingBox?.let { s.verboseLogging = it.isSelected }
        s.toggleKeyMode = selectedToggleMode()
        if (s.toggleKeyMode != prevKeyMode) {
            WinIme.resetCalibration()
        }
        WinIme.notifyStateRefresh()
    }

    override fun reset() {
        val s = ImeSettings.getInstance()
        enabledBox?.isSelected = s.enabled
        sqlFilesOnlyBox?.isSelected = s.sqlFilesOnly
        stringBox?.isSelected = s.enableString
        doubleQuoteBox?.isSelected = s.enableDoubleQuoteString
        lineCommentBox?.isSelected = s.enableLineComment
        hashCommentBox?.isSelected = s.enableHashComment
        blockCommentBox?.isSelected = s.enableBlockComment
        autoEnglishBox?.isSelected = s.autoEnglishOutside
        verboseLoggingBox?.isSelected = s.verboseLogging
        toggleKeyCombo?.selectedItem = findOption(s.toggleKeyMode)
        refreshStateLabel(WinIme.queryState())
    }

    override fun disposeUIResources() {
        enabledBox = null
        sqlFilesOnlyBox = null
        stringBox = null
        doubleQuoteBox = null
        lineCommentBox = null
        hashCommentBox = null
        blockCommentBox = null
        autoEnglishBox = null
        verboseLoggingBox = null
        toggleKeyCombo = null
        stateLabel = null
    }
}
