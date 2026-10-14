/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.cangnova.cangjie.ide.references

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.cangnova.cangjie.debugger.dap.core.AdapterEvent
import org.cangnova.cangjie.debugger.dap.core.AttachArguments
import org.cangnova.cangjie.debugger.dap.core.BreakpointSpec
import org.cangnova.cangjie.debugger.dap.core.LaunchArguments
import org.cangnova.cangjie.debugger.dap.core.SourceFile
import org.cangnova.cangjie.debugger.dap.core.StopReason
import org.cangnova.cangjie.debugger.dap.provider.DapDebuggerProvider
import org.cangnova.cangjie.debugger.dap.server.PortStrategy
import org.cangnova.cangjie.debugger.dap.server.ServerConfig
import org.cangnova.cangjie.debugger.dap.session.DebugSessionConfig
import org.cangnova.cangjie.debugger.dap.session.DebugSessionCoordinator
import org.cangnova.cangjie.debugger.dap.session.DefaultDebugSessionCoordinator
import org.cangnova.cangjie.debugger.dap.session.SessionTimeouts
import org.cangnova.cangjie.macro.server.LspMacroServerClient
import org.cangnova.cangjie.macro.server.protocol.MacroMsgCodec
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 使用实际 SDK、LSPMacroServer 和 DAP server 验证宏定义断点及单步。 */
class CjMacroDapDebugIntegrationTest : CangJieLightCodeInsightFixtureTestCase() {

