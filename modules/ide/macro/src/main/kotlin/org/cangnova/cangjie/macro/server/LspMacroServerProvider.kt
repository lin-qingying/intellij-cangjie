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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.server

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.TokenType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.lang.ASTNode
import com.intellij.openapi.Disposable
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import org.cangnova.cangjie.macro.engine.MacroExpansionEngine
import org.cangnova.cangjie.debugger.macro.MacroDebugSessionLauncher
import org.cangnova.cangjie.macro.MacroTokenKind
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.server.protocol.MacroMsgCodec
import org.cangnova.cangjie.macro.service.*
import org.cangnova.cangjie.project.service.CjProjectsService
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.lexer.CjToken
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.result.CjResult
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 基于 LSPMacroServer 的宏展开提供者
 *
 * 通过常驻 `LSPMacroServer` 进程展开宏，使用管道 + FlatBuffers 协议通信。
 * 与 [org.cangnova.cangjie.macro.compiler.CompilerMacroExpansionProvider]（文件级）相比：
 * - **优势**：进程复用，无需每次展开都启动新进程；支持宏调用级粒度
 * - **适用**：需要高性能实时宏展开的场景（如 IDE 内联展开预览）
 *
 * ## 工作流程
 *
 * 1. 检查 SDK 中是否存在 `LSPMacroServer` 可执行文件
 * 2. 首次使用时懒启动进程（`start()`）
 * 3. 发送 `DefLib` 消息加载宏动态库
 * 4. 发送 `MultiMacroCalls` 请求展开，接收 `MacroResult` 响应
 * 5. 项目关闭时调用 `dispose()` 停止进程
 *
 * ## 实现 MacroExpansionEngine
 *
 * 本类直接实现 [MacroExpansionEngine] 接口（Provider = 引擎自身），
 * 遵循"由来源者自行实现相关信息"的设计原则。
 *
 * @see LspMacroServerEngine 引擎元信息（委托给此 object）
 */
