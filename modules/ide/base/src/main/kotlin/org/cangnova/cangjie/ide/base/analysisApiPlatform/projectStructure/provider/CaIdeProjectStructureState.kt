@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
)

package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsImportedEntitySource
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleDependencyItem
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.storage.EntityChange
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.containers.ContainerUtil
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.LibraryBridge
import org.cangnova.cangjie.analysis.api.impl.base.projectStructure.CaBaseResolutionScopeProvider
import org.cangnova.cangjie.analysis.api.platform.analysisMessageBus
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalSourceModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEventListener
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.publishGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.publishGlobalSourceModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaDanglingFileModuleImpl
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaProjectStructureSnapshot
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaResolutionScope
import org.cangnova.cangjie.analysis.api.projectStructure.CaDanglingFileResolutionMode
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaNotUnderContentRootModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.api.session.CaSessionProvider
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider
import org.cangnova.cangjie.config.CangJieSourceRootTypes
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.CaIdeBuiltinsModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.CaIdeLibraryFallbackDependenciesModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.CaIdeMutableModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.CaIdeNotUnderContentRootModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.library.CaIdeLibraryModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.librarySource.CaIdeLibrarySourceModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.source.CaIdeSourceModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.source.CaIdeSourceModuleBase
import org.cangnova.cangjie.lang.declarations.CangJieBuiltInFileType
import org.cangnova.cangjie.platform.CangJiePlatforms
import org.cangnova.cangjie.platform.TargetPlatform
import org.cangnova.cangjie.psi.CjCodeFragment
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * IDE 平台的统一项目结构状态源。
 *
 * 这里不再把 IntelliJ 项目压扁成“source root + library”的简化模型，而是显式维护
 * Analysis API 需要的完整模块族：
 * 1. 项目源码模块
 * 2. 库二进制模块
 * 3. 库源码模块
 * 4. 游离文件模块
 * 5. 不在内容根下的临时模块
 * 6. fallback / builtins 这类依赖边界模块
 *
 * 这样 low-level CFIR、session cache、权限服务和平台失效策略才能围绕同一张模块图工作，
 * 不再在各层重复推导 use-site module 和依赖边界。
 */
