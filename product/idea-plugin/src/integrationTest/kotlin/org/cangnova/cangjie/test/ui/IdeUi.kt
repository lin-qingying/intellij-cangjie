package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.ui.components.elements.JTextFieldUI
import com.intellij.driver.sdk.ui.components.elements.JListUiComponent
import java.time.Duration
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.ui.components.UiComponent
import java.awt.Robot

/** 通过 Driver UI Robot 提供稳定定位器工厂，并保留底层 Driver UI 扩展能力。 */
class IdeUi internal constructor(private val session: IdeTestSession) {
    /** 以 Driver 的原生 UI Robot 访问窗口层级、弹窗、对话框、列表、树和工具窗口。 */
    val robot
        get() = session.driver.ui

    val projectView get() = ProjectViewComponent(session)
    val completionLookup get() = CompletionLookupComponent(session)
    fun toolWindow(id: String) = ToolWindowComponent(session, id)
    fun dialog(title: String) = DialogComponent(session, title)

    fun click(locator: UiLocator): Unit = session.withRemoteContext { find(locator).click(); session.keyboard.waitForIdle() }
    fun doubleClick(locator: UiLocator): Unit = session.withRemoteContext { find(locator).doubleClick(); session.keyboard.waitForIdle() }
    fun rightClick(locator: UiLocator): Unit = session.withRemoteContext { find(locator).rightClick(); session.keyboard.waitForIdle() }
    fun setText(locator: UiLocator, text: String): Unit = session.withRemoteContext {
        pageObject(locator.toXPath(), JTextFieldUI::class.java).text = text
        session.keyboard.waitForIdle()
    }
    fun select(locator: UiLocator, item: String): Unit = session.withRemoteContext {
        pageObject(locator.toXPath(), JListUiComponent::class.java).clickItem(item)
        session.keyboard.waitForIdle()
    }
    fun waitForVisible(locator: UiLocator, timeout: Duration = Duration.ofSeconds(10)): UiComponent {
        val component = find(locator)
        session.waits.until("visible $locator", timeout) { component.present() && component.component.isShowing() }
        return component
    }
    fun waitForGone(locator: UiLocator, timeout: Duration = Duration.ofSeconds(10)) =
        session.waits.until("gone $locator", timeout) { find(locator).notPresent() }

    /** 按可访问名称、可见文本、组件类型或自定义 XPath 查找 UI 控件。 */
    fun find(locator: UiLocator) = robot.x(locator.toXPath())

    /** 用自定义 XPath 定位控件，适合页面对象和 Driver 扩展。 */
    fun find(xpath: String) = robot.x(xpath)

    /** 以调用者声明的 Page Object 类型和 XPath 构造页面对象。 */
    fun <T : UiComponent> pageObject(xpath: String, type: Class<T>): T = robot.x(xpath, type)

    /** 断言控件当前存在于可见界面。 */
    fun assertVisible(locator: UiLocator): UiComponent = find(locator).also { component ->
        if (!component.withComponent { it.isShowing() }) throw AssertionError("UI control is not visible: $locator")
    }

    /** 断言控件包含指定可见文本。 */
    fun assertText(locator: UiLocator, expected: String): UiComponent = find(locator).also { component ->
        if (!component.hasSubtext(expected)) throw AssertionError("UI control $locator does not contain '$expected'")
    }

    /** 断言控件当前拥有键盘焦点。 */
    fun assertFocused(locator: UiLocator): UiComponent = find(locator).also { component ->
        if (!component.isFocusOwner()) throw AssertionError("UI control is not focused: $locator")
    }

    /** 断言控件处于启用状态。 */
    fun assertEnabled(locator: UiLocator): UiComponent = find(locator).also { component ->
        if (!component.isEnabled()) throw AssertionError("UI control is disabled: $locator")
    }

}
