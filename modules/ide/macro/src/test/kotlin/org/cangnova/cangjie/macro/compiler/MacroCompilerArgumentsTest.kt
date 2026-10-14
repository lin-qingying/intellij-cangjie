package org.cangnova.cangjie.macro.compiler

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class MacroCompilerArgumentsTest {
    @Test
    fun regularMacroBuildDoesNotChangeItsCompilerOptions() {
        val outputDir = Path.of("target", "release")
        assertEquals(
            listOf("-p", "macros", "--compile-macro", "-o", outputDir.toString()),
            MacroCompilerArguments.compilePackage("macros", outputDir, debugSymbols = false),
        )
    }

    @Test
    fun debugMacroBuildRequestsUnoptimizedDebugInformation() {
        val outputDir = Path.of("target", "macro-debug")
        assertEquals(
            listOf("-p", "macros", "--compile-macro", "-g", "-O0", "-o", outputDir.toString()),
            MacroCompilerArguments.compilePackage("macros", outputDir, debugSymbols = true),
        )
    }
}
