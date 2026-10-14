package org.cangnova.cangjie.macro.service

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.macro.engine.EngineProtocol
import org.cangnova.cangjie.macro.engine.ExpansionGranularity
import org.cangnova.cangjie.macro.engine.MacroExpansionEngine
import org.cangnova.cangjie.result.CjResult
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class MacroExpansionProviderCapabilitySelectionTest {
    @Test
    fun recursiveRequestSelectsFirstAvailableCapableAlternative() {
        val configured = TestProvider(TestEngine("compiler", supportsRecursiveExpansion = false))
        val incapable = TestProvider(TestEngine("another-file-engine", supportsRecursiveExpansion = false))
        val capable = TestProvider(TestEngine("recursive-engine", supportsRecursiveExpansion = true))

        assertSame(
            capable,
            selectProviderForOptions(
                configured,
                listOf(incapable, capable),
                options(recursive = true),
            ),
        )
    }

    @Test
    fun recursiveRequestKeepsConfiguredProviderWhenItSupportsRecursion() {
        val configured = TestProvider(TestEngine("recursive-engine", supportsRecursiveExpansion = true))
        val alternative = TestProvider(TestEngine("other-recursive-engine", supportsRecursiveExpansion = true))

        assertSame(
            configured,
            selectProviderForOptions(configured, listOf(alternative), options(recursive = true)),
        )
    }

    @Test
    fun nonRecursiveRequestKeepsConfiguredProvider() {
        val configured = TestProvider(TestEngine("compiler", supportsRecursiveExpansion = false))
        val capable = TestProvider(TestEngine("recursive-engine", supportsRecursiveExpansion = true))

        assertSame(
            configured,
            selectProviderForOptions(configured, listOf(capable), options(recursive = false)),
        )
    }

    @Test
    fun recursiveRequestReportsNoProviderWhenNoAlternativeSupportsIt() {
        val configured = TestProvider(TestEngine("compiler", supportsRecursiveExpansion = false))
        val alternative = TestProvider(TestEngine("another-file-engine", supportsRecursiveExpansion = false))

        assertNull(
            selectProviderForOptions(
                configured,
                listOf(alternative),
                options(recursive = true),
            ),
        )
    }

    private fun options(recursive: Boolean) = MacroExpansionOptions(
        recursive = recursive,
        useCache = false,
        timeoutMs = 10_000,
        autoCompileMacros = false,
        forceRecompile = false,
    )

    private data class TestEngine(
        override val id: String,
        override val supportsRecursiveExpansion: Boolean,
    ) : MacroExpansionEngine {
        override val displayName: String = id
        override val description: String = id
        override val executableName: String = id
        override val protocol: EngineProtocol = EngineProtocol.FILE
        override val expansionGranularity: ExpansionGranularity = ExpansionGranularity.FILE
    }

    private class TestProvider(
        override val engine: MacroExpansionEngine,
    ) : MacroExpansionProvider {
        override val name: String = engine.displayName

        override fun isAvailable(project: Project): Boolean = true

        override suspend fun expandMacroAtOffset(
            project: Project,
            file: VirtualFile,
            offset: Int,
            options: MacroExpansionOptions,
        ): CjResult<MacroExpansionResult, MacroExpansionError> = unsupported()

        override suspend fun expandAllMacrosInFile(
            project: Project,
            file: VirtualFile,
            options: MacroExpansionOptions,
        ): CjResult<List<MacroExpansionResult>, MacroExpansionError> = unsupported()

        override suspend fun expandMacrosInRange(
            project: Project,
            file: VirtualFile,
            startOffset: Int,
            endOffset: Int,
            options: MacroExpansionOptions,
        ): CjResult<List<MacroExpansionResult>, MacroExpansionError> = unsupported()

        private fun <T> unsupported(): CjResult<T, MacroExpansionError> =
            CjResult.Err(MacroExpansionError.UnsupportedOperation("test provider"))
    }
}
