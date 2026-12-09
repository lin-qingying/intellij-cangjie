package org.cangnova.cangjie.test.ui

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.awt.event.KeyEvent
import java.nio.file.Path
import java.time.Duration

/** 直接验证真实宏生成声明的 hover 和 Action 文档正文。 */
@IdeUiTest(startupTimeoutSeconds = 300, projectPathEnvironmentVariable = "CANGJIE_MACRO_IDE_SMOKE_PROJECT")
@EnabledIfEnvironmentVariable(named = "CANGJIE_HOME", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CANGJIE_MACRO_IDE_SMOKE_PROJECT", matches = ".+")
class CangJieMacroQuickDocumentationUiTest {
    @Test
    fun quickDocumentationShowsMacroGeneratedFunctions(session: IdeTestSession) {
        val sdk = System.getenv("CANGJIE_HOME")
        assumeTrue(!sdk.isNullOrBlank() && !System.getenv("CANGJIE_MACRO_IDE_SMOKE_PROJECT").isNullOrBlank(),
            "Macro execution requires an installed compiler SDK and macro project")
        session.hooks.prepare("configure-cangjie-sdk", Path.of(checkNotNull(sdk)).toString())
        session.editor.openFile("src/main.cj")
        session.waits.until("macro publication and refresh", Duration.ofMinutes(2)) {
            val status = session.editor.macroSemanticAnalysisState()
            status.snapshotPublished && status.refreshCompleted && !status.refreshFailed && !status.codeAnalysisRunning
        }
        session.editor.setQuickDocumentationOnMouseOver(true)
        session.hooks.prepare("observe-quick-documentation-action", "arm", cleanupPayload = "disarm")
        val source = session.editor.text()
        for ((name, expected) in listOf("generatedApiValue" to listOf("generatedApiValue", "Int64"),
            "generatedCount" to listOf("generatedCount", "Int64", "ContextMacroProbe"))) {
            val start = source.lastIndexOf("$name()")
            assertTrue(start >= 0)
            session.editor.moveCaretToOffset(start + name.length / 2)
            session.editor.hoverAtCaret()
            assertDocumentation(session, expected, "$name-hover")
            session.keyboard.press(KeyEvent.VK_ESCAPE)
            session.editor.waitForDocumentationPopupHidden()
            session.editor.movePointerAwayFromEditor()
            session.editor.focus()
            session.editor.invokeAction("QuickJavaDoc")
            assertDocumentation(session, expected, "$name-action")
            session.keyboard.press(KeyEvent.VK_ESCAPE)
            session.editor.waitForDocumentationPopupHidden()
        }
    }
    private fun assertDocumentation(session: IdeTestSession, expected: List<String>, evidenceName: String) {
        try {
            val content = session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(20)) {
                val actual = "${it.text}\n${it.html}"
                expected.all(actual::contains)
            }
            assertFalse("${content.text}\n${content.html}".contains("No documentation found."))
        } catch (failure: AssertionError) {
            session.diagnostics.captureDocumentationFailure(evidenceName, failure)
            throw failure
        }
        session.diagnostics.captureUiHierarchy(evidenceName)
    }
}
