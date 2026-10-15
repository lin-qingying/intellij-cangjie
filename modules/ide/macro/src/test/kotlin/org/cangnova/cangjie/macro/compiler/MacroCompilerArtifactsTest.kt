package org.cangnova.cangjie.macro.compiler

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class MacroCompilerArtifactsTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun returnsMacroLibrariesAndTheirCjoFilesOnly() {
        Files.writeString(tempDir.resolve("lib-macro_sample.macros.dll"), "library")
        Files.writeString(tempDir.resolve("sample.macros.cjo"), "macro cjo")
        Files.writeString(tempDir.resolve("untitled89.cjo"), "regular package cjo")
        Files.writeString(tempDir.resolve("lib-sample.dll"), "regular library")

        assertEquals(
            listOf("lib-macro_sample.macros.dll", "sample.macros.cjo"),
            MacroCompilerArtifacts.findIn(tempDir).map { it.fileName.toString() },
        )
    }
}
