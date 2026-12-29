@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import org.cangnova.cangjie.analysis.api.platform.packages.CangJieCompositePackageProvider
import org.cangnova.cangjie.analysis.api.platform.packages.CangJieEmptyPackageProvider
import org.cangnova.cangjie.analysis.api.platform.packages.CangJiePackageProvider
import org.cangnova.cangjie.analysis.api.platform.packages.CangJiePackageProviderFactory
import org.cangnova.cangjie.analysis.api.platform.packages.CangJiePackageProviderMerger
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import java.util.concurrent.ConcurrentHashMap

/**
 * IDE 平台的主包 provider 工厂。
 *
 * 组织方式参考 Kotlin `IdeKotlinPackageProviderFactory`：
 * - 复用项目级共享 [CaIdeProjectPackageIndexCache] 中的源码包分桶与 `.cjo` 二进制包分桶；
 * - 按 `(sourceStamp, searchScope)` 缓存已构建的 [CangJiePackageProvider]，
 *   消除 `CangJiePsiFacade.findPackage` / `isValid` / 补全 / Quick Doc 高频查询反复全盘扫描 VFS 的开销。
 */
class CaIdePackageProviderFactory(
    private val project: Project,
) : CangJiePackageProviderFactory {
    private class ScopeCacheGeneration(
        val stamp: CaIdeProjectPackageIndexCache.SourceSnapshotStamp,
        val providersByScope: ConcurrentHashMap<GlobalSearchScope, CangJiePackageProvider> = ConcurrentHashMap(),
    )

    @Volatile
    private var cacheGeneration: ScopeCacheGeneration? = null

    override fun createPackageProvider(searchScope: GlobalSearchScope): CangJiePackageProvider {
        if (searchScope == GlobalSearchScope.EMPTY_SCOPE) return CangJieEmptyPackageProvider

        val packageIndexCache = CaIdeProjectPackageIndexCache.getInstance(project)
        val currentStamp = packageIndexCache.currentSourceSnapshotStamp()

        val generation = cacheGeneration?.takeIf { it.stamp == currentStamp }
            ?: ScopeCacheGeneration(currentStamp).also { cacheGeneration = it }

        generation.providersByScope[searchScope]?.let { return it }

        val sourceSnapshot = packageIndexCache.getSourcePackageSnapshot()
        val compiledSnapshot = packageIndexCache.getCompiledPackageSnapshot()
        val matchingPackageNames = linkedSetOf<FqName>()

        for ((pkg, files) in sourceSnapshot.byPackage) {
            ProgressManager.checkCanceled()
            if (files.any { it.isValid && searchScope.contains(it) }) {
                matchingPackageNames.add(pkg)
            }
        }
        for (file in sourceSnapshot.nonPhysicalFiles) {
            if (!file.isValid) continue
            val vf = file.virtualFile
            if (vf == null || searchScope.contains(vf)) {
                matchingPackageNames.add(file.packageFqName)
            }
        }
        for ((pkg, files) in compiledSnapshot.byPackage) {
            ProgressManager.checkCanceled()
            if (files.any { it.isValid && searchScope.contains(it) }) {
                matchingPackageNames.add(pkg)
            }
        }

        val provider = if (matchingPackageNames.isEmpty()) {
            CangJieEmptyPackageProvider
        } else {
            CaIdeScopePackageProvider(matchingPackageNames)
        }

        if (generation.providersByScope.size < MAX_CACHED_SCOPES) {
            generation.providersByScope.putIfAbsent(searchScope, provider)
        }
        return provider
    }

    private companion object {
        private const val MAX_CACHED_SCOPES: Int = 64
    }
}

/**
 * IDE 平台的包 provider merger。
 */
class CaIdePackageProviderMerger : CangJiePackageProviderMerger {
    override fun merge(providers: List<CangJiePackageProvider>): CangJiePackageProvider {
        return CangJieCompositePackageProvider.create(providers)
    }
}

/**
 * 当前作用域下的包视图。
 *
 * 只接受已经归一化好的 package facts，
 * 并把父包链显式补齐，保证 `doesPackageExist` 与 `getSubpackageNames` 的判断一致。
 */
private class CaIdeScopePackageProvider(
    matchingPackageNames: Set<FqName>,
) : CangJiePackageProvider {
    private val kotlinPackageToSubpackages: Map<FqName, Set<Name>> = run {
        val packages = linkedMapOf<FqName, MutableSet<Name>>()
        for (packageName in matchingPackageNames) {
            var currentPackage = FqName.ROOT
            for (subpackage in packageName.pathSegments()) {
                packages.getOrPut(currentPackage, ::linkedSetOf).add(subpackage)
                currentPackage = currentPackage.child(subpackage)
            }
            packages.computeIfAbsent(currentPackage) { linkedSetOf() }
        }
        packages
    }

    override fun doesPackageExist(packageFqName: FqName): Boolean {
        return packageFqName.isRoot || packageFqName in kotlinPackageToSubpackages
    }

    override fun getSubpackageNames(packageFqName: FqName): Set<Name> {
        return kotlinPackageToSubpackages[packageFqName].orEmpty()
    }
}
