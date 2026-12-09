package org.cangnova.cangjie.test.ui

import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.ui.components.UiComponent

/** Action System 的通用 API。 */
class IdeActions internal constructor(private val session: IdeTestSession) {
    fun invoke(actionId: String, component: UiComponent? = null): Unit = session.withRemoteContext {
        require(actionId.isNotBlank())
        session.driver.invokeAction(actionId, now = false, component = component?.component)
        session.keyboard.waitForIdle()
    }
}
