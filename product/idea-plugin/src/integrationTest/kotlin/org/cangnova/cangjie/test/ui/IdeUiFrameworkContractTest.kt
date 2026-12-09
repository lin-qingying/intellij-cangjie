package org.cangnova.cangjie.test.ui

import com.intellij.ide.starter.utils.takeScreenshot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** 不启动 IDE 的框架契约回归：配置继承与启动失败后的本地诊断。 */
class IdeUiFrameworkContractTest {
    @TempDir lateinit var artifacts: Path

    @Test
    fun disabledScreenshotPolicyReachesStarterAndDriver() {
        assumeFalse(IdeTestDiagnostics.screenshotsEnabled)
        // 先验证覆盖层来自 testIdeUi 的 classpath，再走进程超时实际调用的 Starter 入口。
        IdeTestDiagnostics.requireStarterScreenshotPolicy()
        takeScreenshot(artifacts)
        Files.list(artifacts).use { files -> assertEquals(0L, files.count()) }
    }

    @Test
    fun defaultMethodAnnotationPreservesClassReuseAndStartupProject() {
        val result = mergeIdeUiTestConfiguration(
            IdeUiTest(reuse = IdeSessionReuse.PER_CLASS, startupTimeoutSeconds = 300, projectPath = "fixture"),
            IdeUiTest(),
        )
        assertEquals(IdeSessionReuse.PER_CLASS, result.reuse)
        assertEquals(300L, result.startupTimeoutSeconds)
        assertEquals("fixture", result.projectPath)
    }

    @Test
    fun explicitPerTestMethodOverridesClassReuse() {
        val result = mergeIdeUiTestConfiguration(IdeUiTest(reuse = IdeSessionReuse.PER_CLASS), IdeUiTest(reuse = IdeSessionReuse.PER_TEST))
        assertEquals(IdeSessionReuse.PER_TEST, result.reuse)
        assertEquals(IdeSessionReuse.PER_TEST, mergeIdeUiTestConfiguration(null, null).reuse)
    }

    @Test
    fun disconnectedFailureCollectionDoesNotAttemptRemoteSampling() {
        val session = IdeTestSession("startup failure", "261", artifacts, 1, { error("Unexpected IDE launch") }, mutableListOf())
        val failure = IllegalStateException("Original startup failure")
        val manifest = session.diagnostics.captureFailure(failure)
        val text = Files.readString(manifest)
        assertTrue(text.contains("Original startup failure"))
        assertFalse(text.contains("No connected Driver"), text)
        assertFalse(text.contains("Collection: UI hierarchy"), text)
        assertFalse(text.contains("Collection: driver process/desktop"), text)
        session.close()
    }

    @Test
    fun diagnosticErrorNamesRemainShortForLongOperationNames() {
        val session = IdeTestSession("paths", "261", artifacts, 1, { error("Unexpected IDE launch") }, mutableListOf())
        val operation = "org.cangnova.cangjie.test.ui.".repeat(20)
        session.diagnostics.recordProblem(operation, IllegalStateException("diagnostic error"))
        Files.list(artifacts).use { files ->
            val error = files.toList().single()
            assertTrue(error.fileName.toString().length < 32)
            assertTrue(Files.readString(error).contains(operation))
        }
        session.close()
    }
}
