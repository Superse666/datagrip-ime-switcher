package com.zcode.imeswitcher

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

/**
 * 手动中英互切动作，默认快捷键 `Alt+Shift+I`（可在 Keymap 中自定义）。
 */
class ToggleImeAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        WinIme.toggleAsync()
    }

    override fun update(e: AnActionEvent) {
        e.presentation.text = when (WinIme.queryState()) {
            ImeState.CHINESE -> "切换到英文输入法 (Switch to English)"
            ImeState.ENGLISH -> "切换到中文输入法 (Switch to Chinese)"
            ImeState.UNKNOWN -> "切换中英文输入法 (Toggle IME)"
        }
    }
}
