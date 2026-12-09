package org.cangnova.cangjie.test.ui

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.awt.event.KeyEvent
import java.time.Duration

/** hover 以可见文档正文为判据，不依赖后端 MouseEvent 追踪回执。 */
@IdeUiTest(projectPath = "product/idea-plugin/src/integrationTest/testData/ide-ui-framework-smoke")
class IdeHoverEventDeliveryUiTest {
    @Test
    fun enabledQuickDocRearmsSameCaretTwice(session: IdeTestSession) {
        session.editor.openFile("FrameworkDocumentationSmoke.java", listOf("FrameworkDocumentationSmoke"))
        session.hooks.prepare("prepare-java-documentation-environment", "")
        session.editor.setQuickDocumentationOnMouseOver(true)
        val offset = session.editor.text().lastIndexOf("generatedApiValue()") + 4
        session.editor.moveCaretToOffset(offset)
        repeat(2) {
            session.editor.hoverAtCaret()
            val content = session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(20)) {
                "${it.text}\n${it.html}".contains("generatedApiValue documentation marker.")
            }
            assertFalse("${content.text}\n${content.html}".contains("No documentation found."))
            assertEquals(offset, session.editor.state().caretOffset)
            session.keyboard.press(KeyEvent.VK_ESCAPE)
            session.editor.waitForDocumentationPopupHidden()
            session.editor.movePointerAwayFromEditor()
        }
    }
}
