package org.cangnova.cangjie.test.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** 在真实 IDEA 中验证宏生成声明的 hover 与 QuickJavaDoc。 */
@IdeUiTest(
    startupTimeoutSeconds = 300,
    projectPathEnvironmentVariable = "CANGJIE_MACRO_IDE_SMOKE_PROJECT",
)
class CangJieMacroQuickDocumentationUiTest {
    @Test
    fun quickDocumentationShowsMacroGeneratedFunctions(session: IdeTestSession) {
        val projectRoot = System.getenv("CANGJIE_MACRO_IDE_SMOKE_PROJECT")?.let(Path::of)
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        val compilerName = if (System.getProperty("os.name").startsWith("Windows")) "cjc.exe" else "cjc"
        val macroServerName = if (System.getProperty("os.name").startsWith("Windows")) {
            "LSPMacroServer.exe"
        } else {
            "LSPMacroServer"
        }
        assumeTrue(
            projectRoot != null && sdkHome != null &&
                Files.isRegularFile(projectRoot.resolve("src/main.cj")) &&
                Files.isRegularFile(projectRoot.resolve("src/macros/ide_smoke_macros.cj")) &&
                Files.isRegularFile(sdkHome.resolve("bin").resolve(compilerName)) &&
                Files.isRegularFile(sdkHome.resolve("tools/bin").resolve(macroServerName)),
            "Set CANGJIE_MACRO_IDE_SMOKE_PROJECT and CANGJIE_HOME for the real macro Quick Documentation test",
        )

        session.waits.projectOpened(Duration.ofMinutes(2))
        val registeredHookIds = session.hooks.registeredIds()
        assertTrue("configure-cangjie-sdk" in registeredHookIds, "The isolated UI test plugin must register the SDK hook")
        assertTrue("open-project-file" in registeredHookIds, "The isolated UI test plugin must register the file hook")

        val sdkId = session.hooks.invoke("configure-cangjie-sdk", requireNotNull(sdkHome).toString())
        assertTrue(sdkId.isNotBlank(), "The real IDE must register and assign the configured CangJie SDK")
        val previousHoverSetting = session.editor.isQuickDocumentationOnMouseOverEnabled()

        try {
            assertTrue(!session.editor.setQuickDocumentationOnMouseOver(false))
            val mainFile = requireNotNull(projectRoot).resolve("src/main.cj")
            val openedFile = session.hooks.invoke("open-project-file", mainFile.toString())
            assertTrue(openedFile.endsWith("/src/main.cj"), "IDE opened unexpected file: $openedFile")
            session.waits.until("macro fixture source opens in the real IDE", Duration.ofSeconds(30)) {
                runCatching { session.editor.text().contains("generatedApiValue()") }.getOrDefault(false)
            }
            var consecutiveIdleChecks = 0
            session.waits.untilResponsive(
                "macro semantic snapshot publication and refresh analysis",
                Duration.ofMinutes(2),
                Duration.ofMillis(250),
            ) {
                val state = session.editor.macroSemanticAnalysisState()
                consecutiveIdleChecks = if (state.codeAnalysisRunning) 0 else consecutiveIdleChecks + 1
                state.snapshotPublished && state.refreshCompleted && !state.refreshFailed && consecutiveIdleChecks >= 8
            }
            session.editor.movePointerAwayFromEditor()
            runCatching { session.keyboard.press(KeyEvent.VK_ESCAPE) }
            runCatching { session.editor.waitForDocumentationPopupHidden(Duration.ofSeconds(10)) }
            assertTrue(session.editor.setQuickDocumentationOnMouseOver(true))
            assertTrue(session.editor.isQuickDocumentationOnMouseOverEnabled())

            val source = session.editor.text()
            val failures = mutableListOf<String>()
            verifyMacroDocumentation(
                session = session,
                source = source,
                functionName = "generatedApiValue",
                expectedText = listOf("generatedApiValue", "Int64"),
                failures = failures,
            )
            verifyMacroDocumentation(
                session = session,
                source = source,
                functionName = "generatedCount",
                expectedText = listOf("generatedCount", "Int64", "ContextMacroProbe"),
                failures = failures,
            )
            assertTrue(failures.isEmpty(), failures.joinToString(separator = "\n"))
        } finally {
            session.editor.movePointerAwayFromEditor()
            runCatching { session.keyboard.press(KeyEvent.VK_ESCAPE) }
            runCatching { session.editor.waitForDocumentationPopupHidden(Duration.ofSeconds(10)) }
            session.editor.setQuickDocumentationOnMouseOver(previousHoverSetting)
        }
    }

