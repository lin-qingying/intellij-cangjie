package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.concurrency.AppExecutorUtil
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
import org.cangnova.cangjie.cfir.resolve.providers.macro.bindMacroImports
import org.cangnova.cangjie.cfir.resolve.providers.macro.buildMacroSymbolIndex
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
import org.cangnova.cangjie.frontend.pipeline.prepareMacroArtifactDefinitionsForExpansion
import org.cangnova.cangjie.macro.process.LspMacroServerMacroExecutor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.util.Collections
import java.util.IdentityHashMap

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

        val task = AppExecutorUtil.getAppExecutorService().submit {
            runConstruction(resolvableSession, sourceModule)
        }
        Disposer.register(session.requestDisposable(), Disposable { task.cancel(true) })
    }

    private fun runConstruction(session: LLCfirResolvableModuleSession, sourceModule: CaSourceModule) {
        try {
            val capturedInput = ReadAction.compute<CapturedInput?, RuntimeException> {
                if (!session.isValid || session.project.isDisposed) return@compute null
                val pre = session.buildPreMacroRawBuildResultForModule() ?: run {
                    LOG.warn(
                        "Macro semantic snapshot input is unavailable for ${session.caModule.moduleDescription}: " +
                            "the source module has no complete pre-macro raw CFIR input",
                    )
                    return@compute null
                }
                val sdk = CjProjectSdkConfig.getInstance(session.project).getProjectSdk()
                CapturedInput(
                    pre = pre,
                    roots = collectRoots(sourceModule),
                    sdk = sdk,
                    revision = MacroSemanticSnapshotInputRevision(
                        psiModificationCount = PsiModificationTracker.getInstance(session.project).modificationCount,
                        compilerSettingsModificationCount = CangJieCompilerSettingsTracker
                            .getInstance(session.project)
                            .modificationCount,
                        projectSdkId = sdk?.id,
                    ),
                )
            } ?: run {
                LOG.warn("Macro semantic snapshot input capture was canceled for ${session.caModule.moduleDescription}")
                return
            }

            if (!capturedInput.isCurrent(session) || Thread.currentThread().isInterrupted) {
                LOG.warn("Macro semantic snapshot input changed before preparation for ${session.caModule.moduleDescription}")
                return
            }

            val compilerConfiguration = createCompilerConfiguration(
                project = session.project,
                sourceModule = sourceModule,
                sdk = capturedInput.sdk,
                roots = capturedInput.roots,
            )
            compilerConfiguration.installDefaultMacroFragmentParserFactory(session.project)
            compilerConfiguration.macroConstructionReadAccess = IntelliJMacroConstructionReadAccess
            session.ensureAnnotationMetadataRegistry()

            val pre = capturedInput.pre
            val classification = MacroDemandClassification.create(pre)
            session.register(MacroDemandClassification::class, classification)

            // 宏源码编译和 artifact 校验必须留在后台，不持有 PSI 读锁。
            val artifactPreparation = prepareMacroArtifactDefinitionsForExpansion(
                configuration = compilerConfiguration,
                classifications = listOf(classification),
            )
            if (!capturedInput.isCurrent(session) || Thread.currentThread().isInterrupted) {
                LOG.warn("Macro semantic snapshot input changed during artifact preparation for ${session.caModule.moduleDescription}")
                return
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

            val successfulResult = result as? MacroConstructionResult.Success ?: run {
                val details = result.registry.diagnostics.joinToString(separator = "; ") { diagnostic ->
                    "${diagnostic.severity}/${diagnostic.kind}: ${diagnostic.message}"
                }
                LOG.warn(
                    "Macro semantic snapshot was not published for ${session.caModule.moduleDescription}: " +
                        "${result::class.simpleName}${details.takeIf(String::isNotBlank)?.let { "; $it" }.orEmpty()}",
                )
                return
            }
            ReadAction.compute<Boolean, RuntimeException> {
                if (!capturedInput.isCurrent(session)) {
                    LOG.warn("Macro semantic snapshot input changed before publication for ${session.caModule.moduleDescription}")
                    return@compute false
                }
                session.publishMacroSemanticSnapshot(pre, successfulResult).also { published ->
                    if (!published) {
                        LOG.warn("Macro semantic snapshot did not match its source session for ${session.caModule.moduleDescription}")
                    }
                }
            }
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
        } catch (failure: Throwable) {
            LOG.error("Failed to construct the macro semantic snapshot for ${session.caModule.moduleDescription}", failure)
        }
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
            macroExpansionDemandAutoCompilationEnabled = usableSdk != null
            macroCompilationCacheContext = MacroCompilationCacheContext(
                targetPlatform = sourceModule.targetPlatform,
                runtimeLoaderEnvironmentFingerprint = usableSdk?.id.orEmpty(),
            )

            roots.sourceRoots.forEach { addCangJieSourceRoot(it) }
            roots.classpathRoots.forEach { addClasspathRoot(it) }

            if (usableSdk != null) {
                addClasspathRoot(usableSdk.stdlibPath.toString())
                macroPackageCompilationOrchestrator = ExternalCjcMacroPackageCompilationOrchestrator()
                macroExecutorFactory = org.cangnova.cangjie.frontend.pipeline.MacroExecutorFactory {
                    LspMacroServerMacroExecutor(
                        usableSdk.getExecutable("LSPMacroServer", "tools", "bin").toString(),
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

    private data class CapturedInput(
        val pre: org.cangnova.cangjie.cfir.resolve.providers.macro.PreMacroRawBuildResult,
        val roots: ModuleRoots,
        val sdk: CjSdk?,
        val revision: MacroSemanticSnapshotInputRevision,
    ) {
        fun isCurrent(session: LLCfirResolvableModuleSession): Boolean {
            if (!session.isValid || session.project.isDisposed) return false
            return revision.matches(
                psiModificationCount = PsiModificationTracker.getInstance(session.project).modificationCount,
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
        val LOG: Logger = Logger.getInstance(LLCfirMacroSessionConfigurator::class.java)
    }
}

/** PSI、编译设置和 SDK 均未变化时，后台宏构造结果才可发布。 */
internal data class MacroSemanticSnapshotInputRevision(
    val psiModificationCount: Long,
    val compilerSettingsModificationCount: Long,
    val projectSdkId: String?,
) {
    fun matches(
        psiModificationCount: Long,
        compilerSettingsModificationCount: Long,
        projectSdkId: String?,
    ): Boolean = this.psiModificationCount == psiModificationCount &&
        this.compilerSettingsModificationCount == compilerSettingsModificationCount &&
        this.projectSdkId == projectSdkId
}

/** 将 PSI parser、stable splice 和 PSI source 快照读取限制在短 IntelliJ 读访问中。 */
private object IntelliJMacroConstructionReadAccess : MacroConstructionReadAccess {
    override fun <T> compute(action: () -> T): T = ReadAction.compute<T, RuntimeException> { action() }
}
