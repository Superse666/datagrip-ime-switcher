package com.zcode.imeswitcher

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

/**
 * 手动中英互切动作,默认快捷键 Alt+Shift+I(可在 Keymap 中修改)。
 */
class ToggleImeAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        WinIme.toggle()
    }

    override fun update(e: AnActionEvent) {
        when (WinIme.queryState()) {
            ImeState.CHINESE -> e.presentation.text = "切换到英文输入法 (Switch to English)"
            ImeState.ENGLISH -> e.presentation.text = "切换到中文输入法 (Switch to Chinese)"
            ImeState.UNKNOWN -> e.presentation.text = "切换中英文输入法 (Toggle IME)"
        }
    }
}
