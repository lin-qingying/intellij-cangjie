package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import java.util.concurrent.atomic.AtomicReference

/** 仅用于 Given 阶段预设 IDE 开关；测试运行端负责方法作用域还原。 */
internal object UiTestEnvironmentSettings {
    fun setQuickDocumentation(enabled: Boolean): Boolean = onEdt {
        EditorSettingsExternalizable.getInstance().setShowQuickDocOnMouseOverElement(enabled)
        EditorSettingsExternalizable.getInstance().isShowQuickDocOnMouseOverElement
    }
    fun quickDocumentation(): Boolean = onEdt { EditorSettingsExternalizable.getInstance().isShowQuickDocOnMouseOverElement }
    private fun <T> onEdt(action: () -> T): T {
        val result = AtomicReference<T>()
        ApplicationManager.getApplication().invokeAndWait { result.set(action()) }
        return result.get()
    }
}
