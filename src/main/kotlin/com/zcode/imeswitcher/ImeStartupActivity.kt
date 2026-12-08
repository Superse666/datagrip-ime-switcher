package com.zcode.imeswitcher

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.Alarm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * 项目启动活动：确保应用级输入法自动切换服务已安装（多项目共用同一监听实例，支持动态卸载）。
 */
class ImeStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        withContext(Dispatchers.EDT) {
            ApplicationManager.getApplication()
                .getService(ImeSwitchService::class.java)
                .ensureInstalled()
        }
    }
}

/**
 * 应用级输入法自动切换核心服务：
 * - 单例安装全局 `CaretListener`，生命周期绑定于 [ImeSwitchService]（支持动态卸载与资源释放）；
 * - 严格边沿触发：仅在“区外 → 区内”和“区内 → 区外”跨越边界时动作，区内与区外停留期间均尊重手动切换；
 * - 离开中文区先取消旧任务并延迟复核，若短时间内重入中文区则立即取消切英文，避免打字抖动；
 * - 支持忽略单行搜索/过滤输入框与非 SQL 文件过滤。
 */
@Service(Service.Level.APP)
class ImeSwitchService : Disposable {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)

    @Volatile
    private var installed: Boolean = false

    private var lastEditorRef: WeakReference<Editor>? = null
    private var lastInZone: Boolean = false

    @Volatile
    private var pendingCheckToken: Long = 0L

    @Volatile
    private var pendingEditorRef: WeakReference<Editor>? = null

    fun ensureInstalled() {
        if (installed) {
            return
        }
        synchronized(this) {
            if (installed) {
                return
            }
            installed = true
            WinIme.init()
            val s = ImeSettings.getInstance()
            LOG.info(
                "IME Auto Switcher 已安装: enabled=${s.enabled}, sqlOnly=${s.sqlFilesOnly}, " +
                    "string=${s.enableString}, doubleQuote=${s.enableDoubleQuoteString}, " +
                    "lineComment=${s.enableLineComment}, hashComment=${s.enableHashComment}, " +
                    "blockComment=${s.enableBlockComment}, autoEnglish=${s.autoEnglishOutside}, " +
                    "toggleKey=${s.toggleKeyMode}"
            )

            val caretListener = object : CaretListener {
                override fun caretAdded(event: CaretEvent) = handleCaretEvent(event.editor, "caret+")
                override fun caretRemoved(event: CaretEvent) = handleCaretEvent(event.editor, "caret-")
                override fun caretPositionChanged(event: CaretEvent) = handleCaretEvent(event.editor, "caret")
            }
            EditorFactory.getInstance().eventMulticaster.addCaretListener(caretListener, this)
        }
    }

    private fun handleCaretEvent(editor: Editor, source: String) {
        val settings = ImeSettings.getInstance()
        if (!settings.enabled) {
            return
        }
        if (editor.isDisposed || !editor.contentComponent.hasFocus()) {
            return
        }
        // 忽略 Ctrl+F 搜索框、重命名框等单行输入组件
        if (editor.isOneLineMode) {
            return
        }
        if (settings.sqlFilesOnly && !isSqlDocument(editor)) {
            return
        }
        // 拼音组合未上屏期间完全静默，防止打断选词或被 xue's 类分音标误导
        if (WinIme.isComposing()) {
            logVerbose(settings, "[$source] 拼音组合进行中，跳过本次事件")
            return
        }

        val caretModel = editor.caretModel
        val caretCount = caretModel.caretCount
        if (caretCount > 1) {
            logVerbose(settings, "[$source] 多光标编辑(carets=$caretCount)，暂停自动切换")
            return
        }

        val offset = caretModel.offset
        val inZone = SqlZoneAnalyzer.inChineseZone(editor, offset, settings)
        val editorSwitched = lastEditorRef?.get() !== editor

        logVerbose(
            settings,
            "[$source] offset=$offset inZone=$inZone lastInZone=$lastInZone switched=$editorSwitched"
        )

        if (editorSwitched) {
            lastEditorRef = WeakReference(editor)
            lastInZone = inZone
            if (inZone) {
                cancelPendingEnglishCheck()
                WinIme.ensureChineseAsync()
            } else if (settings.autoEnglishOutside) {
                scheduleEnglishCheck(editor)
            }
            return
        }

        if (inZone) {
            cancelPendingEnglishCheck()
            if (!lastInZone) {
                lastInZone = true
                logVerbose(settings, "进入中文区(offset=$offset) -> 异步切中文")
                WinIme.ensureChineseAsync()
            }
        } else if (lastInZone) {
            // 严格边沿触发：仅在“区内 -> 区外”跨越瞬间调度复核切英文
            lastInZone = false
            if (settings.autoEnglishOutside) {
                scheduleEnglishCheck(editor)
            }
        }
    }

    private fun scheduleEnglishCheck(editor: Editor) {
        val token = ++pendingCheckToken
        pendingEditorRef = WeakReference(editor)
        alarm.cancelAllRequests()
        alarm.addRequest({
            performEnglishCheck(token)
        }, ENGLISH_CHECK_DELAY_MS)
    }

    private fun cancelPendingEnglishCheck() {
        pendingCheckToken++
        pendingEditorRef = null
        alarm.cancelAllRequests()
    }

    private fun performEnglishCheck(expectedToken: Long) {
        if (expectedToken != pendingCheckToken) {
            return
        }
        val editor = pendingEditorRef?.get() ?: return
        val settings = ImeSettings.getInstance()
        if (!settings.enabled || !settings.autoEnglishOutside) {
            return
        }
        if (editor.isDisposed || editor.isOneLineMode || !editor.contentComponent.hasFocus()) {
            return
        }
        if (settings.sqlFilesOnly && !isSqlDocument(editor)) {
            return
        }
        if (WinIme.isComposing()) {
            logVerbose(settings, "区外延迟复核时正在拼音组合，保持现状")
            return
        }

        val offset = editor.caretModel.offset
        val stillOutside = !SqlZoneAnalyzer.inChineseZone(editor, offset, settings)
        if (stillOutside) {
            lastInZone = false
            logVerbose(settings, "区外延迟复核通过(offset=$offset) -> 异步切英文")
            WinIme.ensureEnglishAsync()
        } else {
            lastInZone = true
            logVerbose(settings, "区外延迟复核时光标已回到中文区(offset=$offset)，取消切英文")
        }
    }

    private fun isSqlDocument(editor: Editor): Boolean {
        val vfile: VirtualFile = FileDocumentManager.getInstance().getFile(editor.document) ?: return false
        val ext = vfile.extension?.lowercase()
        if (ext != null && ext in SQL_EXTENSIONS) {
            return true
        }
        val fileType = vfile.fileType
        val defaultExt = fileType.defaultExtension.lowercase()
        if (defaultExt in SQL_EXTENSIONS) {
            return true
        }
        val typeName = fileType.name.lowercase()
        return typeName.contains("sql")
    }

    private fun logVerbose(settings: ImeSettings, message: String) {
        if (settings.verboseLogging) {
            LOG.info(message)
        } else {
            LOG.debug(message)
        }
    }

    override fun dispose() {
        cancelPendingEnglishCheck()
        lastEditorRef = null
        installed = false
        WinIme.shutdown()
    }

    companion object {
        private val LOG = Logger.getInstance("IME-SWITCHER")
        private const val ENGLISH_CHECK_DELAY_MS: Int = 120
        private val SQL_EXTENSIONS: Set<String> = setOf(
            "sql", "ddl", "dml", "psql", "pgsql", "mysql", "tsql", "plsql",
            "pls", "pks", "pkb", "prc", "fnc", "trg", "vw", "cql", "hql"
        )
    }
}