class CaIdeProjectStructureState(
    private val project: Project,
    coroutineScope: CoroutineScope,
) : Disposable {
    private val psiManager = PsiManager.getInstance(project)
    private val projectFileIndex = ProjectFileIndex.getInstance(project)
    private val projectRootManager = ProjectRootManager.getInstance(project)
    private val cache = project.getService(CaIdeProjectStructureProviderCache::class.java)
    private val LOG = logger<CaIdeProjectStructureState>()

    private val explicitGlobalInvalidationCount = AtomicLong(0)
    private val explicitModuleInvalidationCounts = ConcurrentHashMap<CaModule, AtomicLong>()
    // 同名代码片段拥有独立 PSI 身份；弱键与软值避免长期保留一次性分析片段。
    private val danglingFileModules = ContainerUtil.createConcurrentWeakKeySoftValueMap<CjFile, CaDanglingFileModuleImpl>()
    // 新发现的游离/外部文件只改变模块枚举，不改变已有源码的 Analysis token / 宏输入。
    private val specialModuleDiscoveryCount = AtomicLong(0)
    private val outsideContentModulesByPath = ConcurrentHashMap<String, CaIdeNotUnderContentRootModule>()
    @Volatile
    private var cachedSnapshotState: CachedSnapshotState? = null
    private val snapshotLock = ReentrantLock()
    private val resolutionScopeProvider = CaBaseResolutionScopeProvider()

    init {
        project.analysisMessageBus.connect(this).subscribe(
            KotlinModificationEvent.TOPIC,
            KotlinModificationEventListener(::handleModificationEvent),
        )
        // 冷启动阶段 JPS/DelayedProjectSynchronizer 可能在不经过 CjWorkspaceModelSync 的情况下修改
        // WorkspaceModel，且 dumb mode 期间（例如宏展开预分析）构建的 LLSession 可能缓存残缺符号表。
        // 统一将外部 WorkspaceModel 变更与退出 dumb mode 桥接到 Analysis API 失效事件，并重启代码分析。
        val projectBus = project.messageBus.connect(this)
        // 公开事件流会重放订阅前的最后一次变更。当前快照已经包含这段历史，不能再次失效基于它
        // 创建的 Analysis session；先沿事件链对齐订阅基线，再处理基线之后的真实变更。
        // 立即订阅保留冷启动期间的新更新；生命周期由平台注入的作用域管理。
        val initialWorkspaceSnapshot = project.workspaceModel.currentSnapshot
        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var initialSnapshotReached = false
            project.workspaceModel.eventLog.collect { event ->
                if (!initialSnapshotReached) {
                    if (event.storageAfter === initialWorkspaceSnapshot) {
                        initialSnapshotReached = true
                        return@collect
                    }
                    // 发射协程可能仍在传递更早的历史；基线快照覆盖了这些变更。
                    if (event.storageBefore !== initialWorkspaceSnapshot) return@collect
                    initialSnapshotReached = true
                }
                handleWorkspaceModelChanged(event)
            }
        }
        projectBus.subscribe(
            DumbService.DUMB_MODE,
            object : DumbService.DumbModeListener {
                override fun exitDumbMode() {
                    handleExitDumbMode()
                }
            },
        )
    }

    val allModules: List<CaModule>
        get() = snapshot.allModules

    val resolvableModules: List<CaModule>
        get() = snapshot.allResolvableModules

    val sourceLikeModules: List<CaModule>
        get() = snapshot.allSourceLikeModules

    val allSourceFiles: List<PsiFileSystemItem>
        get() = snapshot.allSourceFiles

    val snapshot: CaProjectStructureSnapshot
        get() = getOrBuildSnapshot()

    val modificationCount: Long
        get() = PsiModificationTracker.getInstance(project).modificationCount + explicitGlobalInvalidationCount.get()

    /**
     * 仅跟踪项目结构（模块/依赖/根/VFS 结构/显式结构失效）的修改计数。
     *
     * 与 [modificationCount] 解耦：普通源码编辑只推进 `PsiModificationTracker`，
     * 不应触发整张模块图快照、`cachedCaModule` 与反向依赖索引的重建。
     */
    val structureModificationCount: Long
        get() = ProjectRootModificationTracker.getInstance(project).modificationCount +
            VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS.modificationCount +
            explicitGlobalInvalidationCount.get()

    fun getImplementingModules(module: CaModule): List<CaModule> {
        return snapshot.allModules.filter { module in it.directDependsOnDependencies }
    }

    fun getNotUnderContentRootModule(project: Project): CaNotUnderContentRootModule {
        return outsideContentModulesByPath.values.firstOrNull() ?: emptyOutsideContentRootModule(project)
    }

    internal fun resolveCandidate(candidate: CaModuleCandidate): CaModule = when (candidate) {
        is CaModuleCandidate.FixedModule -> candidate.module
        is CaModuleCandidate.SourceRoot -> sourceModuleFor(candidate.root)
        is CaModuleCandidate.LibraryBinaryFile -> libraryBinaryModuleFor(candidate.file)
        is CaModuleCandidate.LibrarySourceFile -> librarySourceModuleFor(candidate.file)
        is CaModuleCandidate.NotUnderContentRoot -> outsideContentModuleFor(candidate.item)
    }

    internal fun getBuiltinsModule(targetPlatform: TargetPlatform = CangJiePlatforms.defaultCangJiePlatform): CaIdeBuiltinsModule =
        cache.getBuiltinsModule(targetPlatform)

    internal fun getBuiltinsModules(): List<CaIdeBuiltinsModule> =
        snapshot.allModules.filterIsInstance<CaIdeBuiltinsModule>()

    internal fun getLibraryBinaryModule(libraryId: LibraryId): CaIdeLibraryModule {
        return getLibraryBinaryModuleOrNull(libraryId)
            ?: error("无法按 workspace library id `${libraryId.presentableName}` 恢复 LibraryEntity。")
    }

    private fun getLibraryBinaryModuleOrNull(libraryId: LibraryId): CaIdeLibraryModule? {
        val snapshot = project.workspaceModel.currentSnapshot
        val libraryEntity = libraryId.resolve(snapshot)
        if (libraryEntity == null) {
            cache.removeLibraryBinaryModule(libraryId)
            return null
        }

        val compiledRootEntities = libraryEntity.roots
            .filter { root -> root.type == LibraryRootTypeId.COMPILED }
        val binaryRoots = compiledRootEntities
            .mapNotNull { root -> root.url.virtualFile }
            .mapNotNull(::toPsiFileSystemItem)
        val hasSourceRoots = libraryEntity.roots.any { root -> root.type == LibraryRootTypeId.SOURCES }

        // 库实体在 workspace model 里存在、但 COMPILED 根解析不出 VirtualFile，是一个可恢复的中间态：
        // VFS 对尚未加载完成、路径刚被替换或正处于 refresh 竞态的路径都会返回 null，而 workspace model
        // 同步与 VFS 加载本来就是两条独立的链。此处按“没有这个库”降级（调用方本就以 null 收口），
        // 而不是抛异常打断整个文件的 highlighting；下一次快照重建会重新尝试解析。
        // 判定放在缓存之前，避免把退化结果写进缓存后不再重试。
        if (binaryRoots.isEmpty() && compiledRootEntities.isNotEmpty()) {
            LOG.warn(
                "库 `${libraryEntity.name}` 没有可用的二进制根，本轮不作为分析依赖；" +
                    "COMPILED 根共 ${compiledRootEntities.size} 个。",
            )
            return null
        }

        // 纯源码库（中心仓/Path 源码依赖）：没有任何 COMPILED 根声明时，按分析 API 契约
        // 仍然构造库模块 —— `CaLibraryModule.binaryRoots` 默认空且允许为空，
        // 而 `CaLibrarySourceModule` 要求配对库模块。该库模块不贡献二进制包，
        // 由源码孪生在依赖图中承担解析职责（见 addLibraryDependency）。
        if (binaryRoots.isEmpty() && !hasSourceRoots) {
            LOG.warn("库 `${libraryEntity.name}` 既无二进制根也无源码根，本轮跳过。")
            return null
        }

        val libraryModule = cache.cachedLibraryBinaryModule(libraryId) {
            CaIdeLibraryModule(
                project = project,
                entityId = libraryId,
                libraryName = libraryEntity.name,
                binaryRoots = binaryRoots,
            )
        }
        refreshLibraryModuleDependencies(libraryModule, currentSnapshotStamp())
        return libraryModule
    }

    internal fun getOpenapiLibrary(libraryId: LibraryId): Library? {
        val snapshot = project.workspaceModel.currentSnapshot
        val libraryEntity = libraryId.resolve(snapshot) ?: return null
        return libraryEntity.findOpenapiLibraryBridge(snapshot, project)
    }

    internal fun isInLibrarySource(file: VirtualFile): Boolean = projectFileIndex.isInLibrarySource(file)

    internal fun isInLibraryClasses(file: VirtualFile): Boolean = projectFileIndex.isInLibraryClasses(file)

    internal fun getSourceRootForFile(file: VirtualFile): VirtualFile? = projectFileIndex.getSourceRootForFile(file)

    internal fun isInSource(file: VirtualFile): Boolean = projectFileIndex.isInSource(file)

    internal fun getSourceModule(moduleId: ModuleId, kind: CaSourceModuleKind): CaIdeSourceModule? {
        val groupedRoots = projectRootManager.contentSourceRoots
            .filter { root ->
                val metadata = resolveSourceRootMetadata(root)
                metadata.moduleId == moduleId && metadata.kind == kind
            }
            .mapNotNull(::toPsiFileSystemItem)
        if (groupedRoots.isEmpty()) {
            return null
        }

        return sourceModuleFor(
            SourceRootMetadata(
                moduleId = moduleId,
                kind = kind,
            ),
        ).also { module ->
            refreshRegularDependencies(module, groupedRoots.map(PsiFileSystemItem::getVirtualFile), currentSnapshotStamp())
        }
    }

    private fun chooseModuleForItem(item: PsiFileSystemItem): CaModule {
        val candidates = CaIdeCandidateCollector.collectCandidates(item, this)
            .map(::resolveCandidate)
        return CaModuleChooser.chooseModule(candidates, useSiteModule = null)
            ?: getNotUnderContentRootModule(project)
    }

    fun getModuleByStableName(stableModuleName: String): CaModule? {
        return snapshot.getModuleByStableName(stableModuleName)
    }

    fun getModuleModificationCount(module: CaModule): Long {
        // 单调递增且持续叠加全局/PSI 计数，避免首次 invalidate(module) 后计数回跳并永久脱离后续变更。
        return modificationCount + (explicitModuleInvalidationCounts[module]?.get() ?: 0L)
    }

    fun getResolutionScope(module: CaModule): CaResolutionScope {
        return resolutionScopeProvider.getResolutionScope(module)
    }

    fun invalidate(modules: Set<CaModule>) {
        if (modules.isEmpty()) return

        explicitGlobalInvalidationCount.incrementAndGet()
        modules.forEach { module ->
            explicitModuleInvalidationCounts.computeIfAbsent(module) { AtomicLong(0) }.incrementAndGet()
        }

        val delegatedInvalidationService =
            project.getService(CaSessionProvider::class.java) as? org.cangnova.cangjie.analysis.api.platform.modification.CaSessionInvalidationService
        if (delegatedInvalidationService != null) {
            delegatedInvalidationService.invalidate(modules)
        }
    }

    /**
     * 仅提升全局 project-structure 修改计数。
     *
     * 由全局模块状态、全局源码模块状态和模块状态 Analysis API 事件触发，
     * 使缓存快照与事件发布后的 workspace model 保持一致。
     */
    fun invalidateGlobal() {
        explicitGlobalInvalidationCount.incrementAndGet()
    }

    private fun handleModificationEvent(event: KotlinModificationEvent) {
        when (event) {
            is KotlinModuleStateModificationEvent,
            KotlinGlobalModuleStateModificationEvent,
            KotlinGlobalSourceModuleStateModificationEvent,
                -> invalidateGlobal()

            else -> Unit
        }
    }

    /**
     * 将非 `CjWorkspaceModelSync` 发起的外部 WorkspaceModel 变更桥接为 Analysis API 失效事件。
     *
     * `CjWorkspaceModelSync` 自己会精确发布库/源码模块失效事件，此处跳过其管理的实体源，
     * 避免重复失效；对 JPS / DelayedProjectSynchronizer / 用户手动调整模块或库配置则立即清缓存并重跑分析。
     */
    private fun handleWorkspaceModelChanged(event: VersionedStorageChange) {
        if (project.isDisposed) return
        val hasExternalLibraryChange = event.getChanges(LibraryEntity::class.java).any(::isExternalWorkspaceChange)
        val hasExternalSourceStructureChange =
            event.getChanges(ModuleEntity::class.java).any(::isExternalWorkspaceChange) ||
                event.getChanges(ContentRootEntity::class.java).any(::isExternalWorkspaceChange) ||
                event.getChanges(SourceRootEntity::class.java).any(::isExternalWorkspaceChange)
        if (!hasExternalLibraryChange && !hasExternalSourceStructureChange) {
            return
        }

        val publish: () -> Unit = {
            if (!project.isDisposed) {
                if (hasExternalLibraryChange) {
                    project.publishGlobalModuleStateModificationEvent()
                } else {
                    project.publishGlobalSourceModuleStateModificationEvent()
                }
                DaemonCodeAnalyzer.getInstance(project).restart()
            }
        }
        if (ApplicationManager.getApplication().isWriteAccessAllowed) {
            publish()
        } else {
            ApplicationManager.getApplication().invokeLater(
                { runWriteAction(publish) },
                project.disposed,
            )
        }
    }

    /**
     * 退出 dumb mode 后失效全局模块分析会话（含项目源码模块、纯源码库 `CaLibrarySourceModule` 与二进制库）并重启代码分析。
     *
     * 冷启动阶段索引重建（如 `Stubs` 升级或全量扫描）可能出现在首次假 smart mode 之后，
     * 预索引窗口内创建的 `CaLibrarySourceModule`（例如 `stdx`）session 会把空索引查找结果负缓存下来；
     * 若仅发布 `KotlinGlobalSourceModuleStateModificationEvent`，`LLCfirSessionCacheStorageInvalidator` 与
     * `CaIdeProjectStructureProviderCache` 会跳过库/库源码模块，导致依赖符号持续报未解析直到手动刷新项目。
     */
    private fun handleExitDumbMode() {
        if (project.isDisposed) return
        ApplicationManager.getApplication().invokeLater(
            {
                if (project.isDisposed || DumbService.isDumb(project)) return@invokeLater
                runWriteAction {
                    if (!project.isDisposed && !DumbService.isDumb(project)) {
                        project.publishGlobalModuleStateModificationEvent()
                    }
                }
                if (!project.isDisposed) {
                    DaemonCodeAnalyzer.getInstance(project).restart()
                }
            },
            project.disposed,
        )
    }

    private fun <T : WorkspaceEntity> isExternalWorkspaceChange(change: EntityChange<T>): Boolean {
        val entitySource: EntitySource? = change.newEntity?.entitySource ?: change.oldEntity?.entitySource
        return entitySource !is JpsImportedEntitySource ||
            entitySource.externalSystemId != CANGJIE_WORKSPACE_EXTERNAL_SYSTEM_ID
    }

    /**
     * IDE 平台统一构造当前模块图快照。
     *
     * 这里显式把“模块图枚举”“源码视图枚举”“可解析模块过滤”绑定到同一轮结构收集，
     * 避免不同属性访问时各自重建出不一致的中间结果。
     */
    private fun buildSnapshot(): CaProjectStructureSnapshot {
        val workspaceSnapshot = project.workspaceModel.currentSnapshot
        cache.removeInvalidEntries(workspaceSnapshot)
        compiledArtifactCache.keys.removeIf { libraryId -> libraryId.resolve(workspaceSnapshot) == null }
        outsideContentModulesByPath.entries.removeIf { (_, module) -> !module.item.isValid }

        val snapshotStamp = currentSnapshotStamp()
        val sourceEntries = sourceModuleEntries()
        sourceEntries.forEach { entry ->
            refreshRegularDependencies(entry.module, entry.roots.map(PsiFileSystemItem::getVirtualFile), snapshotStamp)
        }

        val danglingModules = danglingFileModules.values
            .filter(CaDanglingFileModuleImpl::isValid)
            .sortedBy(CaModule::moduleDescription)

        val builtinsModules = activeTargetPlatforms(
            sourceEntries = sourceEntries,
            danglingModules = danglingModules,
        ).map(::getBuiltinsModule)
            .sortedBy(CaModule::moduleDescription)

        val allModules = buildList {
            addAll(builtinsModules)
            addAll(sourceEntries.map(SourceModuleEntry::module))
            addAll(cache.librarySourceModules().sortedBy(CaModule::moduleDescription))
            addAll(cache.libraryModules().sortedBy(CaModule::moduleDescription))
            addAll(cache.fallbackDependencyModules().sortedBy(CaModule::moduleDescription))
            addAll(danglingModules)
            addAll(outsideContentModulesByPath.values.sortedBy(CaModule::moduleDescription))
        }.distinct()

        val allSourceFiles = buildList {
            sourceEntries.flatMapTo(this, SourceModuleEntry::roots)
            cache.librarySourceModules().flatMapTo(this) { it.sourceRoots }
            danglingModules.flatMapTo(this, CaDanglingFileModuleImpl::files)
            outsideContentModulesByPath.values.mapTo(this, CaIdeNotUnderContentRootModule::item)
        }.distinct()

        return CaProjectStructureSnapshot(
            allModules = allModules,
            allResolvableModules = allModules.filter(CaModule::isResolvable),
            allSourceLikeModules = allModules.filterIsInstance<CaSourceModule>(),
            allSourceFiles = allSourceFiles,
        )
    }

    /**
     * IDE 平台的模块图快照需要绑定到统一的结构时间戳。
     *
     * 使用可响应取消的 [ReentrantLock] + `ProgressIndicatorUtils.awaitWithCheckCanceled` 替代
     * 不可中断的 monitor `synchronized(this)`，确保并发 `.cjo` 打开或分析读动作在写动作到达时
     * 能够立即响应取消并安全重试，避免挂起 `EditorComposite` 初始化并导致后续导航冻结 EDT。
     */
    private fun getOrBuildSnapshot(): CaProjectStructureSnapshot {
        if (!cache.isItSafeToCacheModules()) {
            return withSnapshotLock { buildSnapshot() }
        }

        val currentStamp = currentSnapshotStamp()
        val currentDiscoveryCount = specialModuleDiscoveryCount.get()
        val cached = cachedSnapshotState
        if (cached?.stamp == currentStamp && cached.specialModuleDiscoveryCount == currentDiscoveryCount) {
            return cached.snapshot
        }

        return withSnapshotLock {
            if (!cache.isItSafeToCacheModules()) {
                return@withSnapshotLock buildSnapshot()
            }

            val synchronizedCached = cachedSnapshotState
            val synchronizedStamp = currentSnapshotStamp()
            val synchronizedDiscoveryCount = specialModuleDiscoveryCount.get()
            if (synchronizedCached?.stamp == synchronizedStamp &&
                synchronizedCached.specialModuleDiscoveryCount == synchronizedDiscoveryCount
            ) {
                return@withSnapshotLock synchronizedCached.snapshot
            }

            buildSnapshot().also { snapshot ->
                if (cache.isItSafeToCacheModules()) {
                    cachedSnapshotState = CachedSnapshotState(synchronizedStamp, synchronizedDiscoveryCount, snapshot)
                }
            }
        }
    }

    private inline fun <T> withSnapshotLock(action: () -> T): T {
        ProgressIndicatorUtils.awaitWithCheckCanceled(snapshotLock)
        try {
            return action()
        } finally {
            snapshotLock.unlock()
        }
    }

    override fun dispose() {
        cachedSnapshotState = null
        explicitModuleInvalidationCounts.clear()
        danglingFileModules.clear()
        outsideContentModulesByPath.clear()
        compiledArtifactCache.clear()
    }

    private fun currentSnapshotStamp(): SnapshotStamp {
        return SnapshotStamp(
            projectRootModificationCount = ProjectRootModificationTracker.getInstance(project).modificationCount,
            vfsStructureModificationCount = VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS.modificationCount,
            explicitInvalidationCount = explicitGlobalInvalidationCount.get(),
        )
    }

    private fun sourceModuleEntries(): List<SourceModuleEntry> {
        val groupedRoots = linkedMapOf<SourceModuleCacheKey, MutableList<PsiFileSystemItem>>()
        val sourceRootMetadataByKey = linkedMapOf<SourceModuleCacheKey, SourceRootMetadata>()

        for (root in projectRootManager.contentSourceRoots) {
            val psiRoot = toPsiFileSystemItem(root) ?: continue
            val metadata = resolveSourceRootMetadata(root)
            val key = SourceModuleCacheKey(
                moduleId = metadata.moduleId,
                kind = metadata.kind,
            )
            groupedRoots.getOrPut(key) { mutableListOf() }.add(psiRoot)
            sourceRootMetadataByKey.putIfAbsent(key, metadata)
        }

        return groupedRoots.entries.map { (key, roots) ->
            val metadata = sourceRootMetadataByKey.getValue(key)
            val module = sourceModuleFor(metadata)
            SourceModuleEntry(
                roots = roots.sortedBy { it.virtualFile.path },
                module = module,
            )
        }.sortedBy { entry ->
            buildString {
                append(entry.module.openapiModule.name)
                append(':')
                append(if (entry.module.kind == CaSourceModuleKind.TEST) "test" else "production")
            }
        }
    }

    private fun sourceModuleFor(sourceRootMetadata: SourceRootMetadata): CaIdeSourceModule {
        return cache.cachedSourceModule(sourceRootMetadata.moduleId, sourceRootMetadata.kind) {
            CaIdeSourceModule(
                project = project,
                entityId = sourceRootMetadata.moduleId,
                kind = sourceRootMetadata.kind,
            )
        }
    }

    private fun sourceModuleFor(root: VirtualFile): CaIdeSourceModule {
        val sourceRootMetadata = resolveSourceRootMetadata(root)
        val groupedRoots = projectRootManager.contentSourceRoots
            .filter { candidate ->
                val candidateMetadata = resolveSourceRootMetadata(candidate)
                candidateMetadata.moduleId == sourceRootMetadata.moduleId &&
                    candidateMetadata.kind == sourceRootMetadata.kind
            }
            .mapNotNull(::toPsiFileSystemItem)
        return sourceModuleFor(sourceRootMetadata)
            .also { module ->
                refreshRegularDependencies(module, groupedRoots.map(PsiFileSystemItem::getVirtualFile), currentSnapshotStamp())
            }
    }

    private fun resolveSourceRootMetadata(root: VirtualFile): SourceRootMetadata {
        val module = projectFileIndex.getModuleForFile(root)
            ?: error("无法为 source root `${root.path}` 定位 IntelliJ module。")

        val sourceRootTypeId = ModuleRootManager.getInstance(module)
            .contentEntries
            .asSequence()
            .flatMap { it.sourceFolders.asSequence() }
            .firstOrNull { it.file?.url == root.url }
            ?.rootType
            ?.let(CangJieSourceRootTypes::findIdByType)

        return SourceRootMetadata(
            moduleId = moduleEntityId(module),
            kind = sourceModuleKindForRootType(sourceRootTypeId),
        )
    }

    private fun libraryBinaryModuleFor(file: VirtualFile): CaIdeLibraryModule {
        val libraryId = resolveLibraryId(file)
        return getLibraryBinaryModule(libraryId)
    }

    private fun librarySourceModuleFor(file: VirtualFile): CaIdeLibrarySourceModule {
        val libraryId = resolveLibraryId(file)
        val binaryModule = libraryBinaryModuleFor(file)
        return cache.cachedLibrarySourceModule(LibrarySourceKey(libraryId)) {
            val sourceModule = CaIdeLibrarySourceModule(binaryLibraryModule = binaryModule)
            check(sourceModule.sourceRoots.isNotEmpty()) {
                "库 `${binaryModule.libraryName}` 没有可用的源码根，无法构建 IDE 库源码模块。"
            }
            sourceModule
        }
    }

    /** 复用上游已确定上下文和解析模式的游离模块，不重写显式模块或编译产品的归属规则。 */
    internal fun cacheDanglingFileModule(
        file: CjFile,
        contextModule: CaModule,
        resolutionMode: CaDanglingFileResolutionMode,
    ): CaDanglingFileModuleImpl {
        var changed = false
        val resolved = danglingFileModules.compute(file) { _, existingModule ->
            if (
                existingModule != null &&
                existingModule.isValid &&
                existingModule.contextModule == contextModule &&
                existingModule.resolutionMode == resolutionMode &&
                existingModule.files.singleOrNull() == file
            ) {
                existingModule
            } else {
                changed = true
                CaDanglingFileModuleImpl(listOf(file), contextModule, resolutionMode)
            }
        } ?: error("无法为 `${file.name}` 构建 dangling file module。")
        if (changed) {
            specialModuleDiscoveryCount.incrementAndGet()
        }
        return resolved
    }

    private fun outsideContentModuleFor(item: PsiFileSystemItem): CaIdeNotUnderContentRootModule {
        val virtualFile = item.virtualFile
            ?: error("无法为不在 content root 下的 PSI 构建模块：缺少 VirtualFile。")
        var created = false
        val module = outsideContentModulesByPath.computeIfAbsent(virtualFile.path) {
            created = true
            CaIdeNotUnderContentRootModule(
                project = project,
                item = item,
                pathKey = virtualFile.path,
            )
        }
        if (created) {
            // 模块查找会发现编译/补全期间的临时文件；发现本身不能使原源码输入持续换代。
            specialModuleDiscoveryCount.incrementAndGet()
        }
        return module.also {
            refreshOutsideContentDependencies(it)
        }
    }

    /**
     * 从 IntelliJ order entry 恢复 Analysis API 的直接依赖边界。
     *
     * 这里不把依赖简单压成一组 VirtualFile，而是显式恢复：
     * - 项目 source module
     * - library binary module（内容已由 builtins 完整提供的库除外，见 [isBinaryContentCoveredByBuiltins]）
     *
     * 库源码模块不是依赖：它只是 library 模块的 `librarySources` 视图，由 `resolveCandidate`
     * 在选中 use-site 模块时使用。
     *
     * 脚本依赖模块和 fallback 模块会在更外层再包装一次，避免上层误把它们当成源码 use-site 模块。
     */
    private fun regularDependenciesFor(owner: CaModule, anchorFiles: List<VirtualFile>): List<CaModule> {
        if (owner is CaIdeSourceModuleBase) {
            return regularDependenciesForSourceModule(owner)
        }

        val dependencies = linkedSetOf<CaModule>()
        for (anchorFile in anchorFiles) {
            for (orderEntry in projectFileIndex.getOrderEntriesForFile(anchorFile)) {
                val sourceRoots = orderEntry.getFiles(OrderRootType.SOURCES).toList()
                val classRoots = orderEntry.getFiles(OrderRootType.CLASSES).toList()

                sourceRoots.forEach { root ->
                    /*
                     * 对位 Kotlin：库源码模块只是 library 模块的 `librarySources` 属性，
                     * 不是依赖图里的一条边。`LLResolutionFacadeService` 明确写着
                     * "KaLibrarySourceModule should not be used as dependencies"，
                     * 而低阶 session 工厂的 `computeDependencySessionsFromDependencyModules`
                     * 也只认 CaLibraryModule —— 源码孪生一旦进入依赖集合会落到
                     * `errorWithAttachment` 分支。需要源码视图时由 `resolveCandidate`
                     * 按文件选中它作为 use-site 模块，而不是把它当依赖。
                     *
                     * 判别必须按"是否归属 IntelliJ module"：`getSourceRootForFile` 对库附带的
                     * 源码根同样返回非空，但库源码根没有宿主 module，交给 `sourceModuleFor`
                     * 会在 `resolveSourceRootMetadata` 的"source root 必须归属 module"不变量上
                     * 抛 IllegalStateException，进而连带打挂 SDK stdlib 的桩构建。
                     */
                    if (projectFileIndex.getSourceRootForFile(root) == null) {
                        return@forEach
                    }
                    if (projectFileIndex.getModuleForFile(root) == null) {
                        LOG.debug("跳过库源码根（不属于任何 module）: ${root.path}")
                        return@forEach
                    }
                    dependencies += sourceModuleFor(root)
                }

                classRoots.forEach { root ->
                    val libraryModule = libraryBinaryModuleFor(root)
                    if (!isBinaryContentCoveredByBuiltins(libraryModule)) {
                        dependencies += libraryModule
                    }
                }
            }
        }

        dependencies -= owner
        dependencies -= getBuiltinsModule(owner.targetPlatform)
        return dependencies.toList()
    }

    /**
     * 对位 Kotlin `KaSourceModuleDependenciesProvider.getDirectRegularDependencies(...)`。
     *
     * 项目源码模块的直接 regular 依赖应从 workspace `ModuleEntity.dependencies` 恢复，
     * 而不是重新扫描 order-entry roots。这样依赖边界才与 IntelliJ workspace model 的声明保持一致。
     */
    private fun regularDependenciesForSourceModule(owner: CaIdeSourceModuleBase): List<CaModule> {
        val moduleEntity = owner.entityId.resolve(project.workspaceModel.currentSnapshot)
            ?: error("无法按 workspace module id `${owner.entityId.name}` 恢复 ModuleEntity。")

        // 该模块已作为"源码模块"声明的依赖名：对应库只用于展示/导航，不参与解析。
        val sourceModuleNames = moduleEntity.dependencies
            .filterIsInstance<ModuleDependency>()
            .map { dependency -> dependency.module.name }
            .toSet()

        return buildSet {
            for (dependency in moduleEntity.dependencies) {
                dependency.collectRegularDependencies(owner.kind, sourceModuleNames, this)
            }
            remove(owner)
            remove(getBuiltinsModule(owner.targetPlatform))
        }.toList().let { dependencies ->
            if (dependencies.isNotEmpty()) {
                return@let dependencies
            }
            // 回退：JPS ↔ workspace model 同步有窗口期（iml/orderEntry 已写入、ModuleEntity
            // 的 dependencies 尚未更新）。此时按 IntelliJ order entry 恢复依赖，
            // 否则源码模块依赖会在这段时间内整体消失，表现为 `import <依赖包>` 无法解析。
            LOG.debug(
                "Module '${owner.entityId.name}' has no workspace dependencies; " +
                    "falling back to IntelliJ order entries"
            )
            regularDependenciesForSourceModuleViaOrderEntries(owner)
        }
    }

    /**
     * 按 IntelliJ order entry 恢复源码模块的直接依赖（workspace model 同步滞后时的回退路径）。
     */
    private fun regularDependenciesForSourceModuleViaOrderEntries(owner: CaIdeSourceModuleBase): List<CaModule> {
        val dependencies = linkedSetOf<CaModule>()
        val module = runCatching { owner.openapiModule }.getOrNull() ?: return emptyList()

        for (orderEntry in ModuleRootManager.getInstance(module).orderEntries) {
            when (orderEntry) {
                is ModuleOrderEntry -> {
                    val target = orderEntry.module ?: continue
                    getSourceModule(ModuleId(target.name), CaSourceModuleKind.PRODUCTION)?.let(dependencies::add)
                }

                is LibraryOrderEntry -> {
                    val library = orderEntry.library ?: continue
                    val libraryName = library.name ?: continue
                    addLibraryDependency(
                        LibraryId(libraryName, LibraryTableId.ProjectLibraryTableId),
                        dependencies,
                    )
                }

                else -> Unit
            }
        }

        dependencies -= owner
        dependencies -= getBuiltinsModule(owner.targetPlatform)
        return dependencies.toList()
    }

    private fun ModuleDependencyItem.collectRegularDependencies(
        ownerKind: CaSourceModuleKind,
        sourceModuleNames: Set<String>,
        sink: MutableSet<CaModule>,
    ) {
        when (this) {
            is ModuleDependency -> collectModuleDependencies(ownerKind, sink)
            is LibraryDependency -> {
                // 该库若有配套的源码模块（如中心仓源码依赖 → 依赖模块），解析由模块承担；
                // 库只用于 External Libraries 展示与导航，绝不能再作为二进制依赖加入，
                // 否则同一 package 会被模块和库同时提供（重复声明/歧义）。
                if (library.name.substringBefore(':') in sourceModuleNames) {
                    LOG.debug("库 '${library.name}' 已有配套源码模块，跳过二进制依赖")
                    return
                }
                when (scope) {
                    DependencyScope.COMPILE, DependencyScope.PROVIDED -> addLibraryDependency(library, sink)

                    DependencyScope.TEST -> {
                        if (ownerKind == CaSourceModuleKind.TEST) {
                            addLibraryDependency(library, sink)
                        }
                    }

                    DependencyScope.RUNTIME -> Unit
                }
            }

            is InheritedSdkDependency, is SdkDependency, is ModuleSourceDependency -> Unit
        }
    }

    /**
     * 把库依赖挂进分析依赖图。
     *
     * 库有两种内容形态，二者都由 `LibraryEntity` 承载：
     * - 有二进制内容（COMPILED 根）→ 库模块作为二进制依赖（内容已由 builtins 提供的除外）
     * - 纯源码（仅 SOURCES 根，中心仓/Path 源码依赖）→ **源码孪生**作为依赖，
     *   库模块只承担配对载体（`CaLibrarySourceModule.binaryLibraryModule` 要求非空）
     *
     * 纯源码库若不把源码孪生挂进依赖图，`import <包名>` 在分析阶段无从解析。
     */
    private fun addLibraryDependency(library: LibraryId, sink: MutableSet<CaModule>) {
        val libraryModule = getLibraryBinaryModuleOrNull(library) ?: return

        // 纯源码库（无 `.cjo` 产物）：由库的源码孪生参与解析。
        // cfir 的 session 缓存已支持为 `CaLibrarySourceModule` 创建 resolvable session，
        // 因此依赖不需要变成"项目模块"——库形态即可解析（与 Rust/Go 插件的建模一致）。
        val hasCompiledArtifacts = libraryModule.binaryRoots.isNotEmpty() && containsCompiledArtifacts(libraryModule, library)
        if (!hasCompiledArtifacts) {
            val sourceModule = librarySourceModuleForLibrary(library)
            if (sourceModule != null && sourceModule.sourceRoots.isNotEmpty()) {
                sink += sourceModule
                LOG.debug("库 '${libraryModule.libraryName}' 以源码孪生参与解析（${sourceModule.sourceRoots.size} 个源码根）")
            } else {
                LOG.warn("库 '${libraryModule.libraryName}' 既无 .cjo 产物也无源码根，跳过解析依赖")
            }
            return
        }
        if (isBinaryContentCoveredByBuiltins(libraryModule)) {
            return
        }
        sink += libraryModule
    }

    /**
     * 库的二进制根内是否真的存在 `.cjo` 产物。
     */
    /**
     * 库二进制根内是否真的存在 `.cjo` 产物。
     *
     * 结果按"库 id + 根集合指纹"缓存：`buildSnapshot` 随每次 PSI 修改重建，
     * 而扫描是带深度上限的磁盘遍历，重复扫描会把打字变成 I/O。
     * 根集合变化（例如产物出现、库升级）会让指纹失配，自动重算。
     */
    /** 库产物扫描结果缓存：库 id -> (根集合指纹, 是否含 .cjo)。 */
    private val compiledArtifactCache = java.util.concurrent.ConcurrentHashMap<LibraryId, CompiledArtifactEntry>()

    private data class CompiledArtifactEntry(
        val rootsFingerprint: List<String>,
        val hasArtifacts: Boolean,
    )

    private fun containsCompiledArtifacts(module: CaIdeLibraryModule, libraryId: LibraryId): Boolean {
        val rootsFingerprint = module.binaryRoots.map { root -> root.getVirtualFile()?.url ?: root.toString() }
        compiledArtifactCache[libraryId]?.let { cached ->
            if (cached.rootsFingerprint == rootsFingerprint) {
                return cached.hasArtifacts
            }
        }
        val hasArtifacts = scanCompiledArtifacts(module)
        compiledArtifactCache[libraryId] = CompiledArtifactEntry(rootsFingerprint, hasArtifacts)
        return hasArtifacts
    }

    private fun scanCompiledArtifacts(module: CaIdeLibraryModule): Boolean {
        val cjoExtension = CangJieBuiltInFileType.defaultExtension
        // 构建产物目录不参与判定：真实 .cjo 由 `cjpm build` 写入 target/build，
        // 而这两种情况都应由源码模块承担解析，库只做展示。排除后既能避免
        // 把 third_party 里的零散产物误判为二进制，也避免按键级全树遍历。
        val excludedDirs = setOf("target", "build", "third_party")

        fun scan(dir: VirtualFile, depth: Int): Boolean {
            if (depth > 3) return false
            for (child in dir.children) {
                if (child.isDirectory) {
                    if (child.name in excludedDirs) continue
                    if (scan(child, depth + 1)) return true
                } else if (child.extension.equals(cjoExtension, ignoreCase = true)) {
                    return true
                }
            }
            return false
        }

        return module.binaryRoots.any { root ->
            val file = root.getVirtualFile() ?: return@any false
            if (!file.isDirectory) {
                file.extension.equals(cjoExtension, ignoreCase = true)
            } else {
                scan(file, 0)
            }
        }
    }

    /**
     * 按库 id 构造（或复用缓存的）库源码孪生模块。
     *
     * 与 [librarySourceModuleFor] 的区别：不要求存在库源码文件，纯源码库也可直接构造。
     */
    private fun librarySourceModuleForLibrary(libraryId: LibraryId): CaIdeLibrarySourceModule? {
        val binaryModule = getLibraryBinaryModuleOrNull(libraryId) ?: return null
        return cache.cachedLibrarySourceModule(LibrarySourceKey(libraryId)) {
            CaIdeLibrarySourceModule(binaryLibraryModule = binaryModule)
        }
    }

    /**
     * 判断库模块的二进制声明是否已经由 builtins 通道完整提供。
     *
     * IDE 宿主把 `sdk.stdlibPath` 同时交给两条互不知情的通道：
     * 1. builtins session 的搜索根（`IdeBuiltinsVirtualFileProviderImpl`）；
     * 2. 项目级 stdlib 库的 COMPILED 根（`CjWorkspaceModelSync.syncProjectStdlibLibrary`）。
     *
     * 两者指向同一批 `.cjo`。低阶 session 工厂又会在每个 source session 的依赖 provider 里
     * 无条件并入 builtins 的 symbol provider，于是同一个包会被反序列化两次：class-like 侧
     * `CfirTypeResolver.classifierRedeclarationAmbiguity` 按候选数 ≥2 报 `AMBIGUOUS_USE`，
     * callable 侧则因两份副本的可见性判定不一致而报 `NO_MATCH_FUNCTION_DECLARATION_FOR_CALL`。
     *
     * builtins 已经覆盖时，这类库不能再作为分析依赖。判据只看 `.cjo`：库侧独有的 `.cj` 源码根
     * 与 `.a/.so/.dll` 原生产物在 builtins 侧没有对应物，但它们不参与符号解析，
     * 保留 `LibraryEntity` 本身即可（导航、stub 索引、构建 classpath 仍需要它）。
     *
     * 这里按根路径覆盖判断而不是按库名特判，第三方依赖的根都在 SDK 之外，判据自然为假。
     */
    private fun isBinaryContentCoveredByBuiltins(module: CaIdeLibraryModule): Boolean {
        val cjoExtension = CangJieBuiltInFileType.defaultExtension
        val binaryRoots = module.binaryRoots.mapNotNull(PsiFileSystemItem::getVirtualFile)
        if (binaryRoots.isEmpty()) {
            return false
        }

        // 快速短路：本方法随 buildSnapshot 在每次 PSI 修改后对每个库执行一次，
        // 目录根的展开是**无界递归**。先按根级别判断与 builtins 根的关系：
        // - 没有任何根落在 builtins 根内 → 不可能被覆盖，直接 false；
        // - 所有根都落在 builtins 根内 → 必然被覆盖，直接 true。
        // 两种情况都不需要枚举 `.cjo`，把按键级成本从"全树遍历"降到"根数 × 前缀判断"。
        val builtinsProvider = BuiltinsVirtualFileProvider.getInstance()
        val rootsInBuiltins = binaryRoots.count { root -> builtinsProvider.isInBuiltinRoot(root, project) }
        if (rootsInBuiltins == 0) {
            return false
        }
        if (rootsInBuiltins == binaryRoots.size) {
            return true
        }

        // 混合根：仍需逐个 `.cjo` 判断（例如库同时挂了 SDK 根与自定义根）。
        val cjoRoots = binaryRoots.flatMap { root ->
            if (!root.isDirectory) {
                listOf(root)
            } else {
                buildList {
                    VfsUtilCore.iterateChildrenRecursively(root, null) { file ->
                        if (file.extension.equals(cjoExtension, ignoreCase = true)) add(file)
                        true
                    }
                }
            }
        }
        if (cjoRoots.isEmpty()) {
            return false
        }
        // 走批量判定：根只解析一次。逐个 `.cjo` 调 isInBuiltinRoot 会让同一个 SDK 根被重复
        // 解析上百次（每次一次服务查找 + Files.exists + VFS 查找），而本方法在每次按键的写动作
        // 尾部都会随 buildSnapshot 跑一遍，直接把打字变成磁盘 I/O。
        return BuiltinsVirtualFileProvider.getInstance().areAllInBuiltinRoot(cjoRoots, project)
    }

    private fun ModuleDependency.collectModuleDependencies(
        ownerKind: CaSourceModuleKind,
        sink: MutableSet<CaModule>,
    ) {
        when (scope) {
            DependencyScope.COMPILE, DependencyScope.PROVIDED -> {
                getSourceModule(module, CaSourceModuleKind.PRODUCTION)?.let(sink::add)

                val dependsOnTest = when (ownerKind) {
                    CaSourceModuleKind.PRODUCTION -> productionOnTest
                    CaSourceModuleKind.TEST -> true
                }
                if (dependsOnTest) {
                    getSourceModule(module, CaSourceModuleKind.TEST)?.let(sink::add)
                }
            }

            DependencyScope.TEST -> {
                if (ownerKind == CaSourceModuleKind.TEST) {
                    getSourceModule(module, CaSourceModuleKind.PRODUCTION)?.let(sink::add)
                    getSourceModule(module, CaSourceModuleKind.TEST)?.let(sink::add)
                }
            }

            DependencyScope.RUNTIME -> Unit
        }
    }

    /**
     * 以结构时间戳驱动依赖刷新，避免同一轮模块装配发生递归重入。
     *
     * source root / library source / fallback module 会在恢复 IntelliJ order entry 时
     * 彼此再次访问模块工厂。如果这里对每次访问都直接 clear + rebuild，遇到
     * `A -> B -> A` 或 “同 root 自回访” 就会无限递归。
     */
    private fun refreshRegularDependencies(
        module: CaIdeMutableModule,
        anchorFiles: List<VirtualFile>,
        snapshotStamp: SnapshotStamp,
    ) {
        if (!module.tryStartDependencyRefresh(snapshotStamp)) {
            return
        }

        try {
            module.directRegularDependencies.clear()
            module.directRegularDependencies += regularDependenciesFor(module, anchorFiles)
            module.finishDependencyRefresh(snapshotStamp)
        } catch (throwable: Throwable) {
            module.resetDependencyRefresh(snapshotStamp)
            throw throwable
        }
    }

    /**
     * 刷新不在内容根内的临时模块的依赖。
     *
     * 对位 Kotlin：`KaNotUnderContentRootModuleImpl` 的直接依赖恒为空
     * （`KaModule.kt:426` 只说"平台实现可以有依赖"，JetBrains 的 IDE 实现选择不给）。
     * 因此这里不再给它挂 fallback：那个包装既没有可用的内容范围，也无法表达
     * "文件属于哪个模块"，只会产出一个空依赖。
     *
     * 后果是外部文件只看得见 builtins。这是有意的：完全不属于任何 module 的文件
     * 不应被当成工程代码来解析。
     */
    private fun refreshOutsideContentDependencies(module: CaIdeNotUnderContentRootModule) {
        module.directRegularDependencies.clear()
    }

    /**
     * 对位 Kotlin `KaLibraryModuleImpl.directRegularDependencies`：
     * 常规库模块需要显式把 fallback dependencies module 作为直接 regular 依赖挂入，
     * 这样库 use-site session 才能沿着统一模块图解析默认可见依赖。
     *
     * 已知限制（有意保留）：库与库之间**不建依赖边**。cjpm 的 classpath 是平铺的
     * （所有传递依赖都挂在宿主模块上），而 cfir 的依赖边是"session → session"的树。
     * 若给源码库之间加边（A↔B），会形成 session 依赖环。真正支持"库源码 import 其传递依赖"
     * 需要在 cfir 装配层注入额外 symbol provider，而不是加模块依赖边。
     */
    private fun refreshLibraryModuleDependencies(
        module: CaIdeLibraryModule,
        snapshotStamp: SnapshotStamp,
    ) {
        refreshRegularDependencies(
            module = module,
            anchorFiles = module.binaryRoots.mapNotNull(PsiFileSystemItem::getVirtualFile),
            snapshotStamp = snapshotStamp,
        )
        // 每个库都挂一个 fallback，包括纯源码库（没有二进制根）：
        // 库的 use-site 就是靠它看见项目里的其它库。
        val fallbackModule = fallbackDependencyModuleFor(module)
        if (fallbackModule !in module.directRegularDependencies) {
            module.directRegularDependencies += fallbackModule
        }
    }

    /**
     * 取得（或创建）库的 fallback 依赖模块。
     *
     * 注意这里**不**再给 fallback 反推依赖：Kotlin 的 fallback 依赖边恒为空，
     * 可见性完全由内容范围表达。反推会让 `fallback` 依赖回被兜底的库，形成二环。
     */
    private fun fallbackDependencyModuleFor(
        owner: CaIdeLibraryModule,
    ): CaIdeLibraryFallbackDependenciesModule {
        val ownerKey = owner.stableModuleName ?: owner.moduleDescription
        return cache.cachedFallbackDependencyModule(ownerKey) {
            CaIdeLibraryFallbackDependenciesModule(
                project = project,
                dependentLibrary = owner,
                ownerStableName = ownerKey,
                targetPlatform = owner.targetPlatform,
            )
        }.also { fallbackModule ->
            // 防御：缓存实例可能来自旧实现，清掉历史上反推进去的依赖边。
            fallbackModule.directRegularDependencies.clear()
        }
    }

    private fun resolveLibraryId(file: VirtualFile): LibraryId {
        val orderEntries = projectFileIndex.getOrderEntriesForFile(file)
        var libraryId: LibraryId? = null

        for (orderEntry in orderEntries) {
            if (libraryId == null) {
                libraryId = ((orderEntry as? LibraryOrderEntry)?.library as? LibraryBridge)?.libraryId
            }
        }

        return libraryId
            ?: error("文件 `${file.path}` 位于库范围内，但无法从 IDE root model 恢复 workspace library id。")
    }

    /**
     * IDE source module 的主身份直接对位 workspace model `ModuleId`，
     * 不能退化成仅使用 module name 的本地拼接键。
     */
    private fun moduleEntityId(module: Module): ModuleId {
        return project.workspaceModel.currentSnapshot.resolve(ModuleId(module.name))?.symbolicId
            ?: error("无法为 IntelliJ module `${module.name}` 恢复 workspace module id。")
    }

    private fun isDanglingLikeFile(file: CjFile): Boolean {
        return file.isCodeFragment || file is CjCodeFragment || !file.isPhysical
    }

    /**
     * IDE dangling file 必须显式绑定到一个上下文模块。
     *
     * 代码片段走其 context element，普通非物理文件则回溯 original file。
     * 若两者都不存在，说明平台侧没有给出可分析的宿主模块，直接在 project-structure 层报错。
     */
    private fun danglingFileContextModuleFor(file: CjFile): CaModule {
        (file as? CjCodeFragment)?.context?.let { contextElement ->
            val contextItem = contextElement.containingFile as? PsiFileSystemItem
                ?: error("游离文件 `${file.name}` 的 context element 不位于 PSI 文件中。")
            return chooseModuleForItem(contextItem)
        }

        val originalFile = file.originalFile.takeUnless { it == file } as? CjFile
        if (originalFile != null) {
            return chooseModuleForItem(originalFile)
        }

        error("游离文件 `${file.name}` 缺少 context module，无法构建 Analysis API dangling file module。")
    }

    private fun toPsiFileSystemItem(file: VirtualFile): PsiFileSystemItem? {
        return psiManager.findDirectory(file) ?: psiManager.findFile(file)
    }

    /**
     * IDE project-structure 快照中的 builtins 模块需要按活跃目标平台枚举，而不是永远只有一个全局实例。
     *
     * 当前即使大多数模块仍然落在默认 `cjnative`，这里也提前和 low-level builtins/session
     * 的按平台分桶模型对齐；将来一旦 IDE 侧能把某些模块标成 `cjvm`，快照无需再重构。
     */
    private fun activeTargetPlatforms(
        sourceEntries: List<SourceModuleEntry>,
        danglingModules: List<CaModule>,
    ): Set<TargetPlatform> = buildSet {
        addAll(sourceEntries.map { entry -> entry.module.targetPlatform })
        addAll(cache.libraryModules().map(CaModule::targetPlatform))
        addAll(cache.librarySourceModules().map(CaModule::targetPlatform))
        addAll(cache.fallbackDependencyModules().map(CaModule::targetPlatform))
        addAll(danglingModules.map(CaModule::targetPlatform))
        addAll(outsideContentModulesByPath.values.map(CaModule::targetPlatform))
    }.ifEmpty { setOf(CangJiePlatforms.defaultCangJiePlatform) }

    private data class SourceModuleEntry(
        val roots: List<PsiFileSystemItem>,
        val module: CaIdeSourceModule,
    )

    private data class SourceModuleCacheKey(
        val moduleId: ModuleId,
        val kind: CaSourceModuleKind,
    )

    private data class SourceRootMetadata(
        val moduleId: ModuleId,
        val kind: CaSourceModuleKind,
    )
}

