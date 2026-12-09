package org.cangnova.cangjie.test.ui

import java.time.Duration
import com.intellij.driver.sdk.ui.xQuery
import com.intellij.driver.sdk.ui.components.common.toolwindows.StripeButtonUi
import com.intellij.driver.sdk.ui.components.elements.tree

/** 工具窗口的 Action 激活与组件树内容查询。 */
class ToolWindowComponent internal constructor(private val session: IdeTestSession, private val id: String) {
    private val locator = UiLocator.XQuery(xQuery {
        componentWithChild(byType("com.intellij.toolWindow.InternalDecoratorImpl"), byVisibleText(id))
    })
    fun activate() {
        val actionId = session.driver.utility(StripeButtonUi.ActivateToolWindowActionManager::class)
            .getActionIdForToolWindow(id)
        session.actions.invoke(actionId)
    }
    fun waitForVisible(timeout: Duration = Duration.ofSeconds(10)) = session.ui.waitForVisible(locator, timeout)
    fun texts(): List<String> = session.ui.find(locator).getAllTexts().map { it.text }

    /** 只读取工具窗口主树的展开路径，避免把编辑器预览正文当成搜索结果。 */
    fun treePaths(): List<List<String>> = session.withRemoteContext {
        session.ui.find(locator).tree().collectExpandedPaths().map { it.path }
    }
}
