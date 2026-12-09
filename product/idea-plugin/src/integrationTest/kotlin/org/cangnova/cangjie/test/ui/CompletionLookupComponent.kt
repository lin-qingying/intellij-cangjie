package org.cangnova.cangjie.test.ui

import com.intellij.driver.sdk.ui.components.elements.JListUiComponent
import java.awt.event.KeyEvent
import java.time.Duration

/** 代码补全的可见候选列表与真实选择行为。 */
class CompletionLookupComponent internal constructor(private val session: IdeTestSession) {
    private val locator = UiLocator.XQuery("//div[@class='LookupList']")
    private val list get() = session.ui.pageObject(locator.toXPath(), JListUiComponent::class.java)
    fun waitForVisible(timeout: Duration = Duration.ofSeconds(10)) { session.ui.waitForVisible(locator, timeout) }
    fun items(): List<String> = session.withRemoteContext { list.items }
    fun select(item: String): Unit = session.withRemoteContext {
        list.clickItem(item)
        session.keyboard.press(KeyEvent.VK_ENTER)
        session.ui.waitForGone(locator)
    }
}
