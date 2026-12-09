package org.cangnova.cangjie.test.ui

import com.intellij.ide.starter.driver.engine.DriverWithContextError
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation
import java.nio.file.Files
import java.nio.file.Path

/** 在真实仓颉工程中验证 Driver 编辑器、生命周期与 PER_CLASS 方法隔离。 */
@IdeUiTest(reuse = IdeSessionReuse.PER_CLASS)
@TestMethodOrder(OrderAnnotation::class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IdeUiFrameworkSmokeTest {
    private var previousFixture: Path? = null
    private var previousHoverSetting: Boolean? = null

    @Test
    @Order(1)
    fun frameworkLifecycleAndUiApis(session: IdeTestSession) {
        assertTrue(session.health.connected)
        val fixture = session.project.createCangJieFixture("ui_test")
        previousFixture = fixture.root
        fixture.open(installedSdkHome = null)
        session.editor.openFile("src/main.cj")
        session.editor.focus()
        val text = session.editor.text()
        assertTrue(text.contains("uiValue"))
        session.editor.setText(text + "\n// Driver editor update\n")
        assertTrue(session.editor.text().contains("Driver editor update"))
        session.editor.moveCaretToOffset(8)
        assertEquals(8, session.editor.state().caretOffset)
        session.editor.assertFocused()
        val original = session.editor.isQuickDocumentationOnMouseOverEnabled()
        previousHoverSetting = original
        assertEquals(!original, session.editor.setQuickDocumentationOnMouseOver(!original))
        assertTrue(Files.size(session.diagnostics.captureUiHierarchy("framework")) > 0)
        assertTrue(session.diagnostics.collectIdeLogs().isNotEmpty())
        session.editor.setText(text)

        if (!IdeTestDiagnostics.screenshotsEnabled) {
            // 制造一次受控的 Driver 错误，验证 Starter 保留原异常且不触发远端截图。
            val injectedFailure = IllegalStateException("Controlled Driver failure")
            val failure = assertThrows(DriverWithContextError::class.java) {
                session.withRemoteContext { throw injectedFailure }
            }
            assertSame(injectedFailure, failure.cause)
            assertFalse(failure.message.orEmpty().contains("Screenshot:"))
            val logs = checkNotNull(session.requireDriverRootBinding().sandbox.diagnosticLogDirectory)
            val captures = logs.resolve("screenshots")
            if (Files.isDirectory(captures)) {
                Files.list(captures).use { assertEquals(0L, it.count()) }
            }
            assertTrue(Files.size(session.diagnostics.captureUiHierarchy("controlled-driver-failure")) > 0)
        }
    }

    @Test
    @IdeUiTest
    @Order(2)
    fun reusedSessionStartsWithCleanMethodScope(session: IdeTestSession) {
        assertTrue(session.health.connected)
        assertFalse(Files.exists(checkNotNull(previousFixture)))
        assertEquals(previousHoverSetting, session.editor.isQuickDocumentationOnMouseOverEnabled())
        val fixture = session.project.createCangJieFixture("ui_second")
        fixture.open(installedSdkHome = null)
        session.editor.openFile("src/main.cj")
        assertTrue(session.editor.text().contains("package ui_second"))
        session.editor.assertNoDocumentationPopup()
    }
}
