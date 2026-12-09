package org.cangnova.cangjie.test.ui

import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.JEditorUiComponent
import com.intellij.driver.sdk.ui.components.common.ideFrame
import java.awt.Point
import java.awt.event.KeyEvent
import java.time.Duration

/** 当前编辑器的公开状态，用于文件、光标和选区断言。 */
data class IdeEditorState(val filePath: String, val caretOffset: Int, val selectionStart: Int, val selectionEnd: Int, val documentLength: Int)

/** 可见文档渲染控件的文本与 HTML。 */
data class IdeDocumentationPopupContent(val text: String, val html: String)

/** 宏发布及高亮刷新屏障的只读状态。 */
data class IdeMacroSemanticAnalysisState(val snapshotPublished: Boolean, val refreshCompleted: Boolean, val refreshFailed: Boolean, val codeAnalysisRunning: Boolean)

/** 通过 Driver 原生编辑器组件操作实际激活项目。多编辑器场景可显式指定 XPath。 */
class IdeEditor internal constructor(private val session: IdeTestSession) {
    fun openFile(path: String, displayPath: List<String>? = null) = session.ui.projectView.openFile(path, displayPath)

    internal fun component(xpath: String? = null): JEditorUiComponent {
        if (xpath != null) return session.ui.pageObject(xpath, JEditorUiComponent::class.java)
        val editors = session.ui.robot.ideFrame().xx(
            "//div[@class='EditorTabs']//div[@class='EditorComponentImpl']",
            JEditorUiComponent::class.java,
        ).list().filter { it.component.isShowing() }
        return editors.singleOrNull() ?: editors.singleOrNull { it.isFocusOwner() }
            ?: error("Cannot identify one active code editor; specify an XPath for split editors")
    }

    fun state(): IdeEditorState = checkNotNull(stateOrNull()) { "No selected IDE text editor exists" }

    /** 项目尚未打开文本编辑器时返回 null，供 UI 状态等待使用。 */
    fun stateOrNull(): IdeEditorState? = session.withRemoteContext {
        val values = session.driver.service(RemoteUiTestHookService::class).selectedEditorState() ?: return@withRemoteContext null
        check(values.size == 5)
        IdeEditorState(values[0], values[1].toInt(), values[2].toInt(), values[3].toInt(), values[4].toInt())
    }

    fun text(): String = session.withRemoteContext { component().text }
    fun text(xpath: String): String = session.withRemoteContext { component(xpath).text }
    fun setText(text: String): Unit = session.withRemoteContext { component().text = text }
    fun setText(text: String, xpath: String): Unit = session.withRemoteContext { component(xpath).text = text }
    fun selectedText(): String? = session.withRemoteContext { component().getSelection() }
    fun selectedText(xpath: String): String? = session.withRemoteContext { component(xpath).getSelection() }
    fun moveCaretToOffset(offset: Int) = moveCaret(component(), offset)
    fun moveCaretToOffset(offset: Int, xpath: String) = moveCaret(component(xpath), offset)
    private fun moveCaret(editor: JEditorUiComponent, offset: Int): Unit = session.withRemoteContext {
        require(offset in 0..editor.text.length)
        editor.moveCaretToOffset(offset)
        editor.scrollToCaret()
    }

    fun typeText(text: String) { focus(); session.keyboard.typeText(text) }
    fun assertText(expected: String) { checkText(component(), expected) }
    fun assertText(expected: String, xpath: String): JEditorUiComponent = component(xpath).also { checkText(it, expected) }
    private fun checkText(editor: JEditorUiComponent, expected: String) {
        val actual = editor.text
        if (actual != expected) throw AssertionError("Editor text differs. Expected <$expected>, actual <$actual>")
    }

    fun assertFocused() { if (!component().isFocusOwner()) throw AssertionError("The code editor has no input focus") }
    fun assertFocused(xpath: String): JEditorUiComponent = component(xpath).also {
        if (!it.isFocusOwner()) throw AssertionError("Editor is not focused: $xpath")
    }
    fun isWindowActive(): Boolean = session.ui.robot.ideFrame().isFocused()

    /** 由 Driver 激活窗口并点击编辑器；光标随后可通过原生编辑器 API 设置。 */
    fun focus(timeout: Duration = Duration.ofSeconds(5)): Unit = session.withRemoteContext {
        session.requireDriverRootBinding()
        val editor = component()
        val caretOffset = editor.interact { getCaretModel().getOffset() }
        DriverPlatformFocusAdapter.activate(session, editor)
        editor.moveCaretToOffset(caretOffset)
        session.waits.until("editor input focus", timeout) { editor.isFocusOwner() }
    }

