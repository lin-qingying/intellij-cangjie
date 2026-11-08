package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiInvalidElementAccessException
import com.intellij.psi.util.PsiModificationTracker
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.CangJieCompilerSettingsTracker
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionConfigurator
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.buildPreMacroRawBuildResultForModule
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionResult
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionService
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDemandClassification
import org.cangnova.cangjie.cfir.resolve.providers.macro.PreMacroRawBuildResult
import org.cangnova.cangjie.cfir.resolve.providers.macro.bindMacroImports
import org.cangnova.cangjie.cfir.resolve.providers.macro.buildMacroSymbolIndex
import org.cangnova.cangjie.cfir.session.beginAnnotationMetadataRegistryGeneration
import org.cangnova.cangjie.cfir.session.ensureAnnotationMetadataRegistry
import org.cangnova.cangjie.config.CompilerConfiguration
import org.cangnova.cangjie.config.addCangJieSourceRoot
import org.cangnova.cangjie.config.addClasspathRoot
import org.cangnova.cangjie.config.languageVersionSettings
import org.cangnova.cangjie.config.moduleName
import org.cangnova.cangjie.config.targetPlatform
import org.cangnova.cangjie.config.useLightTree
import org.cangnova.cangjie.frontend.pipeline.ExternalCjcMacroPackageCompilationOrchestrator
import org.cangnova.cangjie.frontend.pipeline.FrontendMacroConstructionService
import org.cangnova.cangjie.frontend.pipeline.MacroCompilationCacheContext
import org.cangnova.cangjie.frontend.pipeline.MacroConstructionReadAccess
import org.cangnova.cangjie.frontend.pipeline.installDefaultMacroFragmentParserFactory
import org.cangnova.cangjie.frontend.pipeline.macroConstructionMode
import org.cangnova.cangjie.frontend.pipeline.macroConstructionReadAccess
import org.cangnova.cangjie.frontend.pipeline.macroExecutorFactory
import org.cangnova.cangjie.frontend.pipeline.macroExpansionDemandAutoCompilationEnabled
import org.cangnova.cangjie.frontend.pipeline.macroPackageCompilationOrchestrator
import org.cangnova.cangjie.frontend.pipeline.macroSdkHome
import org.cangnova.cangjie.frontend.pipeline.macroCompilationCacheContext
import org.cangnova.cangjie.frontend.pipeline.macroCompilerEnvironment
import org.cangnova.cangjie.frontend.pipeline.prepareMacroArtifactDefinitionsForExpansion
import org.cangnova.cangjie.macro.process.LspMacroServerMacroExecutor
import org.cangnova.cangjie.macro.compiler.IntelliJMacroCompilerCommandRunner
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 为源码 LL-CFIR session 异步构造并发布宏语义快照。
 *
 * session 创建常发生在编辑器读访问中；配置器只提交后台任务。raw PSI 读取和最终发布分别使用短读访问，
 * 宏包编译、artifact 校验和 LSPMacroServer 调用都在读访问之外执行。
 */
internal class LLCfirMacroSessionConfigurator : LLCfirSessionConfigurator {
    override fun configure(session: LLCfirSession) {
        val sourceModule = session.caModule as? CaSourceModule ?: return
        val resolvableSession = session as? LLCfirResolvableModuleSession ?: return
        if (!session.isValid || session.project.isDisposed) return

        val service = LLCfirMacroSnapshotService.getInstance(session.project)
        val currentRevision = capturedRevision(resolvableSession)

        // 同一 revision 已经失败过：不再重复整模块构建，等输入变化后再试。
        if (service.isSnapshotFailed(sourceModule, currentRevision)) {
            LOG.info(
                "Skip macro semantic snapshot rebuild for ${sourceModule.moduleDescription}: " +
                    "the same input revision previously failed",
            )
            return
        }

        // 快照按模块共享：输入 revision 未变化时直接复用，不再为每个新 session 重跑整模块构建。
        if (resolvableSession.macroSemanticSnapshot != null) {
            if (service.isSnapshotUpToDate(sourceModule, currentRevision)) {
                LOG.info("Reused macro semantic snapshot for ${sourceModule.moduleDescription}")
                return
            }

            // 快照仍在，但输入已变化：先丢弃模块级快照，再重新构造。
            LOG.info("Macro semantic snapshot input changed for ${sourceModule.moduleDescription}; rebuilding")
            resolvableSession.invalidateMacroSemanticSnapshot()
            service.forgetSnapshot(sourceModule)
        }

        val taskStartedOrCancellationClaimed = AtomicBoolean()
        val task = service.submit(sourceModule, resolvableSession) {
            if (!taskStartedOrCancellationClaimed.compareAndSet(false, true)) return@submit

            // 等待模块锁期间，其它会话可能已完成发布：直接复用，避免再做一次整模块 pre-macro 构建。
            if (resolvableSession.macroSemanticSnapshot != null &&
                service.isSnapshotUpToDate(sourceModule, capturedRevision(resolvableSession))
            ) {
                LOG.info(
                    "Reused macro semantic snapshot published by another session for " +
                        sourceModule.moduleDescription,
                )
                MacroSemanticHighlightingRefreshService.getInstance(resolvableSession.project)
                    .finishConstruction(resolvableSession)
                return@submit
            }

            runConstruction(resolvableSession, sourceModule)
        } ?: return
        Disposer.register(resolvableSession.requestDisposable(), Disposable {
            task.cancel(true)
            if (taskStartedOrCancellationClaimed.compareAndSet(false, true)) {
                MacroSemanticHighlightingRefreshService.getInstance(resolvableSession.project)
                    .finishConstruction(resolvableSession)
            }
        })
    }