private const val CANGJIE_WORKSPACE_EXTERNAL_SYSTEM_ID: String = "org.cangnova.cangjie.workspace"

private fun sourceModuleKindForRootType(sourceRootTypeId: String?): CaSourceModuleKind {
    return if (CangJieSourceRootTypes.isTestSource(sourceRootTypeId)) {
        CaSourceModuleKind.TEST
    } else {
        CaSourceModuleKind.PRODUCTION
    }
}

private fun emptyOutsideContentRootModule(project: Project): CaIdeNotUnderContentRootModule {
    val baseDir = project.baseDir
        ?: error("IDE project-structure 无法创建 not-under-content-root module：Project 没有 baseDir。")
    val item = PsiManager.getInstance(project).findDirectory(baseDir)
        ?: error("IDE project-structure 无法创建 not-under-content-root module：baseDir 无法解析为 PSI 目录。")
    return CaIdeNotUnderContentRootModule(
        project = project,
        item = item,
        pathKey = project.basePath ?: baseDir.path,
    )
}

internal data class SnapshotStamp(
    val projectRootModificationCount: Long,
    val vfsStructureModificationCount: Long,
    val explicitInvalidationCount: Long,
)

private data class CachedSnapshotState(
    val stamp: SnapshotStamp,
    val specialModuleDiscoveryCount: Long,
    val snapshot: CaProjectStructureSnapshot,
)

