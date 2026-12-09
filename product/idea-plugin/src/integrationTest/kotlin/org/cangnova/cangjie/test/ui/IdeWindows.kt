package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.JEditorUiComponent
import com.intellij.driver.sdk.ui.xQuery
import java.time.Duration

/** 从同一 Driver 的组件树读取可见窗口和页面内容，不在 IDE 后端枚举系统窗口。 */
class IdeWindows internal constructor(private val session: IdeTestSession) {
    val robot get() = session.ui.robot
    fun find(locator: UiLocator) = session.ui.find(locator)
    fun assertVisible(locator: UiLocator): UiComponent = session.ui.assertVisible(locator)

    fun visibleContents(): List<String> = session.withRemoteContext {
        robot.xx("//div[not(ancestor::div)]").list().filter { it.component.isShowing() }.map { contents(it) }
    }

    fun visibleComponentContents(componentClassName: String): List<String> = session.withRemoteContext {
        require(componentClassName.isNotBlank())
        robot.xx { byType(componentClassName) }.list()
            .filter { it.component.isShowing() }.map { contents(it) }
    }

    private fun contents(root: UiComponent): String = buildList {
        addAll(root.getAllTexts().map { it.text })
        root.xx("//div[@class='EditorComponentImpl']", JEditorUiComponent::class.java).list()
            .filter { it.component.isShowing() }.forEach { add(it.text) }
        root.xx(HtmlPaneUiComponent::class.java) { byType("javax.swing.JEditorPane") }.list()
            .filter { it.component.isShowing() }.forEach { add(it.content().text) }
    }.filter(String::isNotBlank).distinct().joinToString("\n")

    internal fun documentationPanes(): List<HtmlPaneUiComponent> {
        val popup = "//div[@class='HeavyWeightWindow' or @class='JBPopupPanel' or @class='Window' or @class='MyDialog']"
        val pane = xQuery { byType("javax.swing.JEditorPane") }
        return robot.xx(popup + pane, HtmlPaneUiComponent::class.java).list()
            .filter { it.component.isShowing() && it.isHtml() }
    }

    fun waitForComponentContents(componentClassName: String, timeout: Duration = Duration.ofSeconds(10), condition: (List<String>) -> Boolean): List<String> =
        awaitContents("component $componentClassName", timeout, { visibleComponentContents(componentClassName) }, condition)

    fun waitForVisibleContent(timeout: Duration = Duration.ofSeconds(10), condition: (List<String>) -> Boolean): List<String> =
        awaitContents("window contents", timeout, ::visibleContents, condition)

    private fun awaitContents(description: String, timeout: Duration, read: () -> List<String>, condition: (List<String>) -> Boolean): List<String> {
        var latest = emptyList<String>()
        try {
            session.waits.until(description, timeout) { latest = read(); condition(latest) }
        } catch (failure: AssertionError) {
            throw AssertionError("Timed out waiting for $description; latest=$latest", failure)
        }
        return latest
    }
}

/** 通用 Swing HTML 组件，仅通过公开的 JEditorPane/Document 读取显示内容。 */
class HtmlPaneUiComponent(data: ComponentData) : UiComponent(data) {
    private val pane get() = driver.cast(component, RemoteHtmlPane::class)
    fun isHtml(): Boolean = driver.withContext(OnDispatcher.EDT) { pane.getContentType() == "text/html" }
    fun content(): IdeDocumentationPopupContent = driver.withContext(OnDispatcher.EDT) {
        val document = pane.getDocument()
        IdeDocumentationPopupContent(document.getText(0, document.getLength()), pane.getText())
    }
}

@Remote("javax.swing.JEditorPane")
internal interface RemoteHtmlPane {
    fun getContentType(): String
    fun getText(): String
    fun getDocument(): RemoteSwingDocument
}
@Remote("javax.swing.text.Document")
internal interface RemoteSwingDocument {
    fun getLength(): Int
    fun getText(offset: Int, length: Int): String
}
