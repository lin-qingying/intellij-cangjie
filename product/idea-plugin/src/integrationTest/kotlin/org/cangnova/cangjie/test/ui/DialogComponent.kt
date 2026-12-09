package org.cangnova.cangjie.test.ui

import java.time.Duration

/** 按标题定位对话框，并通过可访问按钮名称执行确认或取消。 */
class DialogComponent internal constructor(private val session: IdeTestSession, title: String) {
    private val locator = UiLocator.XQuery("//div[@title=${xpathLiteral(title)}]")
    fun waitForVisible(timeout: Duration = Duration.ofSeconds(10)) = session.ui.waitForVisible(locator, timeout)
    fun pressButton(name: String) {
        session.ui.find(locator).x("//div[@accessiblename=${xpathLiteral(name)}]").click()
        session.keyboard.waitForIdle()
    }
    fun texts(): List<String> = session.ui.find(locator).getAllTexts().map { it.text }
    fun waitForGone(timeout: Duration = Duration.ofSeconds(10)) = session.ui.waitForGone(locator, timeout)
}
