package org.cangnova.cangjie.macro.compiler

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class MacroCompilerOutputCacheTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun stagingTransactionsKeepFullCacheIdentityWithoutRepeatingTheFingerprint() {
        val fingerprint = "a".repeat(64)
        val output = tempDir.resolve(".macro-packages/macros-244361ad34eaf305").resolve(fingerprint)
        val first = MacroCompilerOutputCache.stagingDirectory(output)
        val second = MacroCompilerOutputCache.stagingDirectory(output)

        assertEquals(output.parent, first.parent)
        assertNotEquals(first, second)
        assertEquals(fingerprint, output.fileName.toString())
        assertFalse(first.fileName.toString().contains(fingerprint))
        assertTrue(first.fileName.toString().length < 48)
    }

    @Test
    fun unchangedInputsReuseTheSameFingerprintAndOutputDirectory() {
        val sourceRoot = createSourceRoot()
        val compiler = tempDir.resolve("sdk/bin/cjc.exe")
        Files.createDirectories(compiler.parent)
        Files.writeString(compiler, "compiler")

        val firstFingerprint = fingerprint(sourceRoot, compiler)
        val secondFingerprint = fingerprint(sourceRoot, compiler)

        assertEquals(firstFingerprint, secondFingerprint)
        assertEquals(
            MacroCompilerOutputCache.outputDirectory(tempDir, sourceRoot, firstFingerprint),
            MacroCompilerOutputCache.outputDirectory(tempDir, sourceRoot, secondFingerprint),
        )
    }

    @Test
    fun sourceEnvironmentAndCompilerArgumentsProduceDistinctOutputs() {
        val sourceRoot = createSourceRoot()
        val compiler = tempDir.resolve("sdk/bin/cjc.exe")
        Files.createDirectories(compiler.parent)
        Files.writeString(compiler, "compiler")
        val initial = fingerprint(sourceRoot, compiler)

        Files.writeString(sourceRoot.resolve("macros.cj"), "macro package sample\npublic macro Changed(): Tokens { return quote(2) }")
        val changedSource = fingerprint(sourceRoot, compiler)
        val changedEnvironment = MacroCompilerOutputCache.fingerprint(
            sourceRoot = sourceRoot,
            compilerExecutable = compiler,
            toolchainIdentity = "sdk-1",
            compilerEnvironment = mapOf("CANGJIE_HOME" to "sdk-b"),
            compilerArguments = listOf("-p", sourceRoot.toString(), "--compile-macro"),
        )
        val changedArguments = MacroCompilerOutputCache.fingerprint(
            sourceRoot = sourceRoot,
            compilerExecutable = compiler,
            toolchainIdentity = "sdk-1",
            compilerEnvironment = mapOf("CANGJIE_HOME" to "sdk-a"),
            compilerArguments = listOf("-p", sourceRoot.toString(), "--compile-macro", "-g", "-O0"),
        )

        assertNotEquals(initial, changedSource)
        assertNotEquals(changedSource, changedEnvironment)
        assertNotEquals(changedEnvironment, changedArguments)
        assertNotEquals(
            changedArguments,
            MacroCompilerOutputCache.fingerprint(
                sourceRoot = sourceRoot,
                compilerExecutable = compiler,
                toolchainIdentity = "sdk-1",
                compilerEnvironment = mapOf("CANGJIE_HOME" to "sdk-a"),
                compilerArguments = listOf("-p", sourceRoot.toString(), "--compile-macro", "-g", "-O0"),
                forcedBuildId = "force-2",
            ),
        )
    }

    @Test
    fun cacheMarkerRequiresBothMacroLibraryAndCjo() {
        val sourceRoot = createSourceRoot()
        val outputDirectory = MacroCompilerOutputCache.outputDirectory(tempDir, sourceRoot, "fingerprint")
        Files.createDirectories(outputDirectory)

        MacroCompilerOutputCache.markSuccessful(outputDirectory, "fingerprint")
        assertFalse(MacroCompilerOutputCache.isSuccessful(outputDirectory, "fingerprint"))

        Files.writeString(outputDirectory.resolve("lib-macro_sample.macros.dll"), "library")
        Files.writeString(outputDirectory.resolve("sample.macros.cjo"), "macro cjo")
        assertTrue(MacroCompilerOutputCache.isSuccessful(outputDirectory, "fingerprint"))

        Files.delete(outputDirectory.resolve("sample.macros.cjo"))
        Files.writeString(outputDirectory.resolve("unrelated.cjo"), "unrelated")
        assertFalse(MacroCompilerOutputCache.isSuccessful(outputDirectory, "fingerprint"))

        Files.writeString(outputDirectory.resolve("sample.macros.cjo"), "macro cjo")
        assertTrue(MacroCompilerOutputCache.isSuccessful(outputDirectory, "fingerprint"))

        Files.delete(outputDirectory.resolve("lib-macro_sample.macros.dll"))
        assertFalse(MacroCompilerOutputCache.isSuccessful(outputDirectory, "fingerprint"))
    }

    private fun createSourceRoot(): Path = tempDir.resolve("src/macros").also { root ->
        Files.createDirectories(root)
        Files.writeString(root.resolve("macros.cj"), "macro package sample\npublic macro Echo(): Tokens { return quote(1) }")
    }

    private fun fingerprint(sourceRoot: Path, compiler: Path): String = MacroCompilerOutputCache.fingerprint(
        sourceRoot = sourceRoot,
        compilerExecutable = compiler,
        toolchainIdentity = "sdk-1",
        compilerEnvironment = mapOf("CANGJIE_HOME" to "sdk-a"),
        compilerArguments = listOf("-p", sourceRoot.toString(), "--compile-macro"),
    )
}