    private fun runConstruction(session: LLCfirResolvableModuleSession, sourceModule: CaSourceModule) {
        try {
            runMacroSemanticSnapshotConstructionUntilStable(
                shouldContinue = {
                    session.isValid && !session.project.isDisposed && !Thread.currentThread().isInterrupted
                },
                waitForInputStabilization = {
                    LOG.info(
                        "Macro semantic snapshot input changed during construction for " +
                            "${session.caModule.moduleDescription}; recapturing after input stabilization",
                    )
                    try {
                        Thread.sleep(INPUT_STABILIZATION_DELAY_MILLIS)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                },
            ) {
                runConstructionAttempt(session, sourceModule)
            }
            if (session.macroSemanticSnapshot != null) {
                LLCfirMacroSnapshotService.getInstance(session.project)
                    .markSnapshotPublished(sourceModule, capturedRevision(session))
            }
        } finally {
            MacroSemanticHighlightingRefreshService.getInstance(session.project)
                .finishConstruction(session)
        }
    }

    private fun runConstructionAttempt(
        session: LLCfirResolvableModuleSession,
        sourceModule: CaSourceModule,
    ): MacroSnapshotConstructionAttempt {
        try {
            val revisionBeforeBuild = ReadAction.compute<MacroSemanticSnapshotInputRevision?, RuntimeException> {
                if (!session.isValid || session.project.isDisposed) return@compute null
                session.beginAnnotationMetadataRegistryGeneration()
                capturedRevision(session)
            } ?: return MacroSnapshotConstructionAttempt.COMPLETED

            // 逐文件读访问构建，不把整模块构建包进单个读动作：
            // 否则 EDT 上的写动作（SDK 变更后的 dropPsiCaches 等）会等待全部文件构建完成，冻结 UI。
            val pre = session.buildPreMacroRawBuildResultForModule() ?: run {
                LOG.warn(
                    "Macro semantic snapshot input is unavailable for ${session.caModule.moduleDescription}: " +
                        "the source module has no complete pre-macro raw CFIR input",
                )
                return MacroSnapshotConstructionAttempt.COMPLETED
            }

            val capturedInput = ReadAction.compute<CapturedInput?, RuntimeException> {
                if (!session.isValid || session.project.isDisposed) return@compute null
                CapturedInput(
                    roots = collectRoots(sourceModule),
                    sdk = CjProjectSdkConfig.getInstance(session.project).getProjectSdk(),
                    revision = capturedRevision(session),
                )
            }

            val stableInput = capturedInput ?: run {
                LOG.warn("Macro semantic snapshot input capture was canceled for ${session.caModule.moduleDescription}")
                return MacroSnapshotConstructionAttempt.COMPLETED
            }

            // 构建期间插入的写动作会改变 revision，此时本次快照输入已不完整，需要重新捕获。
            if (revisionBeforeBuild != stableInput.revision ||
                !stableInput.isCurrent(session) ||
                Thread.currentThread().isInterrupted
            ) {
                return MacroSnapshotConstructionAttempt.INPUT_CHANGED
            }

            val compilerConfiguration = createCompilerConfiguration(
                project = session.project,
                sourceModule = sourceModule,
                sdk = stableInput.sdk,
                roots = stableInput.roots,
            )
            compilerConfiguration.installDefaultMacroFragmentParserFactory(session.project)
            compilerConfiguration.macroConstructionReadAccess = IntelliJMacroConstructionReadAccess
            session.ensureAnnotationMetadataRegistry()

            val classification = MacroDemandClassification.create(pre)
            session.register(MacroDemandClassification::class, classification)

            // 宏源码编译和 artifact 校验必须留在后台，不持有 PSI 读锁。
            val artifactPreparation = prepareMacroArtifactDefinitionsForExpansion(
                configuration = compilerConfiguration,
                classifications = listOf(classification),
            )
            if (!stableInput.isCurrent(session) || Thread.currentThread().isInterrupted) {
                return MacroSnapshotConstructionAttempt.INPUT_CHANGED
            }
            classification.freezeFinal(
                macroArtifactDefinitions = artifactPreparation.definitions,
                failurePolicy = org.cangnova.cangjie.cfir.resolve.providers.macro.MacroFailurePolicy.DEGRADED,
            )

            val symbolIndex = buildMacroSymbolIndex(
                pre = pre,
                macroArtifactDefinitions = artifactPreparation.definitions,
            )
            val macroResolutionContext = bindMacroImports(pre, symbolIndex)
            val result = FrontendMacroConstructionService(compilerConfiguration).expand(
                pre = pre,
                context = macroResolutionContext,
                classification = classification,
                mode = MacroConstructionService.Mode.DEGRADED,
                preConstructionDiagnostics = artifactPreparation.diagnostics,
            )

            val recordableResult = result as? MacroConstructionResult.Recordable ?: run {
                val surfacesById = result.registry.originSurfaceById
                val details = result.registry.diagnostics.joinToString(separator = "; ") { diagnostic ->
                    val surface = diagnostic.originSurfaceId?.let(surfacesById::get)
                    val call = surface?.let {
                        val syntax = it.capturedRawSyntax
                            ?.replace('\n', ' ')
                            ?.take(120)
                        " [macro=${it.qualifiedName}, offset=${it.sourceRange?.startOffset}" +
                            (syntax?.let { text -> ", call=$text" } ?: "") + "]"
                    }.orEmpty()
                    "${diagnostic.severity}/${diagnostic.kind}${call}: ${diagnostic.message}"
                }
                LOG.warn(
                    "Macro semantic snapshot was not published for ${session.caModule.moduleDescription}: " +
                        "${result::class.simpleName}${details.takeIf(String::isNotBlank)?.let { "; $it" }.orEmpty()}",
                )
                return MacroSnapshotConstructionAttempt.COMPLETED
            }
            if (!ReadAction.compute<Boolean, RuntimeException> { stableInput.isCurrent(session) }) {
                return MacroSnapshotConstructionAttempt.INPUT_CHANGED
            }
            val preparedSnapshot = session.prepareMacroSemanticSnapshot(pre, recordableResult) ?: run {
                LOG.warn("Macro semantic snapshot could not be prepared for ${session.caModule.moduleDescription}")
                return MacroSnapshotConstructionAttempt.COMPLETED
            }

            // 预构建整模块索引已经结束；在 EDT 写访问屏障内等待现有分析读者退出，再原子切换语义视图与关联缓存。
            var publishAttempt: Boolean? = null
            ApplicationManager.getApplication().invokeAndWait(
                Runnable {
                    publishAttempt = WriteAction.compute<Boolean?, RuntimeException> {
                        if (!stableInput.isCurrent(session)) return@compute null
                        session.publishMacroSemanticSnapshot(pre, recordableResult, preparedSnapshot)
                    }
                },
                ModalityState.defaultModalityState(),
            )
            val published = publishAttempt ?: return MacroSnapshotConstructionAttempt.INPUT_CHANGED

            if (published) {
                val sourcePaths = pre.files.mapNotNull { file ->
                    (file.sourceFileIdentity as? CjFile)?.let { sourceFile ->
                        sourceFile.virtualFile?.path ?: sourceFile.name
                    }
                }
                val macroSurfaces = pre.allSurfaces.joinToString { surface ->
                    "${surface.qualifiedName?.asString() ?: "<unresolved>"}@${surface.sourceRange?.startOffset}"
                }
                LOG.info(
                    "Published macro semantic snapshot for ${session.caModule.moduleDescription}; " +
                        "sourceFiles=$sourcePaths; macroSurfaces=[$macroSurfaces]; " +
                        "constructionResult=${result::class.simpleName}; " +
                        "expandedFiles=${recordableResult.recordableFiles.files.size}; " +
                        "generatedSources=${recordableResult.registry.generatedSources.size}; " +
                        "scheduling highlighting refresh for ${pre.files.size} source files",
                )
                scheduleHighlightingRefresh(session, pre)
            } else {
                LOG.warn("Macro semantic snapshot did not match its source session for ${session.caModule.moduleDescription}")
            }
            return MacroSnapshotConstructionAttempt.COMPLETED
        } catch (cancelled: ProcessCanceledException) {
            LOG.debug("Macro semantic snapshot task canceled for ${session.caModule.moduleDescription}", cancelled)
            throw cancelled
        } catch (interrupted: InterruptedException) {
            LOG.debug(
                "Macro semantic snapshot task interrupted for ${session.caModule.moduleDescription}; " +
                    "sessionValid=${session.isValid}",
                interrupted,
            )
            Thread.currentThread().interrupt()
            return MacroSnapshotConstructionAttempt.COMPLETED
        } catch (invalidPsi: PsiInvalidElementAccessException) {
            // 逐文件读访问允许写动作在整模块构建期间替换 PSI；这是可恢复的“输入已变”，
            // 交给重试循环重新捕获 revision，而不是判为构造失败。
            LOG.debug(
                "Macro semantic snapshot PSI was invalidated during construction for " +
                    session.caModule.moduleDescription,
                invalidPsi,
            )
            return MacroSnapshotConstructionAttempt.INPUT_CHANGED
        } catch (failure: Throwable) {
            LOG.error("Failed to construct the macro semantic snapshot for ${session.caModule.moduleDescription}", failure)
            // 记录失败 revision，避免同一输入在没有变化时被反复整模块重试。
            runCatching {
                LLCfirMacroSnapshotService.getInstance(session.project)
                    .markSnapshotFailed(session.caModule, capturedRevision(session))
            }
            return MacroSnapshotConstructionAttempt.COMPLETED
        }
    }

    /** 快照发布后交由项目级 daemon 协调器合并源码文件的下一轮分析请求。 */
    private fun scheduleHighlightingRefresh(
        session: LLCfirResolvableModuleSession,
        pre: PreMacroRawBuildResult,
    ) {
        val sourceFiles = ReadAction.compute<Set<VirtualFile>, RuntimeException> {
            pre.files.mapNotNullTo(linkedSetOf()) { file ->
                (file.sourceFileIdentity as? CjFile)?.virtualFile
            }
        }
        MacroSemanticHighlightingRefreshService.getInstance(session.project)
            .scheduleRefresh(session, sourceFiles)
    }

    @OptIn(CompilerConfiguration.Internals::class)
    private fun createCompilerConfiguration(
        project: Project,
        sourceModule: CaSourceModule,
        sdk: CjSdk?,
        roots: ModuleRoots,
    ): CompilerConfiguration {
        val usableSdk = sdk?.takeIf(CjSdk::isValid)
        val configuration = CompilerConfiguration().apply {
            languageVersionSettings = sourceModule.languageVersionSettings
            targetPlatform = sourceModule.targetPlatform
            moduleName = sourceModule.name
            useLightTree = false
            macroConstructionMode = MacroConstructionService.Mode.DEGRADED
            macroSdkHome = usableSdk?.homePath?.toString().orEmpty()
            macroCompilerEnvironment = usableSdk?.getEnvironment().orEmpty()
            macroExpansionDemandAutoCompilationEnabled = usableSdk != null
            macroCompilationCacheContext = MacroCompilationCacheContext(
                targetPlatform = sourceModule.targetPlatform,
                runtimeLoaderEnvironmentFingerprint = usableSdk?.let { "${it.id}@${it.homePath}" }.orEmpty(),
            )

            roots.sourceRoots.forEach { addCangJieSourceRoot(it) }
            roots.classpathRoots.forEach { addClasspathRoot(it) }

            if (usableSdk != null) {
                addClasspathRoot(usableSdk.stdlibPath.toString())
                macroPackageCompilationOrchestrator = ExternalCjcMacroPackageCompilationOrchestrator(
                    commandRunner = IntelliJMacroCompilerCommandRunner,
                )
                macroExecutorFactory = org.cangnova.cangjie.frontend.pipeline.MacroExecutorFactory {
                    LspMacroServerMacroExecutor(
                        macroServerPath = usableSdk.getExecutable("LSPMacroServer", "tools", "bin").toString(),
                        // 上游要求传 SDK 根目录而非 tools/bin：官方 LSPMacroServer 从
                        // <sdkHome>/runtime/lib/<platform> 解析运行时库，传 tools/bin 会启动崩溃。
                        sdkHome = usableSdk.homePath.toString(),
                        processEnvironment = usableSdk.getEnvironment(),
                    )
                }
            }
        }
        return configuration
    }

    private fun collectRoots(sourceModule: CaSourceModule): ModuleRoots {
        val visited = Collections.newSetFromMap(IdentityHashMap<CaModule, Boolean>())
        val pending = ArrayDeque<CaModule>().apply { add(sourceModule) }
        val sourceRoots = linkedSetOf<String>()
        val classpathRoots = linkedSetOf<String>()

        while (pending.isNotEmpty()) {
            val module = pending.removeFirst()
            if (!visited.add(module)) continue

            when (module) {
                is CaSourceModule -> module.psiRoots.mapNotNull { it.virtualFile }
                    .filter { it.isValid }
                    .mapTo(sourceRoots) { it.path }

                is CaLibraryModule -> module.binaryRoots.mapNotNull { it.virtualFile }
                    .filter { it.isValid }
                    .mapTo(classpathRoots) { virtualFile ->
                        if (virtualFile.isDirectory) virtualFile.path else virtualFile.parent?.path ?: virtualFile.path
                    }
            }

            pending.addAll(module.allDirectDependencies)
        }

        return ModuleRoots(sourceRoots.toList(), classpathRoots.toList())
    }

    /** 记录快照输入依赖的 PSI / 根目录 / 编译设置 / SDK 版本，用于判定构建期间输入是否变化。 */
    private fun capturedRevision(session: LLCfirResolvableModuleSession): MacroSemanticSnapshotInputRevision =
        MacroSemanticSnapshotInputRevision(
            psiModificationCount = PsiModificationTracker.getInstance(session.project).modificationCount,
            projectRootModificationCount = ProjectRootManager.getInstance(session.project).modificationCount,
            compilerSettingsModificationCount = CangJieCompilerSettingsTracker
                .getInstance(session.project)
                .modificationCount,
            projectSdkId = CjProjectSdkConfig.getInstance(session.project).getProjectSdk()?.id,
        )

    private data class CapturedInput(
        val roots: ModuleRoots,
        val sdk: CjSdk?,
        val revision: MacroSemanticSnapshotInputRevision,
    ) {
        fun isCurrent(session: LLCfirResolvableModuleSession): Boolean {
            if (!session.isValid || session.project.isDisposed) return false
            return revision.matches(
                psiModificationCount = PsiModificationTracker.getInstance(session.project).modificationCount,
                projectRootModificationCount = ProjectRootManager.getInstance(session.project).modificationCount,
                compilerSettingsModificationCount = CangJieCompilerSettingsTracker
                    .getInstance(session.project)
                    .modificationCount,
                projectSdkId = CjProjectSdkConfig.getInstance(session.project).getProjectSdk()?.id,
            )
        }
    }

    private data class ModuleRoots(
        val sourceRoots: List<String>,
        val classpathRoots: List<String>,
    )

    private companion object {
        private const val INPUT_STABILIZATION_DELAY_MILLIS = 250L
        val LOG: Logger = Logger.getInstance(LLCfirMacroSessionConfigurator::class.java)
    }
}

internal enum class MacroSnapshotConstructionAttempt {
    COMPLETED,
    INPUT_CHANGED,
}

/** 输入在后台构造期间变化时，等待短暂稳定后重新捕获同一 session 的最新 PSI。 */
internal fun runMacroSemanticSnapshotConstructionUntilStable(
    shouldContinue: () -> Boolean,
    waitForInputStabilization: () -> Unit,
    attempt: () -> MacroSnapshotConstructionAttempt,
) {
    while (shouldContinue()) {
        when (attempt()) {
            MacroSnapshotConstructionAttempt.COMPLETED -> return
            MacroSnapshotConstructionAttempt.INPUT_CHANGED -> waitForInputStabilization()
        }
    }
}

/** PSI、编译设置和 SDK 均未变化时，后台宏构造结果才可发布。 */
internal data class MacroSemanticSnapshotInputRevision(
    val psiModificationCount: Long,
    val projectRootModificationCount: Long,
    val compilerSettingsModificationCount: Long,
    val projectSdkId: String?,
) {
    fun matches(
        psiModificationCount: Long,
        projectRootModificationCount: Long,
        compilerSettingsModificationCount: Long,
        projectSdkId: String?,
    ): Boolean = this.psiModificationCount == psiModificationCount &&
        this.projectRootModificationCount == projectRootModificationCount &&
        this.compilerSettingsModificationCount == compilerSettingsModificationCount &&
        this.projectSdkId == projectSdkId
}

/** 将 PSI parser、stable splice 和 PSI source 快照读取限制在短 IntelliJ 读访问中。 */
private object IntelliJMacroConstructionReadAccess : MacroConstructionReadAccess {
    override fun <T> compute(action: () -> T): T = ReadAction.compute<T, RuntimeException> { action() }
}
