package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.util.PsiModificationTracker
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionEnvironment
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionService
import org.cangnova.cangjie.config.CompilerConfiguration
import org.cangnova.cangjie.config.addCangJieSourceRoot
import org.cangnova.cangjie.config.addClasspathRoot
import org.cangnova.cangjie.config.languageVersionSettings
import org.cangnova.cangjie.config.moduleName
import org.cangnova.cangjie.config.targetPlatform
import org.cangnova.cangjie.config.useLightTree
import org.cangnova.cangjie.frontend.pipeline.ExternalCjcMacroPackageCompilationOrchestrator
import org.cangnova.cangjie.frontend.pipeline.FrontendMacroSemanticExpansionEngine
import org.cangnova.cangjie.frontend.pipeline.MacroCompilationCacheContext
import org.cangnova.cangjie.frontend.pipeline.installDefaultMacroFragmentParserFactory
import org.cangnova.cangjie.frontend.pipeline.macroCompilationCacheContext
import org.cangnova.cangjie.frontend.pipeline.macroCompilerEnvironment
import org.cangnova.cangjie.frontend.pipeline.macroConstructionMode
import org.cangnova.cangjie.frontend.pipeline.macroConstructionReadAccess
import org.cangnova.cangjie.frontend.pipeline.macroExecutorFactory
import org.cangnova.cangjie.frontend.pipeline.macroExpansionDemandAutoCompilationEnabled
import org.cangnova.cangjie.frontend.pipeline.macroPackageCompilationOrchestrator
import org.cangnova.cangjie.frontend.pipeline.macroSdkHome
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.CangJieCompilerSettingsTracker
import org.cangnova.cangjie.macro.compiler.IntelliJMacroCompilerCommandRunner
import org.cangnova.cangjie.macro.service.MacroExpansionSettings
import org.cangnova.cangjie.macro.expansion.MacroConstructionReadAccess
import org.cangnova.cangjie.macro.expansion.MacroExpansionBarrier
import org.cangnova.cangjie.macro.expansion.MacroExpansionOutcome
import org.cangnova.cangjie.macro.expansion.MacroExpansionRevision
import org.cangnova.cangjie.macro.expansion.MacroSemanticExpansionEngine
import org.cangnova.cangjie.macro.expansion.ModuleRoots
import org.cangnova.cangjie.macro.expansion.SdkHandle
import org.cangnova.cangjie.macro.process.LspMacroServerMacroExecutor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.util.Collections
import java.util.IdentityHashMap

/**
 * IntelliJ 宿主的宏语义展开环境适配器。
 *
 * 只提供"值的来源"、写屏障与收尾回调；调度、revision 比较、失效与发布决策全部位于
 * `analysis:macro-expansion`。构造失败 / 取消时由 [onAbandoned] 结束高亮刷新屏障，
 * 使等待快照的分析流程不会被永久阻塞。
 */
