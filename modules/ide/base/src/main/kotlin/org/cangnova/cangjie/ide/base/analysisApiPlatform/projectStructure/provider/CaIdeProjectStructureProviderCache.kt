@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.EntityStorage
import org.cangnova.cangjie.analysis.api.platform.analysisMessageBus
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalSourceModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEventListener
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.CaIdeBuiltinsModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.CaIdeLibraryFallbackDependenciesModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.library.CaIdeLibraryModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.librarySource.CaIdeLibrarySourceModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.source.CaIdeSourceModule
import org.cangnova.cangjie.platform.TargetPlatform
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import java.util.concurrent.ConcurrentHashMap

/**
 * IDE project-structure 的模块缓存仓库。
 *
 * 对位 Kotlin `K2IDEProjectStructureProviderCache`：
 * 这里只负责稳定可复用模块实例的缓存与复用，
 * 不承担快照装配、候选选择、依赖恢复这些 provider/state 级职责。
 */
class CaIdeProjectStructureProviderCache(
    private val project: Project,
) : Disposable {
    private val analysisMessageBus = project.analysisMessageBus

    private val productionSourceModulesById = ConcurrentHashMap<ModuleId, CaIdeSourceModule>()
    private val testSourceModulesById = ConcurrentHashMap<ModuleId, CaIdeSourceModule>()
    private val libraryModulesByKey = ConcurrentHashMap<LibraryId, CaIdeLibraryModule>()
    private val librarySourceModulesByKey = ConcurrentHashMap<LibrarySourceKey, CaIdeLibrarySourceModule>()
    private val fallbackDependencyModulesByOwnerKey = ConcurrentHashMap<String, CaIdeLibraryFallbackDependenciesModule>()
    private val builtinsModulesByPlatform = ConcurrentHashMap<TargetPlatform, CaIdeBuiltinsModule>()

    init {
        analysisMessageBus.connect(this).subscribe(
            KotlinModificationEvent.TOPIC,
            KotlinModificationEventListener(::handleModificationEvent),
        )
    }

    internal fun getBuiltinsModule(targetPlatform: TargetPlatform): CaIdeBuiltinsModule {
        if (!isItSafeToCacheModules()) return CaIdeBuiltinsModule(project, targetPlatform)
        return builtinsModulesByPlatform.computeIfAbsent(targetPlatform) {
            CaIdeBuiltinsModule(
                project = project,
                targetPlatform = targetPlatform,
            )
        }
    }

    internal fun cachedSourceModule(
        moduleId: ModuleId,
        kind: CaSourceModuleKind,
        builder: () -> CaIdeSourceModule,
    ): CaIdeSourceModule {
        if (!isItSafeToCacheModules()) return builder()
        return sourceModuleCache(kind).computeIfAbsent(moduleId) { builder() }
    }

    internal fun cachedLibraryBinaryModule(
        libraryId: LibraryId,
        builder: () -> CaIdeLibraryModule,
    ): CaIdeLibraryModule {
        if (!isItSafeToCacheModules()) return builder()
        return libraryModulesByKey.computeIfAbsent(libraryId) { builder() }
    }

    internal fun removeLibraryBinaryModule(libraryId: LibraryId) {
        libraryModulesByKey.remove(libraryId)
        librarySourceModulesByKey.remove(LibrarySourceKey(libraryId))
        fallbackDependencyModulesByOwnerKey.remove("ide-library:${libraryId.presentableName}")
    }

    internal fun removeInvalidEntries(snapshot: EntityStorage) {
        productionSourceModulesById.keys.removeIf { moduleId -> moduleId.resolve(snapshot) == null }
        testSourceModulesById.keys.removeIf { moduleId -> moduleId.resolve(snapshot) == null }

        val invalidLibraryIds = libraryModulesByKey.keys
            .filter { libraryId -> libraryId.resolve(snapshot) == null }

        invalidLibraryIds.forEach(::removeLibraryBinaryModule)
    }

    internal fun cachedLibrarySourceModule(
        key: LibrarySourceKey,
        builder: () -> CaIdeLibrarySourceModule,
    ): CaIdeLibrarySourceModule {
        if (!isItSafeToCacheModules()) return builder()
        return librarySourceModulesByKey.computeIfAbsent(key) { builder() }
    }

    internal fun cachedFallbackDependencyModule(
        ownerKey: String,
        builder: () -> CaIdeLibraryFallbackDependenciesModule,
    ): CaIdeLibraryFallbackDependenciesModule {
        if (!isItSafeToCacheModules()) return builder()
        return fallbackDependencyModulesByOwnerKey.computeIfAbsent(ownerKey) { builder() }
    }

    internal fun libraryModules(): Collection<CaIdeLibraryModule> = libraryModulesByKey.values

    internal fun librarySourceModules(): Collection<CaIdeLibrarySourceModule> = librarySourceModulesByKey.values

    internal fun fallbackDependencyModules(): Collection<CaIdeLibraryFallbackDependenciesModule> =
        fallbackDependencyModulesByOwnerKey.values

    private fun sourceModuleCache(kind: CaSourceModuleKind): ConcurrentHashMap<ModuleId, CaIdeSourceModule> {
        return when (kind) {
            CaSourceModuleKind.PRODUCTION -> productionSourceModulesById
            CaSourceModuleKind.TEST -> testSourceModulesById
        }
    }

    internal fun isItSafeToCacheModules(): Boolean =
        !analysisMessageBus.hasUndeliveredEvents(KotlinModificationEvent.TOPIC)

    private fun handleModificationEvent(event: KotlinModificationEvent) {
        when (event) {
            KotlinGlobalModuleStateModificationEvent -> invalidateAllModuleCaches()
            KotlinGlobalSourceModuleStateModificationEvent -> invalidateSourceModuleCaches()
            is KotlinModuleStateModificationEvent -> invalidateCaches(event.module)
            else -> Unit
        }
    }

    private fun invalidateCaches(module: CaModule) {
        when (module) {
            is CaIdeSourceModule -> invalidateSourceModuleCaches()
            is CaIdeLibraryModule -> {
                removeLibraryBinaryModule(module.entityId)
                invalidateSourceModuleCaches()
            }

            is CaIdeLibrarySourceModule -> {
                removeLibraryBinaryModule(module.binaryLibraryModule.entityId)
                invalidateSourceModuleCaches()
            }

            is CaIdeBuiltinsModule -> builtinsModulesByPlatform.remove(module.targetPlatform)
            is CaIdeLibraryFallbackDependenciesModule ->
                fallbackDependencyModulesByOwnerKey.entries.removeIf { entry -> entry.value == module }
            else -> Unit
        }
    }

    private fun invalidateAllModuleCaches() {
        invalidateSourceModuleCaches()
        libraryModulesByKey.clear()
        librarySourceModulesByKey.clear()
        fallbackDependencyModulesByOwnerKey.clear()
        builtinsModulesByPlatform.clear()
    }

    private fun invalidateSourceModuleCaches() {
        productionSourceModulesById.clear()
        testSourceModulesById.clear()
    }

    override fun dispose() = Unit
}

internal data class LibrarySourceKey(
    val libraryId: LibraryId,
)
