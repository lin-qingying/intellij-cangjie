@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.stubs.StubIndexKey
import org.cangnova.cangjie.CjSourceKind
import org.cangnova.cangjie.analysis.api.platform.CaDeserializedDeclarationsOrigin
import org.cangnova.cangjie.analysis.api.platform.CaPlatformSettings
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieCompositeDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProviderFactory
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProviderMerger
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieEmptyDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieFileBasedDeclarationProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.ide.base.index.CangJieStubIndexKeys
import org.cangnova.cangjie.name.CallableId
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjClassLikeDeclaration
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjEnumConstructor
import org.cangnova.cangjie.psi.CjExtend
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjNamedPattern
import org.cangnova.cangjie.psi.CjProperty
import org.cangnova.cangjie.psi.CjTypeAlias
import org.cangnova.cangjie.psi.CjTypeStatement
import org.cangnova.cangjie.utils.flatMapToNullableSet
import java.util.concurrent.ConcurrentHashMap

/**
 * IDE 平台的主声明 provider 工厂。
 *
 * 组织方式参考 Kotlin `IdeKotlinDeclarationProviderFactory`：
 * - 源码侧通过持久 StubIndex 承接按 ClassId/CallableId 的点查询，共享项目级 [CaIdeProjectPackageIndexCache] 承接包级查询；
 * - compiled `.cjo` 侧复用项目级 binary header 包分桶，按需为命中的包惰性物化反编译 PSI，
 *   工厂创建 `createDeclarationProvider` 恒为 O(1)。
 */
class CaIdeDeclarationProviderFactory(
    private val project: Project,
) : CangJieDeclarationProviderFactory {
    override fun createDeclarationProvider(scope: GlobalSearchScope, contextualModule: CaModule?): CangJieDeclarationProvider {
        if (scope == GlobalSearchScope.EMPTY_SCOPE) return CangJieEmptyDeclarationProvider

        val packageIndexCache = CaIdeProjectPackageIndexCache.getInstance(project)

        // IDE 宿主在 STUBS 模式下为库/全局作用域收集 `.cjo` stub 声明；
        // 但源码模块（CaSourceModule）的 declaration provider 服务于 LLCangJieSourceSymbolProvider，
        // 绝不能混入 compiled `.cjo` 文件，否则源码解析器会抛出 Binary PSI 断言异常。
        val includeCompiledFiles =
            contextualModule !is CaSourceModule &&
                CaPlatformSettings.getInstance(project).deserializedDeclarationsOrigin == CaDeserializedDeclarationsOrigin.STUBS

        val sourceProvider = CaIdeIndexedSourceDeclarationProvider(project, scope, packageIndexCache, contextualModule)
        if (!includeCompiledFiles) {
            return sourceProvider
        }

        val compiledSnapshot = packageIndexCache.getCompiledPackageSnapshot()
        if (compiledSnapshot.allFiles.isEmpty()) {
            return sourceProvider
        }

        return CaIdePackageBucketedDeclarationProvider(
            project = project,
            scope = scope,
            compiledSnapshot = compiledSnapshot,
            sourceProvider = sourceProvider,
        )
    }
}

/**
 * IDE 平台的声明 provider merger。
 */
class CaIdeDeclarationProviderMerger : CangJieDeclarationProviderMerger {
    override fun merge(providers: List<CangJieDeclarationProvider>): CangJieDeclarationProvider {
        return CangJieCompositeDeclarationProvider.create(providers)
    }
}

/**
 * 基于持久 [StubIndex] 与项目级共享 [CaIdeProjectPackageIndexCache] 的源码声明 provider。
 *
 * - 创建为 O(1)，不在工厂调用时全量遍历 VFS 或对每个源码文件调用 `psiManager.findFile`；
 * - smart mode 下的点查询（ClassId / CallableId）直接走 [CangJieStubIndexKeys]，只触达匹配候选文件；
 * - 包级枚举 / extend / facade / dumb mode 查询直接消费项目级共享包分桶快照，只按 [scope] 过滤命中的包文件。
 */