    /** 离开当前字符后移回字符中心，以真实鼠标输入重新触发 hover。 */
    fun hoverAtCaret(): Point = session.withRemoteContext {
        focus()
        val editor = component()
        editor.scrollToCaret()
        movePointerAwayFromEditor()
        session.mouse.wait(50)
        // 平台在索引期间可能舍弃文档 hover，本次真实鼠标输入应发生在项目就绪之后。
        session.project.waitForSmartMode()
        val point = editor.interact {
            offsetToXY(getCaretModel().getOffset()).apply { translate(1, getLineHeight() / 2) }
        }
        editor.moveMouse(point)
        session.keyboard.waitForIdle()
        editor.getLocationOnScreen().apply { translate(point.x, point.y) }
    }
    fun hoverAtOffset(offset: Int): Point {
        focus()
        moveCaretToOffset(offset)
        return hoverAtCaret()
    }
    fun movePointerAwayFromEditor() {
        session.ui.robot.ideFrame().moveMouse(Point(4, 4))
        session.keyboard.waitForIdle()
    }

    fun invokeAction(actionId: String, timeout: Duration = Duration.ofSeconds(10)) {
        require(!timeout.isNegative && !timeout.isZero)
        session.actions.invoke(actionId, component())
    }

    fun documentationPopup(): UiComponent? = session.windows.documentationPanes().firstOrNull()
    fun documentationPopupContents(): List<IdeDocumentationPopupContent> = session.withRemoteContext {
        session.windows.documentationPanes().map { it.content() }
    }
    fun documentationPopupContent(): IdeDocumentationPopupContent? = documentationPopupContents().firstOrNull()
    fun waitForDocumentationPopup(timeout: Duration = Duration.ofSeconds(10)): UiComponent {
        var popup: UiComponent? = null
        session.waits.until("documentation popup", timeout) { popup = documentationPopup(); popup != null }
        return checkNotNull(popup)
    }
    fun waitForDocumentationPopupHidden(timeout: Duration = Duration.ofSeconds(10)) =
        session.waits.until("documentation popup closes", timeout) { documentationPopup() == null }
    fun assertNoDocumentationPopup() {
        if (documentationPopup() != null) throw AssertionError("A documentation popup is still visible")
    }
    fun waitForDocumentationPopupContent(
        timeout: Duration = Duration.ofSeconds(10),
        condition: (IdeDocumentationPopupContent) -> Boolean = { true },
    ): IdeDocumentationPopupContent {
        var latest = emptyList<IdeDocumentationPopupContent>()
        var result: IdeDocumentationPopupContent? = null
        session.waits.untilResponsive("documentation content; latest=$latest", timeout, Duration.ofMillis(50)) {
            latest = documentationPopupContents()
            result = latest.firstOrNull { (it.text.isNotBlank() || it.html.isNotBlank()) && condition(it) }
            result != null
        }
        return checkNotNull(result)
    }
    fun isCodeAnalysisRunning(): Boolean = session.driver.service(RemoteUiTestHookService::class).isCodeAnalysisRunning()
    fun macroSemanticAnalysisState(): IdeMacroSemanticAnalysisState {
        val values = session.driver.service(RemoteUiTestHookService::class).macroSemanticAnalysisState()
        check(values.size == 4)
        return IdeMacroSemanticAnalysisState(values[0].toBooleanStrict(), values[1].toBooleanStrict(), values[2].toBooleanStrict(), values[3].toBooleanStrict())
    }
    fun setQuickDocumentationOnMouseOver(enabled: Boolean): Boolean {
        val remote = session.driver.service(RemoteUiTestHookService::class)
        val original = remote.isQuickDocumentationOnMouseOverEnabled()
        val pid = checkNotNull(session.diagnosticLaunch).starterPid
        session.onMethodClose("quick documentation setting-$pid") {
            if (session.diagnosticLaunch?.starterPid == pid) remote.setQuickDocumentationOnMouseOver(original)
        }
        return remote.setQuickDocumentationOnMouseOver(enabled)
    }
    fun isQuickDocumentationOnMouseOverEnabled(): Boolean = session.driver.service(RemoteUiTestHookService::class).isQuickDocumentationOnMouseOverEnabled()
    fun copyAllText(): String {
        session.keyboard.press(session.keyboard.shortcutModifierKeyCode, KeyEvent.VK_A)
        session.keyboard.press(session.keyboard.shortcutModifierKeyCode, KeyEvent.VK_C)
        return session.keyboard.readClipboardText()
    }
    fun replaceAllText(text: String) = setText(text)
}
