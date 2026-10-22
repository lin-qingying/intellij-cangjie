package org.cangnova.cangjie.test.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** 在真实 IDEA 中验证宏展开浏览窗口展示编译器返回的展开代码。 */
@IdeUiTest(
    startupTimeoutSeconds = 300,
    projectPathEnvironmentVariable = "CANGJIE_MACRO_IDE_SMOKE_PROJECT",
)
class CangJieMacroExpansionBrowserUiTest {
    @Test
    fun showMacroExpansionOpensBrowserWithExpandedSource(session: IdeTestSession) {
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
            "Set CANGJIE_MACRO_IDE_SMOKE_PROJECT and CANGJIE_HOME for the real macro expansion UI test",
        )

        session.waits.projectOpened(Duration.ofMinutes(2))
        val registeredHookIds = session.hooks.registeredIds()
        assertTrue("configure-cangjie-sdk" in registeredHookIds, "The isolated UI test plugin must register the SDK hook")
        assertTrue("open-project-file" in registeredHookIds, "The isolated UI test plugin must register the file hook")

        val sdkId = session.hooks.invoke("configure-cangjie-sdk", requireNotNull(sdkHome).toString())
        assertTrue(sdkId.isNotBlank(), "The real IDE must register and assign the configured CangJie SDK")
        val previousHoverSetting = session.editor.isQuickDocumentationOnMouseOverEnabled()

        try {
            session.editor.setQuickDocumentationOnMouseOver(false)
            val mainFile = requireNotNull(projectRoot).resolve("src/main.cj")
            val openedFile = session.hooks.invoke("open-project-file", mainFile.toString())
            assertTrue(openedFile.endsWith("/src/main.cj"), "IDE opened unexpected file: $openedFile")
            session.waits.until("macro fixture source opens in the real IDE", Duration.ofSeconds(30)) {
                runCatching { session.editor.text().contains("generatedApiValue()") }.getOrDefault(false)
            }

            val source = session.editor.text()
            val macroCall = "@MakeInt64()"
            val macroOffset = source.indexOf(macroCall)
            assertTrue(macroOffset >= 0, "The real macro fixture must contain $macroCall")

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
            session.editor.moveCaretToOffset(macroOffset + 2)
            session.editor.focus()
            session.editor.invokeAction("CangJie.ShowMacroExpansion")

            val panelContents = session.windows.waitForComponentContents(
                componentClassName = MACRO_EXPANSION_PANEL_CLASS,
                timeout = Duration.ofMinutes(2),
            ) { contents ->
                contents.any { content ->
                    "@MakeInt64" in content && EXPANSION_VALUE.containsMatchIn(content)
                }
            }
            assertTrue(
                panelContents.any { content ->
                    "@MakeInt64" in content && EXPANSION_VALUE.containsMatchIn(content)
                },
                "The visible macro expansion browser must show @MakeInt64 expanding to 42: $panelContents",
            )

            session.keyboard.press(KeyEvent.VK_ESCAPE)
            session.waits.until("macro expansion browser closes after Escape", Duration.ofSeconds(15)) {
                session.windows.visibleComponentContents(MACRO_EXPANSION_PANEL_CLASS).isEmpty()
            }
        } finally {
            runCatching { session.keyboard.press(KeyEvent.VK_ESCAPE) }
            session.editor.setQuickDocumentationOnMouseOver(previousHoverSetting)
        }
    }

    private companion object {
        const val MACRO_EXPANSION_PANEL_CLASS = "org.cangnova.cangjie.macro.ui.MacroExpansionPanel"
        val EXPANSION_VALUE = Regex("\\b42\\b")
    }
}