private class CaIdeIndexedSourceDeclarationProvider(
    private val project: Project,
    private val scope: GlobalSearchScope,
    private val packageIndexCache: CaIdeProjectPackageIndexCache,
    private val contextualModule: CaModule?,
) : CangJieDeclarationProvider {
    private val psiManager: PsiManager = PsiManager.getInstance(project)
    private val providerByFile = ConcurrentHashMap<VirtualFile, CangJieFileBasedDeclarationProvider>()

    private fun canUseStubIndex(): Boolean = !DumbService.isDumb(project)

    /**
     * 补全副本可以沿用原文件的 VFS 路径，但它仍属于独立游离模块。
     * 源码模块的声明查询必须按 PSI 的真实模块归属筛选内存文件，不能仅以路径作用域接纳副本。
     */
    private fun isNonPhysicalFileInScope(file: CjFile): Boolean {
        if (!file.isValid) return false
        val virtualFile = file.virtualFile
        if (virtualFile != null && !scope.contains(virtualFile)) return false
        return contextualModule == null ||
            CaModuleProvider.getModule(project, file, useSiteModule = contextualModule) == contextualModule
    }

    private fun providerForPhysicalFile(virtualFile: VirtualFile): CangJieFileBasedDeclarationProvider? {
        if (!virtualFile.isValid || !scope.contains(virtualFile)) return null
        providerByFile[virtualFile]?.let { return it }
        val cjFile = psiManager.findFile(virtualFile) as? CjFile ?: return null
        if (cjFile.isDeclarationFile || cjFile.isCompiled ||
            cjFile.sourceKind == CjSourceKind.MACRO_CALL ||
            CjSourceKind.isMacroCallOutputFileName(cjFile.name)
        ) {
            return null
        }
        val created = CangJieFileBasedDeclarationProvider(cjFile)
        return providerByFile.putIfAbsent(virtualFile, created) ?: created
    }

    private fun providersForPackage(packageFqName: FqName): List<CangJieFileBasedDeclarationProvider> {
        val snapshot = packageIndexCache.getSourcePackageSnapshot()
        val result = ArrayList<CangJieFileBasedDeclarationProvider>()
        snapshot.byPackage[packageFqName]?.forEach { vf ->
            ProgressManager.checkCanceled()
            providerForPhysicalFile(vf)?.let(result::add)
        }
        for (file in snapshot.nonPhysicalFiles) {
            if (isNonPhysicalFileInScope(file) && file.packageFqName == packageFqName) {
                result.add(CangJieFileBasedDeclarationProvider(file))
            }
        }
        return result
    }

    private fun allSourceProviders(): List<CangJieFileBasedDeclarationProvider> {
        val snapshot = packageIndexCache.getSourcePackageSnapshot()
        val result = ArrayList<CangJieFileBasedDeclarationProvider>()
        for (vf in snapshot.allPhysicalFiles) {
            ProgressManager.checkCanceled()
            providerForPhysicalFile(vf)?.let(result::add)
        }
        for (file in snapshot.nonPhysicalFiles) {
            if (isNonPhysicalFileInScope(file)) {
                result.add(CangJieFileBasedDeclarationProvider(file))
            }
        }
        return result
    }

    private fun extendProviders(): List<CangJieFileBasedDeclarationProvider> {
        val extendSnapshot = packageIndexCache.getSourceExtendSnapshot()
        val result = ArrayList<CangJieFileBasedDeclarationProvider>()
        for (vf in extendSnapshot.extendPhysicalFiles) {
            ProgressManager.checkCanceled()
            providerForPhysicalFile(vf)?.let(result::add)
        }
        for (file in extendSnapshot.extendNonPhysicalFiles) {
            if (isNonPhysicalFileInScope(file)) {
                result.add(CangJieFileBasedDeclarationProvider(file))
            }
        }
        return result
    }

    private fun nonPhysicalProviders(): List<CangJieFileBasedDeclarationProvider> {
        val files = packageIndexCache.collectNonPhysicalSourceFiles()
        if (files.isEmpty()) return emptyList()
        val result = ArrayList<CangJieFileBasedDeclarationProvider>(files.size)
        for (file in files) {
            if (isNonPhysicalFileInScope(file)) {
                result.add(CangJieFileBasedDeclarationProvider(file))
            }
        }
        return result
    }

    private fun prefixStubKey(name: Name): String? {
        val shortName = name.asString()
        if (shortName.isEmpty()) return null
        return "p:" + shortName.take(3)
    }

    private fun isInsideMacroBuildDirectory(virtualFile: VirtualFile): Boolean {
        var dir = virtualFile.parent
        while (dir != null) {
            if (dir.name == ".macro-build") return true
            dir = dir.parent
        }
        return false
    }

    private fun eligibleSourceFile(element: PsiElement, expectedPackage: FqName): CjFile? {
        val file = element.containingFile as? CjFile ?: return null
        if (file.isCompiled || file.isDeclarationFile) return null
        if (file.sourceKind == CjSourceKind.MACRO_CALL || CjSourceKind.isMacroCallOutputFileName(file.name)) return null
        val virtualFile = file.virtualFile
        if (virtualFile != null && isInsideMacroBuildDirectory(virtualFile)) return null
        if (file.packageFqName != expectedPackage) return null
        return file
    }

    private inline fun <reified T : CjElement> queryStubElements(
        key: StubIndexKey<String, CjElement>,
        indexKey: String,
        expectedPackage: FqName,
        predicate: (T) -> Boolean,
    ): MutableList<T> {
        val result = ArrayList<T>()
        for (element in StubIndex.getElements(key, indexKey, project, scope, CjElement::class.java)) {
            ProgressManager.checkCanceled()
            if (element !is T) continue
            if (eligibleSourceFile(element, expectedPackage) == null) continue
            if (predicate(element)) {
                result.add(element)
            }
        }
        return result
    }

    override fun getClassLikeDeclarationByClassId(classId: ClassId): CjClassLikeDeclaration? {
        if (!canUseStubIndex()) {
            return providersForPackage(classId.packageFqName).firstNotNullOfOrNull {
                it.getClassLikeDeclarationByClassId(classId)
            }
        }
        val shortName = classId.shortClassName
        val stubKey = prefixStubKey(shortName) ?: return null
        for (element in StubIndex.getElements(CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE, stubKey, project, scope, CjElement::class.java)) {
            ProgressManager.checkCanceled()
            if (element is CjClassLikeDeclaration && element !is CjExtend &&
                element.nameAsName == shortName && eligibleSourceFile(element, classId.packageFqName) != null
            ) {
                return element
            }
        }
        for (element in StubIndex.getElements(CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS, stubKey, project, scope, CjElement::class.java)) {
            ProgressManager.checkCanceled()
            if (element is CjTypeAlias && element.nameAsName == shortName &&
                eligibleSourceFile(element, classId.packageFqName) != null
            ) {
                return element
            }
        }
        return nonPhysicalProviders().firstNotNullOfOrNull { it.getClassLikeDeclarationByClassId(classId) }
    }

    override fun getAllClassesByClassId(classId: ClassId): Collection<CjTypeStatement> {
        if (!canUseStubIndex()) {
            return providersForPackage(classId.packageFqName).flatMap { it.getAllClassesByClassId(classId) }
        }
        val shortName = classId.shortClassName
        val stubKey = prefixStubKey(shortName) ?: return emptyList()
        val result = queryStubElements<CjTypeStatement>(
            CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE,
            stubKey,
            classId.packageFqName,
        ) { !it.isExtend() && it.nameAsName == shortName }
        nonPhysicalProviders().forEach { result.addAll(it.getAllClassesByClassId(classId)) }
        return result
    }

    override fun getAllTypeAliasesByClassId(classId: ClassId): Collection<CjTypeAlias> {
        if (!canUseStubIndex()) {
            return providersForPackage(classId.packageFqName).flatMap { it.getAllTypeAliasesByClassId(classId) }
        }
        val shortName = classId.shortClassName
        val stubKey = prefixStubKey(shortName) ?: return emptyList()
        val result = queryStubElements<CjTypeAlias>(
            CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS,
            stubKey,
            classId.packageFqName,
        ) { it.nameAsName == shortName }
        nonPhysicalProviders().forEach { result.addAll(it.getAllTypeAliasesByClassId(classId)) }
        return result
    }

    override fun getTopLevelCangJieClassLikeDeclarationNamesInPackage(packageFqName: FqName): Set<Name> =
        providersForPackage(packageFqName).flatMapTo(mutableSetOf()) {
            it.getTopLevelCangJieClassLikeDeclarationNamesInPackage(packageFqName)
        }

    override fun getTopLevelProperties(callableId: CallableId): Collection<CjProperty> {
        if (callableId.classId != null) return emptyList()
        if (!canUseStubIndex()) {
            return providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelProperties(callableId) }
        }
        val name = callableId.callableName
        val stubKey = prefixStubKey(name) ?: return emptyList()
        val result = queryStubElements<CjProperty>(
            CangJieStubIndexKeys.TOP_LEVEL_CALLABLE,
            stubKey,
            callableId.packageName,
        ) { it.nameAsName == name }
        nonPhysicalProviders().forEach { result.addAll(it.getTopLevelProperties(callableId)) }
        return result
    }

    override fun getTopLevelPatternBindings(callableId: CallableId): Collection<CjNamedPattern> {
        if (callableId.classId != null) return emptyList()
        if (!canUseStubIndex()) {
            return providersForPackage(callableId.packageName).flatMap { it.getTopLevelPatternBindings(callableId) }
        }
        val name = callableId.callableName
        val stubKey = prefixStubKey(name) ?: return emptyList()
        val result = queryStubElements<CjNamedPattern>(
            CangJieStubIndexKeys.TOP_LEVEL_CALLABLE,
            stubKey,
            callableId.packageName,
        ) { it.nameAsName == name }
        nonPhysicalProviders().forEach { result.addAll(it.getTopLevelPatternBindings(callableId)) }
        return result
    }

    override fun getTopLevelFunctions(callableId: CallableId): Collection<CjNamedFunction> {
        if (callableId.classId != null) return emptyList()
        if (!canUseStubIndex()) {
            return providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelFunctions(callableId) }
        }
        val name = callableId.callableName
        val stubKey = prefixStubKey(name) ?: return emptyList()
        val result = queryStubElements<CjNamedFunction>(
            CangJieStubIndexKeys.TOP_LEVEL_CALLABLE,
            stubKey,
            callableId.packageName,
        ) { it.nameAsName == name }
        nonPhysicalProviders().forEach { result.addAll(it.getTopLevelFunctions(callableId)) }
        return result
    }

    override fun getTopLevelMacros(callableId: CallableId): Collection<CjMacroDeclaration> {
        if (callableId.classId != null) return emptyList()
        if (!canUseStubIndex()) {
            return providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelMacros(callableId) }
        }
        val name = callableId.callableName
        val shortName = name.asString()
        if (shortName.isEmpty()) return emptyList()
        val result = ArrayList<CjMacroDeclaration>()
        for (element in StubIndex.getElements(
            CangJieStubIndexKeys.TOP_LEVEL_MACRO,
            shortName,
            project,
            scope,
            CjDeclaration::class.java,
        )) {
            ProgressManager.checkCanceled()
            if (element is CjMacroDeclaration && element.nameAsName == name &&
                eligibleSourceFile(element, callableId.packageName) != null
            ) {
                result.add(element)
            }
        }
        nonPhysicalProviders().forEach { result.addAll(it.getTopLevelMacros(callableId)) }
        return result
    }

    override fun getTopLevelEnumConstructors(callableId: CallableId): Collection<CjEnumConstructor> {
        if (callableId.classId != null) return emptyList()
        if (!canUseStubIndex()) {
            return providersForPackage(callableId.packageName).flatMap { it.getTopLevelEnumConstructors(callableId) }.distinct()
        }
        val name = callableId.callableName
        val stubKey = prefixStubKey(name) ?: return emptyList()
        val result = queryStubElements<CjEnumConstructor>(
            CangJieStubIndexKeys.ENUM_CONSTRUCTOR,
            stubKey,
            callableId.packageName,
        ) { it.nameAsName == name }
        nonPhysicalProviders().forEach { result.addAll(it.getTopLevelEnumConstructors(callableId)) }
        return result.distinct()
    }

    override fun getTopLevelEnumConstructorNamesInPackage(packageFqName: FqName): Set<Name> =
        providersForPackage(packageFqName).flatMapTo(linkedSetOf()) {
            it.getTopLevelEnumConstructorNamesInPackage(packageFqName)
        }

    override fun getTopLevelCallableFiles(callableId: CallableId): Collection<CjFile> {
        require(callableId.classId == null)
        if (!canUseStubIndex()) {
            return providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelCallableFiles(callableId) }
        }
        val name = callableId.callableName
        val stubKey = prefixStubKey(name) ?: return emptyList()
        val files = LinkedHashSet<CjFile>()
        for (element in StubIndex.getElements(CangJieStubIndexKeys.TOP_LEVEL_CALLABLE, stubKey, project, scope, CjElement::class.java)) {
            ProgressManager.checkCanceled()
            val matches = when (element) {
                is CjProperty -> element.nameAsName == name
                is CjNamedFunction -> element.nameAsName == name
                is CjMacroDeclaration -> element.nameAsName == name
                is CjNamedPattern -> element.nameAsName == name
                else -> false
            }
            if (!matches) continue
            eligibleSourceFile(element, callableId.packageName)?.let(files::add)
        }
        nonPhysicalProviders().forEach { files.addAll(it.getTopLevelCallableFiles(callableId)) }
        return files
    }

    override fun getTopLevelExtends(): Collection<CjExtend> =
        extendProviders().flatMapTo(mutableListOf()) { it.getTopLevelExtends() }

    override fun getTopLevelExtendFiles(): Collection<CjFile> =
        extendProviders().flatMapTo(mutableListOf()) { it.getTopLevelExtendFiles() }

    override fun getTopLevelCallableNamesInPackage(packageFqName: FqName): Set<Name> =
        providersForPackage(packageFqName).flatMapTo(mutableSetOf()) {
            it.getTopLevelCallableNamesInPackage(packageFqName)
        }

    override fun getPackageFiles(
        packageFqName: FqName,
        organizationName: Name?,
        includeSubpackages: Boolean,
    ): Collection<CjFile> {
        val snapshot = packageIndexCache.getSourcePackageSnapshot()
        val candidates = ArrayList<CangJieFileBasedDeclarationProvider>()
        if (!includeSubpackages) {
            snapshot.byPackage[packageFqName]?.forEach { vf ->
                ProgressManager.checkCanceled()
                providerForPhysicalFile(vf)?.let(candidates::add)
            }
        } else {
            for ((pkg, files) in snapshot.byPackage) {
                if (pkg == packageFqName || pkg.startsWith(packageFqName)) {
                    for (vf in files) {
                        ProgressManager.checkCanceled()
                        providerForPhysicalFile(vf)?.let(candidates::add)
                    }
                }
            }
        }
        for (file in snapshot.nonPhysicalFiles) {
            if (isNonPhysicalFileInScope(file)) {
                val pkg = file.packageFqName
                if (pkg == packageFqName || (includeSubpackages && pkg.startsWith(packageFqName))) {
                    candidates.add(CangJieFileBasedDeclarationProvider(file))
                }
            }
        }
        return candidates.flatMap { it.getPackageFiles(packageFqName, organizationName, includeSubpackages) }.distinct()
    }

    override fun findFilesForFacadeByPackage(packageFqName: FqName): Collection<CjFile> =
        providersForPackage(packageFqName).flatMapTo(mutableListOf()) { it.findFilesForFacadeByPackage(packageFqName) }

    override fun findFilesForFacade(facadeFqName: FqName): Collection<CjFile> =
        providersForPackage(facadeFqName.parent()).flatMapTo(mutableListOf()) { it.findFilesForFacade(facadeFqName) }

    override fun findInternalFilesForFacade(facadeFqName: FqName): Collection<CjFile> =
        providersForPackage(facadeFqName.parent()).flatMapTo(mutableListOf()) { it.findInternalFilesForFacade(facadeFqName) }

    override fun computePackageNames(): Set<String> {
        val snapshot = packageIndexCache.getSourcePackageSnapshot()
        val result = linkedSetOf<String>()
        for ((pkg, files) in snapshot.byPackage) {
            ProgressManager.checkCanceled()
            if (files.any { it.isValid && scope.contains(it) }) {
                result.add(pkg.asString())
            }
        }
        for (file in snapshot.nonPhysicalFiles) {
            if (isNonPhysicalFileInScope(file)) {
                result.add(file.packageFqName.asString())
            }
        }
        return result
    }

    override val hasSpecificClassifierPackageNamesComputation: Boolean
        get() = allSourceProviders().any { it.hasSpecificClassifierPackageNamesComputation }

    override fun computePackageNamesWithTopLevelClassifiers(): Set<String>? =
        allSourceProviders().flatMapToNullableSet { it.computePackageNamesWithTopLevelClassifiers() }

    override val hasSpecificCallablePackageNamesComputation: Boolean
        get() = allSourceProviders().any { it.hasSpecificCallablePackageNamesComputation }

    override fun computePackageNamesWithTopLevelCallables(): Set<String>? =
        allSourceProviders().flatMapToNullableSet { it.computePackageNamesWithTopLevelCallables() }
}

