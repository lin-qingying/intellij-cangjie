package org.cangnova.cangjie.test.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Duration

/** 验证 UI 测试框架的 IDEA 生命周期、Driver、编辑器、鼠标和 Action API。 */
@IdeUiTest(projectPath = "product/idea-plugin/src/integrationTest/testData/ide-ui-framework-smoke")
class IdeUiFrameworkSmokeTest {
    @Test
    fun frameworkLifecycleAndUiApis(session: IdeTestSession) {
        assertTrue(session.health.connected, "Starter must return a connected IntelliJ Driver")
        assertTrue(session.health.productVersion.contains(session.ideVersion), session.health.toString())
        assertTrue(session.hooks.registeredIds().all(String::isNotBlank))
        val sandbox = session.sandboxes.single()
        assertTrue(Files.isDirectory(sandbox.configDirectory), "The session must have an isolated IDEA config directory")
        assertTrue(Files.isDirectory(sandbox.systemDirectory), "The session must have an isolated IDEA system directory")
        assertTrue(Files.isDirectory(sandbox.pluginsDirectory), "The session must have an isolated plugin directory")

        val originalQuickDocumentationSetting = session.editor.isQuickDocumentationOnMouseOverEnabled()
        try {
            assertTrue(session.editor.setQuickDocumentationOnMouseOver(true))
            assertTrue(session.editor.isQuickDocumentationOnMouseOverEnabled())
            assertFalse(session.editor.setQuickDocumentationOnMouseOver(false))
            assertFalse(session.editor.isQuickDocumentationOnMouseOverEnabled())
        } finally {
            assertEquals(
                originalQuickDocumentationSetting,
                session.editor.setQuickDocumentationOnMouseOver(originalQuickDocumentationSetting),
            )
        }

        val fixture = session.project.createFixture("framework-lifecycle")
        val fixtureFile = fixture.writeFile("src/Fixture.java", "class Fixture {}\n")
        assertTrue(Files.isRegularFile(fixtureFile))

        session.editor.openFile("FrameworkDocumentationSmoke.java")
        session.waits.until("framework smoke editor opens", Duration.ofSeconds(20)) {
            runCatching { session.editor.text().contains("generatedApiValue()") }.getOrDefault(false)
        }
        val source = session.editor.text()

        listOf("generatedApiValue", "generatedCount").forEach { functionName ->
            val callStart = source.indexOf("$functionName()")
            assertTrue(callStart >= 0, "The framework fixture must contain $functionName()")
            val caretOffset = callStart + functionName.length / 2
            session.editor.moveCaretToOffset(caretOffset)

            val editorState = session.editor.state()
            assertTrue(editorState.filePath.endsWith("FrameworkDocumentationSmoke.java"), editorState.toString())
            assertEquals(caretOffset, editorState.caretOffset, editorState.toString())
            session.editor.focus()
            session.editor.assertFocused()

            val pointer = session.editor.hoverAtCaret()
            assertEquals(editorState.filePath, pointer.filePath, pointer.toString())
            assertTrue(
                session.mouse.isSystemPointerOverSelectedEditor(),
                "The system pointer must lie inside editor.contentComponent after hover: $pointer",
            )
            assertTrue(
                pointer.elementStartOffset != null && pointer.elementEndOffset != null &&
                    editorState.caretOffset in pointer.elementStartOffset until pointer.elementEndOffset,
                "Mouse hover must hit the caret's PSI leaf: $pointer; editor=$editorState",
            )
            session.editor.movePointerAwayFromEditor()
            assertFalse(
                session.mouse.isSystemPointerOverSelectedEditor(),
                "The system pointer must be outside editor.contentComponent after moving it to the IDE title bar",
            )
        }

        val functionName = "generatedApiValue"
        val callStart = source.indexOf("$functionName()")
        session.editor.moveCaretToOffset(callStart + functionName.length / 2)
        session.editor.focus()
        session.editor.invokeAction("QuickJavaDoc")
        val content = session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(20)) {
            "${it.text}\n${it.html}".contains(functionName)
        }
        assertTrue(
            "${content.text}\n${content.html}".contains(functionName),
            "QuickJavaDoc action popup must contain $functionName; content=$content",
        )

        val screenshot = session.diagnostics.screenshot("framework-smoke.png")
        assertTrue(Files.size(screenshot) > 0, "The framework must save a desktop screenshot")
        val ideLogs = session.diagnostics.collectIdeLogs()
        assertTrue(ideLogs.isNotEmpty(), "The framework must collect the running IDE log")
        val hierarchy = session.diagnostics.captureUiHierarchy("framework-smoke-hierarchy")
        assertTrue(Files.size(hierarchy) > 0, "The framework must save the Driver UI hierarchy")

        val fixtureRoot = fixture.root
        session.close()
        assertFalse(Files.exists(sandbox.root), "Closing the session must remove its Starter sandbox")
        assertFalse(Files.exists(fixtureRoot), "Closing the session must remove owned project fixtures")
        assertThrows(IllegalStateException::class.java) { session.driver }
    }
}