    fun testMacroSourceBreakpointAndStepThroughLspServer() = runBlocking<Unit> {
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        assumeTrue(
            "Set CANGJIE_HOME to run the CangJie macro DAP integration test",
            sdkHome != null && Files.isRegularFile(sdkHome.resolve("bin").resolve(executableName("cjc"))) &&
                Files.isRegularFile(sdkHome.resolve("tools/bin").resolve(executableName("LSPMacroServer"))),
        )
        val sdkRegistry = CjSdkRegistry.getInstance()
        val sdkBeforeTest = sdkRegistry.getSdkByPath(requireNotNull(sdkHome))
        val sdkCandidate = sdkBeforeTest ?: sdkRegistry.registerSdkPath(requireNotNull(sdkHome))
        if (sdkCandidate?.isValid != true) {
            if (sdkBeforeTest == null) {
                sdkCandidate?.let { sdkRegistry.unregisterSdk(it.id) }
            }
            assumeTrue("The configured CangJie SDK is not valid", false)
        }
        val sdk = requireNotNull(sdkCandidate)
        val debuggerPath = DapDebuggerProvider.ensureReady().getOrNull()
        assumeTrue("Install dap_server in ~/.cangjie/debugger to run the DAP integration test", debuggerPath != null)
        val sdkRuntimePaths = sdk.getEnvironment().getValue("PATH").split(';').map(Path::of)
        val debuggerRuntimeFiles = listOf(
            "libgcc_s_seh-1.dll",
            "libstdc++-6.dll",
            "libwinpthread-1.dll",
            "liblldb.dll",
        )
        assumeTrue(
            "The installed DAP server's MinGW/LLDB runtime DLLs are not all available from this SDK environment",
            debuggerRuntimeFiles.all { runtimeName ->
                sdkRuntimePaths.any { runtimeDirectory -> Files.isRegularFile(runtimeDirectory.resolve(runtimeName)) }
            },
        )

        val sdkConfig = CjProjectSdkConfig.getInstance(project)
        val previousSdkId = sdkConfig.getProjectSdkId()
        sdkConfig.setProjectSdkId(sdk.id)
        val registeredForTest = sdkBeforeTest == null

        val tempRoot = Files.createTempDirectory("cangjie-macro-dap-integration")
        val coordinator: DebugSessionCoordinator = DefaultDebugSessionCoordinator.getInstance(project)
        var sessionId: String? = null
        var client: LspMacroServerClient? = null
        var expansionTask: kotlinx.coroutines.Deferred<List<MacroMsgCodec.ParsedMacroResult>>? = null
        try {
            val sourceDir = Files.createDirectories(tempRoot.resolve("macro-source"))
            val outputDir = Files.createDirectories(tempRoot.resolve("macro-debug"))
            val sourceFile = sourceDir.resolve("Macro.cj")
            val source = """
                macro package macroide

                import std.ast.*

                public macro Emit(input: Tokens): Tokens {
                    println("macro-debug-println-marker")
                    print("", flush: true)
                    eprint("macro-debug-stderr-marker")
                    print("macro-debug-stdout-marker", flush: true)
                    let first = 40
                    let result = first + 2
                    quote(result)
                }
            """.trimIndent()
            Files.writeString(sourceFile, source)
            val breakpointLine = source.lineSequence().indexOfFirst { it.contains("let result = first + 2") } + 1
            assertTrue(breakpointLine > 0)

            val compiler = ProcessBuilder(
                sdk.getExecutable("cjc").toString(),
                "-p",
                sourceDir.toString(),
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
            assertTrue(compiler.waitFor(60, TimeUnit.SECONDS), "cjc timed out: $compilerOutput")
            assertEquals(0, compiler.exitValue(), "cjc failed to compile the debug macro: $compilerOutput")

            val macroLibrary = outputDir.resolve("lib-macro_macroide.${sdk.macroLibExtension}")
            assertTrue(Files.isRegularFile(macroLibrary), "cjc did not produce $macroLibrary")
            val macroClient = LspMacroServerClient(sdk, enableParallel = true)
            client = macroClient
            val macroProcessOutput = CopyOnWriteArrayList<String>()
            macroClient.addProcessOutputListener(macroProcessOutput::add)
            macroClient.start()
            val macroLibraryPath = macroLibrary.toAbsolutePath().toString()
            macroClient.loadLibs(listOf(macroLibraryPath))

            val macroServerExecutable = sdk.getExecutable("LSPMacroServer", "tools", "bin")
            val config = DebugSessionConfig(
                project = project,
                debuggerProvider = DapDebuggerProvider,
                serverConfig = ServerConfig(
                    executablePath = "",
                    workingDirectory = tempRoot.toString(),
                    portStrategy = PortStrategy.AutoAllocate,
                    startupTimeoutMs = 20_000,
                    debuggerType = DapDebuggerProvider.DEBUGGER_TYPE,
                ),
                launchArguments = LaunchArguments(
                    program = macroServerExecutable.toString(),
                    workingDirectory = tempRoot.toString(),
                    environment = sdk.getEnvironment(),
                ),
                timeouts = SessionTimeouts(
                    initializationTimeoutMs = 20_000,
                    launchTimeoutMs = 20_000,
                    operationTimeoutMs = 10_000,
                    stopTimeoutMs = 5_000,
                ),
            )
            sessionId = coordinator.createSession(config).getOrThrow()
            val session = assertNotNull(coordinator.getSession(requireNotNull(sessionId)))
            val events = CopyOnWriteArrayList<AdapterEvent>()
            val subscription = session.subscribeEvents(events::add)
            try {
                session.adapter.initialize().getOrThrow()
                session.adapter.attach(AttachArguments(macroClient.processId)).getOrThrow()
                val breakpoint = session.adapter.setBreakpoints(
                    SourceFile(sourceFile.toAbsolutePath().toString(), sourceFile.fileName.toString()),
                    listOf(BreakpointSpec(breakpointLine, column = null, condition = null, logMessage = null)),
                ).getOrThrow().single()
                assertTrue(breakpoint.verified, "DAP rejected the macro source breakpoint: $breakpoint")
                session.adapter.configurationDone().getOrThrow()

                val requestStart = events.size
                expansionTask = async(Dispatchers.IO) {
                    macroClient.expandMacros(
                        listOf(
                            MacroMsgCodec.MacroCallInfo(
                                idName = "Emit",
                                idPos = MacroMsgCodec.PositionInfo(line = 1, column = 1),
                                methodName = "macroCall_c_Emit_macroide",
                                libPath = macroLibraryPath,
                                begin = MacroMsgCodec.PositionInfo(line = 1, column = 1),
                                end = MacroMsgCodec.PositionInfo(line = 1, column = 1),
                            ),
                        ),
                        timeoutMs = 60_000,
                        indicator = null,
                    )
                }

                val firstStop = awaitEvent<AdapterEvent.Stopped>(events, requestStart) {
                    it.reason == StopReason.BREAKPOINT
                }.second
                val firstFrame = session.adapter.getStackTrace(firstStop.threadId).getOrThrow().first()
                assertTrue(
                    firstFrame.source?.path?.let { Path.of(it).fileName.toString() == sourceFile.fileName.toString() } == true,
                    "Breakpoint did not stop in the macro source: $firstFrame",
                )
                assertEquals(breakpointLine, firstFrame.line, "DAP stopped on the wrong macro source line")

                val stepStart = events.size
                session.adapter.next(firstStop.threadId).getOrThrow()
                val steppedStop = awaitEvent<AdapterEvent.Stopped>(events, stepStart) {
                    it.reason == StopReason.STEP
                }.second
                val steppedFrame = session.adapter.getStackTrace(steppedStop.threadId).getOrThrow().first()
                assertTrue(
                    steppedFrame.source?.path?.let { Path.of(it).fileName.toString() == sourceFile.fileName.toString() } == true,
                    "Single-step left the macro source: $steppedFrame",
                )
                assertTrue(steppedFrame.line > firstFrame.line, "DAP step did not advance the macro source line: $steppedFrame")

                session.adapter.continueExecution(steppedStop.threadId).getOrThrow()
                val expansion = withTimeout(30_000) { expansionTask!!.await() }.single()
                assertTrue(expansion.isSuccess, "Macro expansion failed after continuing from the source breakpoint")
                assertEquals("result", expansion.toExpandedText())
                val debuggerOutput = events.filterIsInstance<AdapterEvent.Output>().joinToString("") { it.output }
                assertTrue(
                    debuggerOutput.contains("library-loaded"),
                    "The attached DAP session did not publish debugger output to its console event stream",
                )
                withTimeout(10_000) {
                    while (macroProcessOutput.none { it.contains("macro-debug-println-marker") } ||
                        macroProcessOutput.none { it.contains("macro-debug-stderr-marker") } ||
                        macroProcessOutput.none { it.contains("macro-debug-stdout-marker") }
                    ) {
                        delay(25)
                    }
                }
                val capturedMacroOutput = macroProcessOutput.joinToString("")
                assertTrue(
                    capturedMacroOutput.contains("macro-debug-println-marker") &&
                        capturedMacroOutput.contains("macro-debug-stderr-marker") &&
                        capturedMacroOutput.contains("macro-debug-stdout-marker"),
                    "Macro println/stdout/stderr output was not forwarded from the LSPMacroServer process: $capturedMacroOutput",
                )
            } finally {
                subscription.unsubscribe()
            }
        } finally {
            expansionTask?.cancel()
            client?.forceClose()
            sessionId?.let { withTimeout(10_000) { coordinator.destroySession(it, timeoutMs = 8_000) } }
            sdkConfig.setProjectSdkId(previousSdkId)
            if (registeredForTest) {
                sdkRegistry.unregisterSdk(sdk.id)
            }
            tempRoot.toFile().deleteRecursively()
        }
    }

    private suspend inline fun <reified T : AdapterEvent> awaitEvent(
        events: List<AdapterEvent>,
        startIndex: Int,
        crossinline predicate: (T) -> Boolean,
    ): Pair<Int, T> = withTimeout(30_000) {
        var index = startIndex
        while (true) {
            val matchingIndex = (index until events.size).firstOrNull { eventIndex ->
                val event = events[eventIndex]
                event is T && predicate(event)
            }
            if (matchingIndex != null) {
                return@withTimeout matchingIndex to (events[matchingIndex] as T)
            }
            index = events.size
            delay(25)
        }
        error("Unreachable")
    }

    private fun executableName(baseName: String): String =
        if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "$baseName.exe" else baseName
}
