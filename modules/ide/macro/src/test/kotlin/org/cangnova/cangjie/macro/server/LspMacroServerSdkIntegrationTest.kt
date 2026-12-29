package org.cangnova.cangjie.macro.server

import org.cangnova.cangjie.macro.server.protocol.MacroMsgCodec
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 真实 SDK 环境读取依赖 IntelliJ Application；进程编译及通信在测试后台线程执行。 */
class LspMacroServerSdkIntegrationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun runInDispatchThread(): Boolean = false

    fun testCompilesDebugMacroAndRecursivelyExecutesItThroughTheSdkServer() {
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        val executableSuffix = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
            ".exe"
        } else {
            ""
        }
        assumeTrue(
            "Set CANGJIE_HOME to a complete Cangjie SDK to run this integration test",
            sdkHome != null && Files.isRegularFile(sdkHome.resolve("bin/cjc$executableSuffix")) &&
                Files.isRegularFile(sdkHome.resolve("tools/bin/LSPMacroServer$executableSuffix")),
        )
        val sdk = CjSdk(
            id = "cangjie-sdk-integration",
            name = "Cangjie SDK integration test",
            homePath = requireNotNull(sdkHome),
            version = null,
            isValid = true,
        )

        val tempRoot = Files.createTempDirectory("cangjie-macro-server-integration")
        try {
            val packageDir = Files.createDirectories(tempRoot.resolve("macro-source"))
            val outputDir = Files.createDirectories(tempRoot.resolve("macro-debug"))
            Files.writeString(
                packageDir.resolve("Macro.cj"),
                """
                macro package macroide

                import std.ast.*

                public macro EmitNested(input: Tokens): Tokens {
                    quote(@EmitMarker())
                }

                public macro EmitMarker(input: Tokens): Tokens {
                    quote(42)
                }
                """.trimIndent(),
            )

            val compiler = ProcessBuilder(
                sdk.getExecutable("cjc").toString(),
                "-p",
                packageDir.toString(),
                "--compile-macro",
                "-g",
                "-O0",
                "-o",
                outputDir.toString(),
            ).apply {
                directory(outputDir.toFile())
                redirectErrorStream(true)
                environment().putAll(sdk.getEnvironment())
            }.start()
            val compilerOutput = compiler.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, compiler.waitFor(), "cjc failed to compile the debug macro: $compilerOutput")

            val macroLibrary = outputDir.resolve("lib-macro_macroide.${sdk.macroLibExtension}")
            assertTrue(Files.isRegularFile(macroLibrary), "cjc did not produce $macroLibrary")

            val client = LspMacroServerClient(sdk, enableParallel = true)
            try {
                client.start()
                client.loadLibs(listOf(macroLibrary.toAbsolutePath().toString()))
                val macroLibPath = macroLibrary.toAbsolutePath().toString()
                val macroCallPattern = Regex("@([A-Za-z_][A-Za-z0-9_]*)\\(\\)")
                val resolver = NestedMacroExpansionResolver(
                    extractCalls = { text, macroLibs, _ ->
                        macroCallPattern.findAll(text).map { match ->
                            val macroName = match.groupValues[1]
                            NestedMacroCall(
                                callInfo = MacroMsgCodec.MacroCallInfo(
                                    idName = macroName,
                                    idPos = MacroMsgCodec.PositionInfo(fileId = 0, line = 1, column = 1),
                                    methodName = "macroCall_c_${macroName}_macroide",
                                    packageName = "",
                                    libPath = macroLibs.single(),
                                    begin = MacroMsgCodec.PositionInfo(fileId = 0, line = 1, column = 1),
                                    end = MacroMsgCodec.PositionInfo(fileId = 0, line = 1, column = 1),
                                ),
                                startOffset = match.range.first,
                                endOffset = match.range.last + 1,
                            )
                        }.toList()
                    },
                    expandCalls = { calls, timeoutMs, _ ->
                        client.expandMacros(calls, timeoutMs = timeoutMs, indicator = null)
                    },
                )
                val result = resolver.resolve(
                    text = "@EmitNested()",
                    macroLibs = listOf(macroLibPath),
                    parentNames = listOf("Source"),
                    depth = 1,
                    timeoutMs = 10_000,
                )

                assertEquals("42", result.text)
                assertEquals(listOf("EmitNested", "EmitMarker"), result.contributions.map { it.macroName })
                assertEquals(listOf(1, 2), result.contributions.map { it.expansionDepth })
                result.contributions.forEach { contribution ->
                    assertEquals("42", result.text.substring(
                        contribution.textRange.startOffset,
                        contribution.textRange.endOffset,
                    ))
                }
            } finally {
                client.forceClose()
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }
}