/**
 * 按包名对 compiled/builtins `.cjo` 声明 provider 惰性分桶，源码侧委托给 [CaIdeIndexedSourceDeclarationProvider]。
 *
 * 直接持有项目级共享的 [CaIdeProjectPackageIndexCache.CompiledPackageSnapshot]，
 * 仅在具体包被查询时才为该包内落在 [scope] 中的 `.cjo` 文件调用 `psiManager.findFile` 并构造单文件 provider，
 * 避免在 `createDeclarationProvider` 阶段预先物化全部 ~100+ 个 stdlib/库 `.cjo` PSI。
 */
private class CaIdePackageBucketedDeclarationProvider(
    project: Project,
    private val scope: GlobalSearchScope,
    private val compiledSnapshot: CaIdeProjectPackageIndexCache.CompiledPackageSnapshot,
    private val sourceProvider: CangJieDeclarationProvider,
) : CangJieDeclarationProvider {
    private val psiManager: PsiManager = PsiManager.getInstance(project)
    private val compiledProvidersByFile = ConcurrentHashMap<VirtualFile, CangJieDeclarationProvider>()

    private fun compiledProviderFor(file: VirtualFile, precomputedPackageFqName: FqName?): CangJieDeclarationProvider? {
        if (!file.isValid || !scope.contains(file)) return null
        compiledProvidersByFile[file]?.let { return it }
        val cjFile = psiManager.findFile(file) as? CjFile ?: return null
        val created = if (precomputedPackageFqName != null) {
            CangJieFileBasedDeclarationProvider(cjFile, precomputedPackageFqName)
        } else {
            CangJieFileBasedDeclarationProvider(cjFile)
        }
        return compiledProvidersByFile.putIfAbsent(file, created) ?: created
    }

    private fun providersForPackage(packageFqName: FqName): List<CangJieDeclarationProvider> {
        val compiledFiles = compiledSnapshot.byPackage[packageFqName]
        if (compiledFiles.isNullOrEmpty()) return listOf(sourceProvider)
        val result = ArrayList<CangJieDeclarationProvider>(compiledFiles.size + 1)
        result.add(sourceProvider)
        for (file in compiledFiles) {
            ProgressManager.checkCanceled()
            compiledProviderFor(file, packageFqName)?.let(result::add)
        }
        return result
    }

    private fun allProviders(): List<CangJieDeclarationProvider> {
        val result = ArrayList<CangJieDeclarationProvider>(compiledSnapshot.allFiles.size + 1)
        result.add(sourceProvider)
        for ((file, pkg) in compiledSnapshot.allFiles) {
            ProgressManager.checkCanceled()
            compiledProviderFor(file, pkg)?.let(result::add)
        }
        return result
    }

    override fun getClassLikeDeclarationByClassId(classId: ClassId): CjClassLikeDeclaration? =
        providersForPackage(classId.packageFqName).firstNotNullOfOrNull { it.getClassLikeDeclarationByClassId(classId) }

    override fun getAllClassesByClassId(classId: ClassId): Collection<CjTypeStatement> =
        providersForPackage(classId.packageFqName).flatMap { it.getAllClassesByClassId(classId) }

    override fun getAllTypeAliasesByClassId(classId: ClassId): Collection<CjTypeAlias> =
        providersForPackage(classId.packageFqName).flatMap { it.getAllTypeAliasesByClassId(classId) }

    override fun getTopLevelCangJieClassLikeDeclarationNamesInPackage(packageFqName: FqName): Set<Name> =
        providersForPackage(packageFqName).flatMapTo(mutableSetOf()) {
            it.getTopLevelCangJieClassLikeDeclarationNamesInPackage(packageFqName)
        }

    override fun getTopLevelProperties(callableId: CallableId): Collection<CjProperty> =
        providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelProperties(callableId) }

    override fun getTopLevelPatternBindings(callableId: CallableId): Collection<CjNamedPattern> =
        providersForPackage(callableId.packageName).flatMap { it.getTopLevelPatternBindings(callableId) }

    override fun getTopLevelFunctions(callableId: CallableId): Collection<CjNamedFunction> =
        providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelFunctions(callableId) }

    override fun getTopLevelMacros(callableId: CallableId): Collection<CjMacroDeclaration> =
        providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelMacros(callableId) }

    override fun getTopLevelEnumConstructors(callableId: CallableId): Collection<CjEnumConstructor> =
        providersForPackage(callableId.packageName).flatMap { it.getTopLevelEnumConstructors(callableId) }.distinct()

    override fun getTopLevelEnumConstructorNamesInPackage(packageFqName: FqName): Set<Name> =
        providersForPackage(packageFqName).flatMapTo(linkedSetOf()) {
            it.getTopLevelEnumConstructorNamesInPackage(packageFqName)
        }

    override fun getTopLevelCallableFiles(callableId: CallableId): Collection<CjFile> =
        providersForPackage(callableId.packageName).flatMapTo(mutableListOf()) { it.getTopLevelCallableFiles(callableId) }

    override fun getTopLevelExtends(): Collection<CjExtend> =
        allProviders().flatMapTo(mutableListOf()) { it.getTopLevelExtends() }

    override fun getTopLevelExtendFiles(): Collection<CjFile> =
        allProviders().flatMapTo(mutableListOf()) { it.getTopLevelExtendFiles() }

    override fun getTopLevelCallableNamesInPackage(packageFqName: FqName): Set<Name> =
        providersForPackage(packageFqName).flatMapTo(mutableSetOf()) {
            it.getTopLevelCallableNamesInPackage(packageFqName)
        }

    override fun getPackageFiles(
        packageFqName: FqName,
        organizationName: Name?,
        includeSubpackages: Boolean,
    ): Collection<CjFile> {
        val candidates = if (!includeSubpackages) {
            providersForPackage(packageFqName)
        } else {
            ArrayList<CangJieDeclarationProvider>(9).apply {
                add(sourceProvider)
                for ((pkg, files) in compiledSnapshot.byPackage) {
                    if (pkg == packageFqName || pkg.startsWith(packageFqName)) {
                        for (file in files) {
                            ProgressManager.checkCanceled()
                            compiledProviderFor(file, pkg)?.let(::add)
                        }
                    }
                }
            }
        }
        return candidates.flatMap { it.getPackageFiles(packageFqName, organizationName, includeSubpackages) }.distinct()
    }

    override fun findFilesForFacadeByPackage(packageFqName: FqName): Collection<CjFile> =
        providersForPackage(packageFqName).flatMapTo(mutableListOf()) { it.findFilesForFacadeByPackage(packageFqName) }

    override fun findFilesForFacade(facadeFqName: FqName): Collection<CjFile> =
        providersForPackage(facadeFqName.parent()).flatMapTo(mutableListOf()) { it.findFilesForFacade(facadeFqName) }

    override fun findInternalFilesForFacade(facadeFqName: FqName): Collection<CjFile> =
        providersForPackage(facadeFqName.parent()).flatMapTo(mutableListOf()) { it.findInternalFilesForFacade(facadeFqName) }

    override fun computePackageNames(): Set<String>? {
        val sourceNames = sourceProvider.computePackageNames() ?: return null
        val result = linkedSetOf<String>()
        result.addAll(sourceNames)
        for ((pkg, files) in compiledSnapshot.byPackage) {
            ProgressManager.checkCanceled()
            if (files.any { it.isValid && scope.contains(it) }) {
                result.add(pkg.asString())
            }
        }
        return result
    }

    override val hasSpecificClassifierPackageNamesComputation: Boolean
        get() = allProviders().any { it.hasSpecificClassifierPackageNamesComputation }

    override fun computePackageNamesWithTopLevelClassifiers(): Set<String>? =
        allProviders().flatMapToNullableSet { it.computePackageNamesWithTopLevelClassifiers() }

    override val hasSpecificCallablePackageNamesComputation: Boolean
        get() = allProviders().any { it.hasSpecificCallablePackageNamesComputation }

    override fun computePackageNamesWithTopLevelCallables(): Set<String>? =
        allProviders().flatMapToNullableSet { it.computePackageNamesWithTopLevelCallables() }
}
