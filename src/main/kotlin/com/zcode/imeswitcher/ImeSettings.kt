package com.zcode.imeswitcher

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.xmlb.XmlSerializerUtil

/**
 * 插件全局持久化配置服务。
 *
 * 保持与 v1.1.x 字段名与默认值完全向后兼容，平滑升级已有 `zcode-ime.xml`。
 */
@State(name = "ZcodeImeSettings", storages = [Storage("zcode-ime.xml")])
class ImeSettings : PersistentStateComponent<ImeSettings> {

    /** 自动切换总开关 */
    var enabled: Boolean = true

    /** 单引号字符串 `'...'` 内自动切中文 */
    var enableString: Boolean = true

    /** 双引号 `"..."` 内自动切中文（默认关闭，避免 ANSI SQL 双引号标识符误切中文） */
    var enableDoubleQuoteString: Boolean = false

    /** 标准 `--` 行注释内自动切中文 */
    var enableLineComment: Boolean = true

    /** MySQL `#` 行注释内自动切中文（默认关闭，避免与 SQL Server `#temp` 临时表冲突） */
    var enableHashComment: Boolean = false

    /** `/* ... */` 块注释内自动切中文 */
    var enableBlockComment: Boolean = true

    /** 光标移出中文区域后自动切回英文 */
    var autoEnglishOutside: Boolean = true

    /** 仅对 SQL 文件与数据库查询控制台启用自动切换 */
    var sqlFilesOnly: Boolean = true

    /** 中英切换键模式：AUTO / CTRL_SPACE / SHIFT */
    var toggleKeyMode: String = TOGGLE_MODE_AUTO

    /** 是否输出详细诊断日志（默认关闭，避免刷屏与泄露 SQL 文本） */
    var verboseLogging: Boolean = false

    override fun getState(): ImeSettings = this

    override fun loadState(state: ImeSettings) {
        XmlSerializerUtil.copyBean(state, this)
    }

    companion object {
        const val TOGGLE_MODE_AUTO: String = "AUTO"
        const val TOGGLE_MODE_CTRL_SPACE: String = "CTRL_SPACE"
        const val TOGGLE_MODE_SHIFT: String = "SHIFT"

        /**
         * 获取全局配置单例。
         *
         * @return 当前应用级 [ImeSettings] 实例
         */
        @JvmStatic
        fun getInstance(): ImeSettings =
            ApplicationManager.getApplication().getService(ImeSettings::class.java)
    }
}
