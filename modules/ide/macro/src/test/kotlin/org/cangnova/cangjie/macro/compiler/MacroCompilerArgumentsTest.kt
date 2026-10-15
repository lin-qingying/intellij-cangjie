package org.cangnova.cangjie.macro.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class MacroCompilerArgumentsTest {
    @Test
    fun regularMacroBuildDoesNotChangeItsCompilerOptions() {
        assertEquals(
            listOf("-p", "macros", "--compile-macro"),
            MacroCompilerArguments.compilePackage("macros", debugSymbols = false),
        )
    }

    @Test
    fun debugMacroBuildRequestsUnoptimizedDebugInformation() {
        assertEquals(
            listOf("-p", "macros", "--compile-macro", "-g", "-O0"),
            MacroCompilerArguments.compilePackage("macros", debugSymbols = true),
        )
    }
}
