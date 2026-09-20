package com.zcode.imeswitcher

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Disposer
import com.intellij.util.Alarm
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

    private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance("IME-SWITCHER")

    /**
     * 切英文前的复核延迟(毫秒)。
     * 打字(尤其是拼音组合输入)过程中,光标位置会出现瞬时性的"区外"误判,
     * 立即切换会把正在输入的中文打断;因此切英文前先等一小段,再复核一次位置,
     * 确认真的在区外才切。切中文不受此延迟影响,保持即时。
     */
    private const val ENGLISH_CHECK_DELAY_MS = 120

    private const val DEBUG_EVENT_LIMIT = 200

    /** 上一个焦点编辑器(弱引用,防泄漏),用于检测焦点编辑器切换 */
    private var lastEditorRef: WeakReference<Editor>? = null

    /** 焦点编辑器上次是否处于中文区域 */
    private var lastInZone: Boolean = false

    private var debugEventCount = 0

    private var composeSkipCount = 0

    private val alarm: Alarm by lazy {
        Alarm(Alarm.ThreadToUse.SWING_THREAD, Disposer.newDisposable("IME-SWITCHER"))
    }

    @Volatile
    private var englishCheckPending = false

    @Volatile
    private var pendingProject: Project? = null

    @Volatile
    private var pendingEditorRef: WeakReference<Editor>? = null

    fun install(project: Project) {
        WinIme.init()
        val s = ImeSettings.getInstance()
        LOG.info(
            "AutoSwitch 安装: enabled=${s.enabled}, string=${s.enableString}, " +
                    "lineComment=${s.enableLineComment}, blockComment=${s.enableBlockComment}, " +
                    "autoEnglishOutside=${s.autoEnglishOutside}"
        )

        // 只用光标事件作为唯一触发源:
        // 打字会同时产生"文档变更"和"光标移动"两类事件,两路一起用会让同一次按键
        // 在两个不同的偏移量上各判断一次,导致区域状态来回横跳。
        val caretListener = object : CaretListener {
            override fun caretAdded(event: CaretEvent) = handle(project, event.editor, "caret+")
            override fun caretRemoved(event: CaretEvent) = handle(project, event.editor, "caret-")
            override fun caretPositionChanged(event: CaretEvent) = handle(project, event.editor, "caret")
        }
        EditorFactory.getInstance().eventMulticaster.addCaretListener(caretListener, project)
    }

    private fun handle(project: Project, editor: Editor, source: String) {
        val settings = ImeSettings.getInstance()
        if (!settings.enabled) return
        // 只响应本项目的编辑器,且输入焦点必须真的在它上面
        if (editor.project !== project) return
        if (!editor.contentComponent.hasFocus()) return

        // 拼音组合进行中(候选词未上屏)→ 完全不干预:
        // 组合串里会出现"xue's"这类分音标,任何区域判断都会误判,任何切换都会打断输入
        if (WinIme.isComposing()) {
            if (composeSkipCount < 10) {
                composeSkipCount++
                LOG.info("拼音组合进行中,跳过本次处理($composeSkipCount)")
            }
            return
        }

        val caretModel = editor.caretModel
        val offset = caretModel.offset
        val caretCount = caretModel.caretCount
        val inZone = SqlZoneAnalyzer.inChineseZone(editor, offset, settings)

        if (debugEventCount < DEBUG_EVENT_LIMIT) {
            debugEventCount++
            val snippet = try {
                val doc = editor.document
                val a = maxOf(0, offset - 12)
                val b = minOf(doc.textLength, offset + 12)
                doc.charsSequence.subSequence(a, b).toString().replace("\n", "⏎")
            } catch (t: Throwable) {
                "?"
            }
            LOG.info("事件#$debugEventCount [$source] carets=$caretCount offset=$offset inZone=$inZone 上下文«$snippet»")
        }

        // 多光标编辑时区域状态本就会来回变,直接暂停自动切换,避免疯狂抖动
        if (caretCount > 1) {
            LOG.info("多光标(carets=$caretCount),暂停自动切换")
            return
        }

        // 焦点编辑器发生变化时重建基线:视为一次"进入",立即按当前区域状态切换
        if (lastEditorRef?.get() !== editor) {
            lastEditorRef = WeakReference(editor)
            lastInZone = !inZone
        }

        if (inZone) {
            // 区内:只在"进入"的瞬间切一次中文;停留期间完全不干预,尊重手动切换
            if (inZone != lastInZone) {
                lastInZone = true
                LOG.info("区域判定: 进入中文区(offset=$offset) → 立即切中文")
                WinIme.ensureChinese()
            }
        } else {
            // 区外:延迟复核后再切英文(避免打字过程中的瞬时误判打断中文输入)
            lastInZone = false
            if (settings.autoEnglishOutside) {
                scheduleEnglishCheck(project, editor)
            }
        }
    }

    private fun scheduleEnglishCheck(project: Project, editor: Editor) {
        pendingProject = project
        pendingEditorRef = WeakReference(editor)
        if (englishCheckPending) return
        englishCheckPending = true
        alarm.addRequest({
            englishCheckPending = false
            val p = pendingProject ?: return@addRequest
            val e = pendingEditorRef?.get() ?: return@addRequest
            performEnglishCheck(p, e)
        }, ENGLISH_CHECK_DELAY_MS)
    }

    private fun performEnglishCheck(project: Project, editor: Editor) {
        val settings = ImeSettings.getInstance()
        if (!settings.enabled || !settings.autoEnglishOutside) return
        if (editor.project !== project) return
        if (!editor.contentComponent.hasFocus()) return
        // 复核时若已进入拼音组合,同样不打断
        if (WinIme.isComposing()) {
            LOG.info("区外复核时正在拼音组合,不切换")
            return
        }
        val offset = editor.caretModel.offset
        val stillOutside = !SqlZoneAnalyzer.inChineseZone(editor, offset, settings)
        if (stillOutside) {
            LOG.info("区外复核通过(offset=$offset) → 切英文")
            WinIme.ensureEnglish()
        } else {
            LOG.info("区外为瞬时抖动,复核时已回到区内(offset=$offset),不切换")
        }
    }
}