class LspMacroServerProvider(private val project: Project) :
    MacroExpansionProvider, MacroFunctionDebugProvider, MacroExpansionEngine by LspMacroServerEngine, Disposable {

    private val logger = Logger.getInstance(LspMacroServerProvider::class.java)

    companion object {
        /** 嵌套宏最大展开深度，防止无限递归 */
    }

    // 懒初始化：首次展开时启动；通过 serverMutex 串行化访问，避免并发展开互相 resetClient 杀死进程。
    @Volatile
    private var client: LspMacroServerClient? = null
    private val serverMutex = kotlinx.coroutines.sync.Mutex()

    /** 调试专用连接与普通预览隔离，并由 DAP session 停止事件释放。 */
    private val debugClient = AtomicReference<LspMacroServerClient?>()

    override val name: String = LspMacroServerEngine.displayName

    override val engine: MacroExpansionEngine get() = LspMacroServerEngine

    override fun isAvailable(project: Project): Boolean {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: return false
        if (!sdk.isValid) return false
        val executable = resolveExecutable(sdk)
        return executable.exists()
    }

    override suspend fun expandMacroAtOffset(
        project: Project,
        file: VirtualFile,
        offset: Int,
        options: MacroExpansionOptions,
    ): CjResult<MacroExpansionResult, MacroExpansionError> {
        val target = ReadAction.compute<SmartPsiElementPointer<CjMacroExpression>?, Exception> {
            val cjFile = PsiManager.getInstance(project).findFile(file) as? CjFile
                ?: return@compute null
            val macro = cjFile.macroExpressionAtOffset(offset) ?: return@compute null
            SmartPointerManager.getInstance(project).createSmartPsiElementPointer(macro)
        } ?: return CjResult.Err(MacroExpansionError.MacroNotFound("offset=$offset"))
        val allResults = expandMacroCallsInFile(project, file, options, target)
        return when (allResults) {
            is CjResult.Ok -> {
                if (allResults.ok.isEmpty()) {
                    return CjResult.Err(MacroExpansionError.MacroNotFound("offset=$offset"))
                }
                check(allResults.ok.size == 1) { "Single macro request produced unrelated calls" }
                CjResult.Ok(allResults.ok.single())
            }

            is CjResult.Err -> allResults
        }
    }

    override suspend fun expandAllMacrosInFile(
        project: Project,
        file: VirtualFile,
        options: MacroExpansionOptions,
    ): CjResult<List<MacroExpansionResult>, MacroExpansionError> =
        expandMacroCallsInFile(project, file, options, null)

    /** 文件展开与单调用展开共用协议流程；单调用按真实智能指针限定输入。 */
    private suspend fun expandMacroCallsInFile(
        project: Project,
        file: VirtualFile,
        options: MacroExpansionOptions,
        target: SmartPsiElementPointer<CjMacroExpression>?,
    ): CjResult<List<MacroExpansionResult>, MacroExpansionError> {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: return CjResult.Err(MacroExpansionError.SdkNotConfigured())

        if (!sdk.isValid) {
            return CjResult.Err(MacroExpansionError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.sdk.invalid")))
        }

        // 先在读动作中检查文件是否包含任何宏调用；无宏文件直接返回，避免无谓启动/关闭 LSPMacroServer 与扫描 DLL。
        if (target == null) {
            val hasMacroCalls = ReadAction.compute<Boolean, Exception> {
                val cjFile = PsiManager.getInstance(project).findFile(file) as? CjFile ?: return@compute false
                com.intellij.psi.util.PsiTreeUtil.findChildOfType(cjFile, CjMacroExpression::class.java) != null
            }
            if (!hasMacroCalls) {
                return CjResult.Ok(emptyList())
            }
        }

        return withContext(Dispatchers.IO) {
            serverMutex.withLock {
                try {
                    // Step 1: 按需编译宏包
                    // Windows 下 LSPMacroServer 加载 DLL 后会持有文件锁，导致链接器无法覆写输出文件。
                    // 重新编译前必须先关闭服务端以释放所有已加载的宏动态库文件锁。
                    val compiledMacroLibPaths = if (options.autoCompileMacros) {
                        resetClient()
                        compileMacros(options, file)
                    } else {
                        emptyList()
                    }

                    // Step 2: 确保服务端已启动
                    val lspClient = ensureClientStarted(sdk, options)
                        ?: return@withLock CjResult.Err(
                            MacroExpansionError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.lsp.server.start.failed"))
                        )

                    // Step 3: 加载宏动态库（必须成功才能进行展开）
                    // 直接扫描项目输出目录查找已编译的宏库，与 cjc 引擎保持一致
                    val macroLibPaths = (compiledMacroLibPaths + findMacroLibsFromProjectOutput(sdk)).distinct()
                    if (macroLibPaths.isEmpty()) {
                        return@withLock CjResult.Err(
                            MacroExpansionError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.no.macro.libs"))
                        )
                    }
                    lspClient.loadLibs(macroLibPaths)

                    // Step 4: 使用 MultiMacroCalls 协议展开文件中的所有宏
                    val result = expandViaMultiMacroCalls(project, file, sdk, lspClient, options, target = target)

                    // Step 5: 重置服务端状态（清空宏声明/调用/诊断），与编译器 SendExitStgTask 行为一致
                    lspClient.resetStage()

                    return@withLock result

                } catch (e: LspMacroServerRequestTimeoutException) {
                    CjResult.Err(MacroExpansionError.Timeout(e.timeoutMs))
                } catch (e: MacroExpansionError) {
                    CjResult.Err(e)
                } catch (e: ProcessCanceledException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LspMacroServerException) {
                    logger.warn("LSPMacroServer 通信异常: ${e.message}")
                    CjResult.Err(
                        MacroExpansionError.InternalError(
                            e.message ?: CangJieMacroBundle.message("macro.error.lsp.communication.failed"), e
                        )
                    )
                } catch (e: Exception) {
                    CjResult.Err(
                        MacroExpansionError.InternalError(
                            e.message ?: CangJieMacroBundle.message("macro.error.unknown"), e
                        )
                    )
                } finally {
                    // 无论成功、失败还是提前返回，都关闭服务端进程，
                    // 避免残留进程占用 DLL 文件锁或系统资源
                    resetClient()
                }
            }
        }
    }

    override suspend fun debugMacroAtOffset(
        project: Project,
        file: VirtualFile,
        offset: Int,
        options: MacroExpansionOptions,
    ): CjResult<Unit, MacroExpansionError> = withContext(Dispatchers.IO) {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: return@withContext CjResult.Err(MacroExpansionError.SdkNotConfigured())
        if (!sdk.isValid) {
            return@withContext CjResult.Err(
                MacroExpansionError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.sdk.invalid")),
            )
        }
        if (!hasMacroCallAtOffset(file, offset)) {
            return@withContext CjResult.Err(MacroExpansionError.MacroNotFound("offset=$offset"))
        }
        val launcher = MacroDebugSessionLauncher.EP_NAME.extensionList.singleOrNull()
            ?: return@withContext CjResult.Err(
                MacroExpansionError.EngineCapabilityUnavailable(
                    CangJieMacroBundle.message("macro.capability.function.debugging"),
                    LspMacroServerEngine.displayName,
                ),
            )

        val compileResult = MacroCompilationService.getInstance(project).compileAllMacrosInProject(
            MacroCompilationOptions(
                forceRecompile = true,
                timeoutMs = options.timeoutMs,
                debugSymbols = true,
            ),
        )
        if (compileResult is CjResult.Err) {
            return@withContext CjResult.Err(
                MacroExpansionError.InternalError(compileResult.err.message, compileResult.err),
            )
        }

        val macroLibPaths = findMacroLibsFromProjectOutput(sdk, debugSymbols = true)
        if (macroLibPaths.isEmpty()) {
            return@withContext CjResult.Err(
                MacroExpansionError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.no.macro.libs")),
            )
        }

        val sessionClient = LspMacroServerClient(sdk, enableParallel = true)
        if (!debugClient.compareAndSet(null, sessionClient)) {
            return@withContext CjResult.Err(
                MacroExpansionError.UnsupportedOperation("A macro function debug session is already active"),
            )
        }
        var sessionOwnsClient = false
        try {
            sessionClient.start()
            sessionClient.loadLibs(macroLibPaths)
            val serverExecutable = resolveExecutable(sdk).toPath()
            val workingDirectory = Path.of(file.parent?.path ?: project.basePath ?: ".")
            val outputSink = launcher.attachToMacroProcess(
                project = project,
                processId = sessionClient.processId,
                executable = serverExecutable,
                workingDirectory = workingDirectory,
                onSessionStopped = { closeDebugClient(sessionClient) },
            )
            sessionClient.addProcessOutputListener(outputSink::publish)
            sessionOwnsClient = true

            val result = expandViaMultiMacroCalls(
                project = project,
                file = file,
                sdk = sdk,
                lspClient = sessionClient,
                options = options.copy(recursive = false, autoCompileMacros = false, useCache = false),
                macroLibPaths = macroLibPaths,
                targetOffset = offset,
            )
            when (result) {
                is CjResult.Err -> CjResult.Err(result.err)
                is CjResult.Ok -> if (result.ok.isEmpty()) {
                    CjResult.Err(MacroExpansionError.MacroNotFound("offset=$offset"))
                } else {
                    CjResult.Ok(Unit)
                }
            }
        } catch (e: LspMacroServerRequestTimeoutException) {
            CjResult.Err(MacroExpansionError.Timeout(e.timeoutMs))
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("宏函数调试启动或执行失败: ${e.message}", e)
            CjResult.Err(MacroExpansionError.InternalError(e.message ?: CangJieMacroBundle.message("macro.error.unknown"), e))
        } finally {
            if (!sessionOwnsClient) closeDebugClient(sessionClient)
        }
    }

    override suspend fun expandMacrosInRange(
        project: Project,
        file: VirtualFile,
        startOffset: Int,
        endOffset: Int,
        options: MacroExpansionOptions,
    ): CjResult<List<MacroExpansionResult>, MacroExpansionError> {
        val allResults = expandAllMacrosInFile(project, file, options)
        return when (allResults) {
            is CjResult.Ok -> CjResult.Ok(
                allResults.ok.filter { r ->
                    r.startOffset >= startOffset && r.endOffset <= endOffset
                }
            )

            is CjResult.Err -> allResults
        }
    }

    /**
     * 释放资源，关闭 LSPMacroServer 进程
     *
     * 应在项目关闭时调用（由 [LspMacroServerService] 负责）。
     */
    override fun dispose() {
        resetClient()
        debugClient.getAndSet(null)?.let { sessionClient ->
            runCatching { sessionClient.close() }
                .onFailure { logger.warn("关闭宏函数调试服务端失败: ${it.message}", it) }
        }
    }

    private fun closeDebugClient(expected: LspMacroServerClient) {
        if (debugClient.compareAndSet(expected, null)) {
            runCatching { expected.close() }
                .onFailure { logger.warn("关闭宏函数调试服务端失败: ${it.message}", it) }
        }
    }

    private fun hasMacroCallAtOffset(file: VirtualFile, offset: Int): Boolean =
        ReadAction.compute<Boolean, RuntimeException> {
            val cjFile = PsiManager.getInstance(project).findFile(file) as? CjFile ?: return@compute false
            cjFile.macroExpressionAtOffset(offset) != null
        }

    // ─── 私有方法 ──────────────────────────────────────────────────────────────

    /**
     * 确保客户端已启动，懒启动逻辑
     *
     * 若旧客户端已断开连接，先清理旧进程再创建新客户端，避免进程堆积。
     */
    private fun ensureClientStarted(sdk: CjSdk, options: MacroExpansionOptions): LspMacroServerClient? {
        val existing = client
        if (existing?.isConnected == true) return existing

        // 旧客户端可能已断连但进程仍在运行，必须先清理
        if (existing != null) {
            resetClient()
        }

        // 重新创建客户端
        return try {
            val newClient = LspMacroServerClient(
                sdk = sdk,
                // 始终使用并行模式：
                // - 并行模式下 FindMacroDefMethod 失败时发 STATUS_FAIL 响应，Kotlin 端可正常处理
                // - 串行模式下失败时直接退出进程，Kotlin 端会读到 EOF 导致管道关闭
                enableParallel = true,
            )
            newClient.start()
            client = newClient
            newClient
        } catch (e: Exception) {
            logger.error("LSPMacroServer 启动失败: ${e.message}", e)
            null
        } catch (e: LinkageError) {
            logger.error("LSPMacroServer 启动失败（原生库加载错误）: ${e.message}", e)
            null
        }
    }

    /**
     * 关闭当前客户端并确保进程退出
     *
     * 优先尝试优雅关闭（发送 ExitTask + 等待退出），失败时强制终止，
     * 避免残留进程占用端口或文件锁。
     */
    private fun resetClient() {
        val c = client ?: return
        client = null
        try {
            c.close()
        } catch (_: Exception) {
            // 优雅关闭失败，强制终止
            c.runCatching { forceClose() }
        }
    }

    private suspend fun compileMacros(options: MacroExpansionOptions, file: VirtualFile? = null): List<String> {
        val compilationService = MacroCompilationService.getInstance(project)
        if (!compilationService.isAvailable()) return emptyList()
        val macroLibraryExtension = CjProjectSdkConfig.getInstance(project).getProjectSdk()?.macroLibExtension
            ?: return emptyList()
        val compileOptions = MacroCompilationOptions(
            forceRecompile = options.forceRecompile,
            timeoutMs = options.timeoutMs / 2,
            parallel = true,
        )
        return when (val result = compilationService.compileAllMacrosInProject(compileOptions)) {
            is CjResult.Ok -> result.ok.outputFiles
                .filter { path ->
                    val fileName = path.fileName.toString()
                    fileName.startsWith("lib-macro_") &&
                        fileName.endsWith(".$macroLibraryExtension")
                }
                .map(Path::toString)
            is CjResult.Err -> {
                logger.warn("宏包自动编译失败: ${result.err.message}")
                emptyList()
            }
        }
    }

    /**
     * 使用 LSPMacroServer 的 MultiMacroCalls 协议展开文件中的所有宏
     *
     * 工作流程：
     * 1. 在 ReadAction 中从 PSI 提取所有宏调用表达式及其 Token 信息
     * 2. 逐条发送 MultiMacroCalls 请求（每条宏调用对应一次请求-响应），收集 MacroResult
     * 3. 将 MacroResult 响应逐一转换为 MacroExpansionResult
     */
    private fun expandViaMultiMacroCalls(
        project: Project,
        file: VirtualFile,
        sdk: CjSdk,
        lspClient: LspMacroServerClient,
        options: MacroExpansionOptions,
        macroLibPaths: List<String> = findMacroLibsFromProjectOutput(sdk),
        targetOffset: Int? = null,
        target: SmartPsiElementPointer<CjMacroExpression>? = null,
    ): CjResult<List<MacroExpansionResult>, MacroExpansionError> {
        val requestStartedAt = System.nanoTime()
        fun requestRemainingMillis(): Long {
            ProgressManager.checkCanceled()
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - requestStartedAt)
            if (elapsed >= options.timeoutMs) {
                throw LspMacroServerRequestTimeoutException(options.timeoutMs, TimeoutException("File macro expansion timed out"))
            }
            return options.timeoutMs - elapsed
        }
        // Step 1: PSI 提取（ReadAction 中执行）
        val extractedCalls = try {
            ReadAction.compute<List<ExtractedMacroCall>, Exception> {
                val currentTarget = if (targetOffset == null) target else {
                    val cjFile = PsiManager.getInstance(project).findFile(file) as? CjFile
                        ?: return@compute emptyList()
                    val macro = cjFile.macroExpressionAtOffset(targetOffset) ?: return@compute emptyList()
                    SmartPointerManager.getInstance(project).createSmartPsiElementPointer(macro)
                }
                extractMacroCallsFromPsi(project, file, sdk, macroLibPaths, currentTarget)
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("从 PSI 提取宏调用失败: ${e.message}", e)
            return CjResult.Err(
                MacroExpansionError.InternalError(e.message ?: CangJieMacroBundle.message("macro.error.unknown"), e)
            )
        }

        val callsToExpand = extractedCalls
        requestRemainingMillis()
        if (callsToExpand.isEmpty()) {
            return CjResult.Ok(emptyList())
        }

        // Step 2: 逐条发送宏调用请求（协议要求每条单独发送，每次接收一条 MacroResult 响应）
        // LspMacroServerException（含管道断开）由外层 expandAllMacrosInFile 统一处理并 resetClient
        val lspResults = lspClient.expandMacros(
            callsToExpand.map { it.callInfo },
            timeoutMs = requestRemainingMillis(),
        )

        check(lspResults.size == callsToExpand.size) { "Macro response count must match the requested calls" }
        // Step 3: 原子转换整批结果；失败状态及诊断向调用方传播，不发布部分成功产品。
        val results = callsToExpand.zip(lspResults).map { (extracted, lspResult) ->
                requireSuccessfulMacroResult(extracted.callInfo.idName, lspResult)
                val diagnostics = lspResult.diagnostics.map { d ->
                    MacroDiagnostic(
                        level = when (d.severity) {
                            0 -> DiagnosticLevel.INFO
                            1 -> DiagnosticLevel.WARNING
                            else -> DiagnosticLevel.ERROR
                        },
                        message = d.message,
                        // hint 单独保留：annotator 用 tooltip 呈现，不把它揉进 message，
                        // 否则「诊断落在调用点」时正文里会混着两种语义。
                        hint = d.hint.takeIf { it.isNotEmpty() },
                    )
                }
                MacroExpansionResult(
                    filePath = file.path,
                    startOffset = extracted.startOffset,
                    endOffset = extracted.endOffset,
                    expandedText = normalizeMacroLineSeparators(lspResult.toExpandedText()),
                    macroName = extracted.callInfo.idName,
                    diagnostics = diagnostics,
                    source = MacroExpansionSource.Engine(LspMacroServerEngine),
                    sourceText = extracted.sourceText,
                )
        }

        // Step 4: 递归展开嵌套宏（如果启用）
        requestRemainingMillis()
        if (!options.recursive) return CjResult.Ok(results)

        val resolvedResults = results.map { result ->
            val nestedExpansion = resolveNestedMacros(
                result.expandedText, lspClient, macroLibPaths,
                parentNames = listOfNotNull(result.macroName),
                depth = 1,
                timeoutMs = requestRemainingMillis(),
            )
            if (nestedExpansion.text != result.expandedText || nestedExpansion.contributions.isNotEmpty()) {
                result.copy(expandedText = nestedExpansion.text).also { expanded ->
                    expanded.sourceContributions = buildList {
                        result.macroName?.let { macroName ->
                            add(MacroExpansionContribution(
                                TextRange(0, nestedExpansion.text.length),
                                macroName,
                                expansionDepth = 0,
                            ))
                        }
                        addAll(nestedExpansion.contributions)
                    }
                }
            } else {
                result
            }
        }

        requestRemainingMillis()
        return CjResult.Ok(resolvedResults)
    }

    /**
     * 递归展开文本中的嵌套宏调用
     *
     * 将展开文本解析为临时 PSI，提取其中的宏调用表达式，
     * 逐条展开并递归处理每条展开结果，最终组装完全展开的文本。
     *
     * @param text 待处理的展开文本
     * @param lspClient LSPMacroServer 客户端
     * @param macroLibs 宏动态库路径列表
     * @param parentNames 父级宏名称链（传递给 C++ 侧用于上下文断言）
     * @param depth 当前嵌套深度
     * @param timeoutMs 每一轮 LSP 展开请求的超时
     * @return 展开文本与各层宏来源区间
     */
    private fun resolveNestedMacros(
        text: String,
        lspClient: LspMacroServerClient,
        macroLibs: List<String>,
        parentNames: List<String>,
        depth: Int,
        timeoutMs: Long,
    ): ResolvedNestedExpansion {
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { currentText, libraries, currentDepth ->
                try {
                    ReadAction.compute<List<ExtractedMacroCall>, Exception> {
                        extractMacroCallsFromText(currentText, libraries)
                    }.map { call -> NestedMacroCall(call.callInfo, call.startOffset, call.endOffset) }
                } catch (e: ProcessCanceledException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LspMacroServerRequestTimeoutException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("解析嵌套宏失败 (depth=$currentDepth): ${e.message}", e)
                    throw e
                }
            },
            expandCalls = { calls, requestTimeoutMs, currentDepth ->
                try {
                    lspClient.expandMacros(calls, timeoutMs = requestTimeoutMs)
                } catch (e: ProcessCanceledException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LspMacroServerRequestTimeoutException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("嵌套宏展开通信失败 (depth=$currentDepth): ${e.message}", e)
                    throw e
                }
            },
        )
        val resolved = resolver.resolve(text, macroLibs, parentNames, depth, timeoutMs)
        return ResolvedNestedExpansion(resolved.text, resolved.contributions)
    }

    private data class ResolvedNestedExpansion(
        val text: String,
        val contributions: List<MacroExpansionContribution>,
    )

    /** PSI 提取结果：宏调用信息 + 在源文件中的字节偏移量（用于 MacroExpansionResult） */
    private data class ExtractedMacroCall(
        val callInfo: MacroMsgCodec.MacroCallInfo,
        val startOffset: Int,
        val endOffset: Int,
        val sourceText: String,
    )

    /**
     * 从 PSI 中提取文件内所有宏调用表达式
     *
     * 必须在 ReadAction 中调用。
     */
    private fun extractMacroCallsFromPsi(
        project: Project,
        file: VirtualFile,
        sdk: CjSdk,
        macroLibPaths: List<String>,
        target: SmartPsiElementPointer<CjMacroExpression>?,
    ): List<ExtractedMacroCall> {
        val psiManager = PsiManager.getInstance(project)
        val cjFile = psiManager.findFile(file) as? CjFile ?: return emptyList()
        val document = PsiDocumentManager.getInstance(project).getDocument(cjFile)

        val calls = if (target == null) {
            PsiTreeUtil.findChildrenOfType(cjFile, CjMacroExpression::class.java)
        } else {
            val macro = target.element?.takeIf { it.isValid && it.containingFile === cjFile }
                ?: return emptyList()
            listOf(macro)
        }
        return calls
            .mapNotNull { macroExpr -> buildExtractedCall(macroExpr, document, macroLibPaths) }
    }

    /**
     * 从文本中提取宏调用表达式
     *
     * 将文本解析为临时 [CjFile]，查找其中的 [CjMacroExpression] 节点。
     * 必须在 ReadAction 中调用。
     */
    private fun extractMacroCallsFromText(
        text: String,
        macroLibs: List<String>,
    ): List<ExtractedMacroCall> {
        val factory = CjPsiFactory(project)
        val tempFile = factory.createFile("_nested_macro.cj", text) as? CjFile ?: return emptyList()

        return PsiTreeUtil.findChildrenOfType(tempFile, CjMacroExpression::class.java)
            .mapNotNull { macroExpr -> buildExtractedCall(macroExpr, null, macroLibs) }
    }

    /**
     * 从 CjElement token 列表收集 TokenInfo
     *
     * 与 collectLeafTokenInfos(ASTNode) 等价，但直接使用已解析的 tokens 列表，
     * 避免重复遍历 AST 树。
     */
    private fun collectLeafTokenInfosFromTokens(
        tokens: List<PsiElement>,
        document: Document?,
    ): List<MacroMsgCodec.TokenInfo> {
        val result = mutableListOf<MacroMsgCodec.TokenInfo>()
        for (token in tokens) {
            val node = token.node
            val encoded = encodeMacroToken(node.elementType, node.text) ?: continue
            val (beginLine, beginCol) = offsetToLineCol(document, node.startOffset)
            val (endLine, endCol) = offsetToLineCol(document, node.startOffset + node.textLength)
            result.add(
                MacroMsgCodec.TokenInfo(
                    kind = encoded.kind,
                    value = encoded.value,
                    begin = MacroMsgCodec.PositionInfo(0, beginLine, beginCol),
                    end = MacroMsgCodec.PositionInfo(0, endLine, endCol),
                )
            )
        }
        return result
    }

    /**
     * 将 CjMacroExpression 转换为 ExtractedMacroCall
     *
     * - methodName 优先从 stub 获取，fallback 到 referenceExpression.text 的末段
     * - packageName 从引用文本中提取点前部分（如 "pkg.MyMacro" → "pkg"）
     * - libPath 通过包名与动态库文件名匹配
     */
    private fun buildExtractedCall(
        macroExpr: CjMacroExpression,
        document: Document?,
        macroLibs: List<String>,
    ): ExtractedMacroCall? {
        val refText = macroExpr.referenceExpression?.text ?: return null
        val dotIdx = refText.lastIndexOf('.')
        val methodName = if (dotIdx >= 0) refText.substring(dotIdx + 1) else refText
        val packageName = if (dotIdx > 0) refText.substring(0, dotIdx) else ""

        if (methodName.isBlank()) return null

        val libPath = resolveLibPath(packageName, macroLibs)
        val argTokens = macroExpr.input?.let { input ->
            val tokens = input.tokens
            if (tokens.isNotEmpty()) {
                collectLeafTokenInfosFromTokens(tokens, document)
            } else {
                input.declarations?.node?.let { node ->
                    collectLeafTokenInfos(node, document)
                } ?: emptyList()
            }
        } ?: emptyList()

        val hasAttrs = macroExpr.attr != null
        val attrTokens = macroExpr.attr?.tokens?.let { tokens ->
            collectLeafTokenInfosFromTokens(tokens, document)
        } ?: emptyList()

        val range = macroExpr.textRange
        val startOffset = range.startOffset
        val endOffset = range.endOffset
        val (beginLine, beginCol) = offsetToLineCol(document, startOffset)
        val (endLine, endCol) = offsetToLineCol(document, endOffset)

        // 计算宏导出函数名（与 C++ Utils::GetMacroFuncName 对齐）
        // DLL 导出符号格式：macroCall_c_<name>_<pkg>（普通宏）或 macroCall_a_<name>_<pkg>（属性宏）
        val fullPackageName = if (packageName.isNotEmpty()) {
            packageName
        } else {
            extractPackageNameFromLibPath(libPath)
        }
        val mangledMethodName = computeMacroFuncName(methodName, fullPackageName, hasAttrs)

        val callInfo = MacroMsgCodec.MacroCallInfo(
            idName = methodName,
            idPos = MacroMsgCodec.PositionInfo(0, beginLine, beginCol),
            hasAttrs = hasAttrs,
            args = argTokens,
            attrs = attrTokens,
            methodName = mangledMethodName,
            packageName = packageName,
            libPath = libPath,
            begin = MacroMsgCodec.PositionInfo(0, beginLine, beginCol),
            end = MacroMsgCodec.PositionInfo(0, endLine, endCol),
        )

        return ExtractedMacroCall(callInfo, startOffset, endOffset, macroExpr.text)
    }

    /** 递归收集 ASTNode 下所有可映射叶子 Token 的位置和 CJC 协议类型。 */
    private fun collectLeafTokenInfos(root: ASTNode, document: Document?): List<MacroMsgCodec.TokenInfo> {
        val result = mutableListOf<MacroMsgCodec.TokenInfo>()
        collectLeafTokenInfosImpl(root, document, result)
        return result
    }

    private fun collectLeafTokenInfosImpl(
        node: ASTNode,
        document: Document?,
        result: MutableList<MacroMsgCodec.TokenInfo>,
    ) {
        if (node.firstChildNode == null) {
            val encoded = encodeMacroToken(node.elementType, node.text) ?: return
            val (beginLine, beginCol) = offsetToLineCol(document, node.startOffset)
            val (endLine, endCol) = offsetToLineCol(document, node.startOffset + node.textLength)
            result.add(
                MacroMsgCodec.TokenInfo(
                    kind = encoded.kind,
                    value = encoded.value,
                    begin = MacroMsgCodec.PositionInfo(0, beginLine, beginCol),
                    end = MacroMsgCodec.PositionInfo(0, endLine, endCol),
                )
            )
        } else {
            var child = node.firstChildNode
            while (child != null) {
                collectLeafTokenInfosImpl(child, document, result)
                child = child.treeNext
            }
        }
    }

    /** 把 PSI token kind 映射为 CJC TokenKind，并保留源码换行分隔。 */
    private fun encodeMacroToken(
        elementType: com.intellij.psi.tree.IElementType,
        text: String,
    ): MacroTokenKind.EncodedMacroToken? = when {
        elementType is CjToken -> MacroTokenKind.fromLexerToken(elementType.toString(), text)
        elementType == TokenType.WHITE_SPACE -> MacroTokenKind.fromLexerToken("WHITE_SPACE", text)
        else -> null
    }

    /**
     * 根据包名匹配宏动态库路径
     *
     * 命名约定：`lib-macro_<pkg_with_underscores>.<ext>`
     * 匹配规则：将包名中 '.' 替换为 '_' 后与库文件名做子串匹配。
     * 若仅有一个库，直接使用；若匹配失败，使用第一个可用库。
     */
    private fun resolveLibPath(packageName: String, macroLibs: List<String>): String {
        if (macroLibs.isEmpty()) return ""
        if (macroLibs.size == 1) return macroLibs.first()
        if (packageName.isNotEmpty()) {
            val pkgSegment = packageName.replace('.', '_')
            val match = macroLibs.firstOrNull { libPath ->
                File(libPath).nameWithoutExtension.contains(pkgSegment, ignoreCase = true)
            }
            if (match != null) return match
        }
        return macroLibs.first()
    }

    /**
     * 计算宏导出函数名
     *
     * 遵循编译器 `Utils::GetMacroFuncName` 的命名约定：
     * - 普通宏: `macroCall_c_<name>_<fullPackageName>`
     * - 属性宏: `macroCall_a_<name>_<fullPackageName>`
     * 其中 fullPackageName 中的 '.' 替换为 '_'
     */
    private fun computeMacroFuncName(macroName: String, fullPackageName: String, isAttr: Boolean): String {
        val prefix = if (isAttr) "macroCall_a_" else "macroCall_c_"
        return "${prefix}${macroName}_${fullPackageName}".replace('.', '_')
    }

    /**
     * 从宏动态库路径中提取包名
     *
     * 仅移除 `lib-macro_` 前缀和最后的平台扩展名（`.dll`/`.so`/`.dylib`），保留完整包名。
     * 例如：`lib-macro_untitled89.a.dll` → `untitled89.a`
     *
     * TODO: 从库路径反推包名并不可靠（如包名含 '.' 与扩展名中的 '.' 可能混淆），
     *       后续应通过 PSI 引用解析或 import 语句获取宏定义的完整包名。
     */
    private fun extractPackageNameFromLibPath(libPath: String): String {
        if (libPath.isEmpty()) return ""
        val fileName = File(libPath).name
        val prefix = "lib-macro_"
        if (!fileName.startsWith(prefix)) return ""
        val afterPrefix = fileName.substring(prefix.length)
        val lastDotIdx = afterPrefix.lastIndexOf('.')
        return if (lastDotIdx >= 0) afterPrefix.substring(0, lastDotIdx) else afterPrefix
    }

    /** 将文档偏移量转为 1-based 行列号 */
    private fun offsetToLineCol(document: Document?, offset: Int): Pair<Int, Int> {
        document ?: return Pair(0, 0)
        val safeOffset = offset.coerceIn(0, document.textLength)
        val line = document.getLineNumber(safeOffset)
        val col = safeOffset - document.getLineStartOffset(line)
        return Pair(line + 1, col + 1)
    }

    /**
     * 从项目输出目录扫描宏动态库
     *
     * 与 cjc 引擎保持一致，不依赖 compiledMacroPackageDirs 实例状态，
     * 直接扫描项目的构建输出目录查找 `lib-macro_*` 文件。
     */
    private fun findMacroLibsFromProjectOutput(sdk: CjSdk, debugSymbols: Boolean = false): List<String> {
        val projectsService = CjProjectsService.getInstance(project)
        val cjProject = projectsService.cjProject
        val allModules = buildList {
            cjProject.module?.let { add(it) }
            cjProject.workspace?.modules?.let { addAll(it) }
        }
        val targetPlatform = sdk.version?.targetPlatform

        val outputDirs = allModules
            .flatMap { it.sourceSets }
            .flatMap { it.outputDirectory }

        val dirsToCheck = if (outputDirs.isNotEmpty()) {
            outputDirs.flatMap { baseDir ->
                if (debugSymbols) {
                    buildList {
                        if (targetPlatform != null) add(File(baseDir.path, "release/$targetPlatform/macro-debug"))
                        add(File(baseDir.path, "macro-debug"))
                    }
                } else {
                    buildList {
                        if (targetPlatform != null) add(File(baseDir.path, "release/$targetPlatform"))
                        add(File(baseDir.path))
                    }
                }
            }
        } else if (cjProject.isValid) {
            buildList {
                if (debugSymbols) {
                    if (targetPlatform != null) add(File(cjProject.rootDir.path, "target/release/$targetPlatform/macro-debug"))
                    add(File(cjProject.rootDir.path, "target/macro-debug"))
                } else {
                    if (targetPlatform != null) {
                        add(File(cjProject.rootDir.path, "target/release/$targetPlatform"))
                    }
                    add(File(cjProject.rootDir.path, "target"))
                }
            }
        } else {
            emptyList()
        }

        return dirsToCheck.flatMap { dir -> findMacroLibs(dir.absolutePath, sdk) }
    }

    private fun findMacroLibs(dir: String, sdk: CjSdk): List<String> {
        val directory = File(dir)
        if (!directory.exists() || !directory.isDirectory) return emptyList()
        val ext = sdk.macroLibExtension
        return runCatching {
            Files.walk(directory.toPath()).use { paths ->
                paths
                    .filter(Files::isRegularFile)
                    .filter { path ->
                        val fileName = path.fileName.toString()
                        fileName.startsWith("lib-macro_") && fileName.endsWith(".$ext")
                    }
                    .map(Path::toString)
                    .toList()
            }
        }.getOrDefault(emptyList())
    }

    private fun resolveExecutable(sdk: CjSdk): File {
        return sdk.getExecutable("LSPMacroServer", "tools", "bin").toFile()
    }
}