/**
 * 当前 IDE 模块类路径没有 Kotlin 插件使用的 `findLibraryBridge(snapshot)` 扩展，
 * 因此这里只在 provider-state 内集中保留等价职责的 bridge 恢复逻辑。
 *
 * 约束仍然和 Kotlin 一样：输入是 workspace `LibraryEntity`，输出是对应的 OpenAPI `LibraryBridge`。
 * 只是 bridge 的定位方式暂时退回到本地可用的 library table / module order-entry 扫描。
 */
private fun com.intellij.platform.workspace.jps.entities.LibraryEntity.findOpenapiLibraryBridge(
    snapshot: com.intellij.platform.workspace.storage.EntityStorage,
    project: Project,
): Library? {
    LibraryTablesRegistrar.getInstance().getLibraryTable(project).libraries
        .firstOrNull { library -> (library as? LibraryBridge)?.libraryId == symbolicId }
        ?.let { return it }

    LibraryTablesRegistrar.getInstance().libraryTable.libraries
        .firstOrNull { library -> (library as? LibraryBridge)?.libraryId == symbolicId }
        ?.let { return it }

    for (module in ModuleManager.getInstance(project).modules) {
        var matchedLibrary: Library? = null
        ModuleRootManager.getInstance(module).orderEntries().forEachLibrary { library ->
            if ((library as? LibraryBridge)?.libraryId == symbolicId) {
                matchedLibrary = library
                return@forEachLibrary false
            }
            true
        }
        if (matchedLibrary != null) {
            return matchedLibrary
        }
    }

    return null
}
