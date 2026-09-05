package com.zcode.imeswitcher

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.xmlb.XmlSerializerUtil

@State(name = "ZcodeImeSettings", storages = [Storage("zcode-ime.xml")])
class ImeSettings : PersistentStateComponent<ImeSettings> {

    var enabled: Boolean = true
    var enableString: Boolean = true
    var enableLineComment: Boolean = true
    var enableBlockComment: Boolean = true
    var autoEnglishOutside: Boolean = true

    override fun getState(): ImeSettings = this

    override fun loadState(state: ImeSettings) {
        XmlSerializerUtil.copyBean(state, this)
    }

    companion object {
        @JvmStatic
        fun getInstance(): ImeSettings =
            ApplicationManager.getApplication().getService(ImeSettings::class.java)
    }
}