    private fun verifyMacroDocumentation(
        session: IdeTestSession,
        source: String,
        functionName: String,
        expectedText: List<String>,
        failures: MutableList<String>,
    ) {
        val callText = "$functionName()"
        val callStart = source.lastIndexOf(callText)
        assertTrue(callStart >= 0, "The macro fixture must contain $callText")
        val caretOffset = callStart + functionName.length / 2
        session.editor.moveCaretToOffset(caretOffset)
        session.editor.focus()
        session.editor.movePointerAwayFromEditor()

        var latestSemanticDiagnostics: List<String> = emptyList()
        try {
            session.waits.until(
                "$functionName macro-generated documentation target becomes available",
                Duration.ofMinutes(2),
            ) {
                latestSemanticDiagnostics = session.editor.documentationDiagnosticsAtCaret()
                val diagnostics = latestSemanticDiagnostics.joinToString("\n")
                expectedText.all(diagnostics::contains)
            }
        } catch (failure: AssertionError) {
            throw AssertionError(
                "Analysis API did not expose the expected documentation target for $functionName: " +
                    latestSemanticDiagnostics.joinToString(" | "),
                failure,
            )
        }

        var consecutiveIdleChecks = 0
        session.waits.untilResponsive(
            "$functionName code analysis to settle after macro target resolution",
            Duration.ofSeconds(30),
            Duration.ofMillis(250),
        ) {
            consecutiveIdleChecks = if (session.editor.isCodeAnalysisRunning()) 0 else consecutiveIdleChecks + 1
            consecutiveIdleChecks >= 8
        }

        session.editor.movePointerAwayFromEditor()
        session.keyboard.press(KeyEvent.VK_ESCAPE)
        runCatching { session.editor.waitForDocumentationPopupHidden(Duration.ofSeconds(10)) }

        val pointer = runCatching { session.editor.hoverAtCaret() }
            .onFailure { failures += "$functionName hover pointer failed: ${it.message}" }
            .getOrNull()
        if (pointer != null &&
            (pointer.elementText != functionName ||
                pointer.elementStartOffset == null || pointer.elementEndOffset == null ||
                caretOffset !in pointer.elementStartOffset until pointer.elementEndOffset)
        ) {
            failures += "The real system pointer must hit the $functionName PSI leaf at caret=$caretOffset; pointer=$pointer"
        }

        if (pointer != null) {
            val hoverContent = runCatching {
                session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(15)) { content ->
                    val actual = "${content.text}\n${content.html}"
                    expectedText.all(actual::contains)
                }
            }.onFailure { failures += "$functionName Quick Documentation hover did not show readable content: ${it.message}" }
                .getOrNull()
            val windowActiveAfterHoverWait = runCatching { session.editor.isWindowActive() }
                .onFailure { failures += "$functionName IDE window state could not be read after hover: ${it.message}" }
                .getOrNull()
            if (windowActiveAfterHoverWait == false) {
                failures += "$functionName IDE window lost foreground activation while waiting for hover documentation"
            }
            if (hoverContent == null) {
                failures += "$functionName pointer after hover: $pointer"
                val macroReadiness = runCatching { session.editor.macroSemanticAnalysisState() }
                    .fold(
                        onSuccess = { it.toString() },
                        onFailure = { "<${it.javaClass.name}: ${it.message}>" },
                    )
                failures += "$functionName macro semantic readiness when hover documentation was missing: $macroReadiness"
                val documentationDiagnostics = runCatching { session.editor.documentationDiagnosticsAtCaret() }
                    .fold(
                        onSuccess = { it.joinToString(" | ") },
                        onFailure = { "<${it.javaClass.name}: ${it.message}>" },
                    )
                failures += "$functionName documentation target diagnostics after hover: $documentationDiagnostics"

                val shortcutHover = session.keyboard.withKeysDown(session.keyboard.shortcutModifierKeyCode) {
                    runCatching {
                        session.editor.movePointerAwayFromEditor()
                        session.editor.hoverAtCaret()
                        session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(15)) { content ->
                            val actual = "${content.text}\n${content.html}"
                            expectedText.all(actual::contains)
                        }
                    }
                }
                failures += "$functionName platform shortcut hover diagnostic: ${shortcutHover.fold(
                    onSuccess = { "popup content found: ${it.text}" },
                    onFailure = { "${it.javaClass.name}: ${it.message}" },
                )}"
            }
            runCatching { session.diagnostics.captureUiHierarchy("hover-$functionName") }
                .onFailure { failures += "$functionName hover UI hierarchy could not be captured: ${it.message}" }
            hoverContent?.let {
                recordMissingExpectedText(
                    failures = failures,
                    source = "Quick Documentation hover",
                    functionName = functionName,
                    expectedText = expectedText,
                    actual = "${it.text}\n${it.html}",
                )
            }
        }

        runCatching {
            session.editor.movePointerAwayFromEditor()
            session.keyboard.press(KeyEvent.VK_ESCAPE)
            session.editor.waitForDocumentationPopupHidden()
            session.editor.focus()
            session.editor.invokeAction("QuickJavaDoc")
        }.onFailure { failures += "$functionName QuickJavaDoc action could not run: ${it.message}" }

        val actionContent = runCatching {
            session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(15)) { content ->
                val actual = "${content.text}\n${content.html}"
                expectedText.all(actual::contains)
            }
        }.onFailure { failures += "$functionName QuickJavaDoc action did not show readable content: ${it.message}" }
            .getOrNull()
        actionContent?.let {
            recordMissingExpectedText(
                failures = failures,
                source = "QuickJavaDoc action",
                functionName = functionName,
                expectedText = expectedText,
                actual = "${it.text}\n${it.html}",
            )
        }

        runCatching {
            session.editor.movePointerAwayFromEditor()
            session.keyboard.press(KeyEvent.VK_ESCAPE)
            session.editor.waitForDocumentationPopupHidden()
        }
    }

    private fun recordMissingExpectedText(
        failures: MutableList<String>,
        source: String,
        functionName: String,
        expectedText: List<String>,
        actual: String,
    ) {
        val missing = expectedText.filterNot(actual::contains)
        if (missing.isNotEmpty()) failures += "$source for $functionName is missing $missing; actual=$actual"
    }
}