internal class IntelliJMacroSemanticExpansionEnvironment(private val project: Project) :
    MacroSemanticExpansionEnvironment {

    override fun sdk(module: CaSourceModule): SdkHandle? {
        val usableSdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()?.takeIf(CjSdk::isValid) ?: return null
        return SdkHandle(
            id = usableSdk.id,
            homePath = usableSdk.homePath.toString(),
            environment = usableSdk.getEnvironment(),
            stdlibPath = usableSdk.stdlibPath.toString(),
            macroServerPath = usableSdk.getExecutable("LSPMacroServer", "tools", "bin").toString(),
        )
    }

    override fun roots(module: CaSourceModule): ModuleRoots = collectRoots(module)

    override fun revision(module: CaSourceModule): MacroExpansionRevision {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
        return MacroExpansionRevision(
            moduleKey = module.moduleDescription,
            psiModificationCount = PsiModificationTracker.getInstance(project).modificationCount,
            projectRootModificationCount = ProjectRootManager.getInstance(project).modificationCount,
            compilerSettingsModificationCount = CangJieCompilerSettingsTracker.getInstance(project).modificationCount,
            sdkKey = sdk?.id,
        )
    }

    override fun readAccess(): MacroConstructionReadAccess = IntelliJMacroConstructionReadAccess

    override fun barrier(): MacroExpansionBarrier = IntelliJMacroExpansionBarrier(project)

    override fun compilerConfiguration(
        module: CaSourceModule,
        roots: ModuleRoots,
        sdk: SdkHandle?,
    ): CompilerConfiguration = createCompilerConfiguration(module, roots, sdk)

    override fun installFragmentParser(module: CaSourceModule, configuration: CompilerConfiguration) {
        configuration.installDefaultMacroFragmentParserFactory(project)
    }

    override fun engine(): MacroSemanticExpansionEngine = engine

    override fun onConstructionStarted(session: LLCfirResolvableModuleSession) {
        // 当前没有额外的构造期宿主状态需要初始化；保留钩子供遥测 / 调试接线。
    }

    override fun onPublished(session: LLCfirResolvableModuleSession, files: Set<VirtualFile>) {
        val refreshService = MacroSemanticHighlightingRefreshService.getInstance(project)
        try {
            // 空集合表示复用了其他会话已发布的快照：不需要重启 daemon，但仍要结束本轮刷新屏障。
            refreshService.scheduleRefresh(session, files)
        } finally {
            // 与旧宿主路径一致：无论刷新调度是否成功，都必须结束构造屏障，避免等待者永久阻塞。
            refreshService.finishConstruction(session)
        }
    }

    override fun onAbandoned(session: LLCfirResolvableModuleSession, outcome: MacroExpansionOutcome) {
        val refresh = MacroSemanticHighlightingRefreshService.getInstance(project)
        try {
            if (session.isValid && !project.isDisposed &&
                (outcome == MacroExpansionOutcome.FAILED || outcome == MacroExpansionOutcome.NO_MACRO_SURFACE)
            ) {
                val files = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFiles
                val owned = com.intellij.openapi.application.ReadAction.compute<List<VirtualFile>, RuntimeException> {
                    files.filter { it.extension == "cj" && session.caModule.contentScope.contains(it) }
                }
                refresh.scheduleRefresh(session, owned)
            }
        } finally { refresh.finishConstruction(session) }
    }

    /**
     * 把 SDK 句柄重新解析为工具链对象。
     *
     * Analysis 层只持有宿主无关的 [SdkHandle]；真正的 `CjSdk`（`getExecutable` 等）
     * 由宿主在装配编译器配置时按 `id` 重新取得，避免把工具链类型泄漏进 analysis。
     */
    private fun resolveSdk(handle: SdkHandle?): CjSdk? {
        if (handle == null) return null
        return CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?.takeIf { it.isValid && it.id == handle.id }
    }

    @OptIn(CompilerConfiguration.Internals::class)
    private fun createCompilerConfiguration(
        sourceModule: CaSourceModule,
        roots: ModuleRoots,
        sdk: SdkHandle?,
    ): CompilerConfiguration {
        val usableSdk = resolveSdk(sdk)
        val configuration = CompilerConfiguration().apply {
            languageVersionSettings = sourceModule.languageVersionSettings
            targetPlatform = sourceModule.targetPlatform
            moduleName = sourceModule.name
            useLightTree = false
            macroConstructionMode = MacroConstructionService.Mode.DEGRADED
            // 与旧路径一致：只有可用 SDK 才写入宏 SDK 根目录与执行器环境。
            macroSdkHome = if (usableSdk != null) sdk?.homePath.orEmpty() else ""
            macroCompilerEnvironment = if (usableSdk != null) sdk?.environment.orEmpty() else emptyMap()
            // SDK 只证明工具链可用；源码构建必须由项目明确许可，普通诊断默认仅执行已有产物。
            macroExpansionDemandAutoCompilationEnabled = usableSdk != null && MacroExpansionSettings.getInstance(project).autoCompileMacroSource
            macroCompilationCacheContext = MacroCompilationCacheContext(
                targetPlatform = sourceModule.targetPlatform,
                runtimeLoaderEnvironmentFingerprint = sdk?.let { "${it.id}@${it.homePath}" }.orEmpty(),
            )

            roots.sourceRoots.forEach { addCangJieSourceRoot(it) }
            roots.classpathRoots.forEach { addClasspathRoot(it) }

            if (usableSdk != null) {
                val selectedSdk = checkNotNull(sdk)
                // 标准库与宏服务是 SDK 快照中独立的可选能力，按各自的路径注册。
                selectedSdk.stdlibPath?.let { addClasspathRoot(it) }
                macroPackageCompilationOrchestrator = ExternalCjcMacroPackageCompilationOrchestrator(
                    commandRunner = IntelliJMacroCompilerCommandRunner,
                )
                selectedSdk.macroServerPath?.let { serverPath ->
                    macroExecutorFactory = org.cangnova.cangjie.frontend.pipeline.MacroExecutorFactory {
                        LspMacroServerMacroExecutor(
                            macroServerPath = serverPath,
                            // 官方服务端需要 SDK 根目录下的 runtime/lib；传 tools/bin 会启动即崩溃。
                            sdkHome = selectedSdk.homePath,
                            processEnvironment = selectedSdk.environment,
                        )
                    }
                }
            }
        }

        // 构造期 PSI 短读访问：fragment reparse、stable splice 与 source 快照哈希分别进入读访问。
        configuration.macroConstructionReadAccess = readAccess()
        return configuration
    }

    /** 收集当前模块及其直接依赖的源码根 / classpath 根。 */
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

    private val engine: MacroSemanticExpansionEngine by lazy { FrontendMacroSemanticExpansionEngine() }

    /** IDE 写屏障：等待已有分析读者退出后，在写访问内原子切换语义视图与关联缓存。 */
    private class IntelliJMacroExpansionBarrier(private val project: Project) : MacroExpansionBarrier {
        override fun <T> publish(block: () -> T): T? {
            if (project.isDisposed) return null
            var result: T? = null
            ApplicationManager.getApplication().invokeAndWait(
                Runnable {
                    if (project.isDisposed) return@Runnable
                    result = WriteAction.compute<T?, RuntimeException> { block() }
                },
                ModalityState.defaultModalityState(),
            )
            return result
        }
    }
}

/** 把 PSI parser、stable splice 和 PSI source 快照读取限制在短 IntelliJ 读访问中。 */
private object IntelliJMacroConstructionReadAccess : MacroConstructionReadAccess {
    override fun <T> compute(action: () -> T): T = ReadAction.compute<T, RuntimeException> { action() }
}
