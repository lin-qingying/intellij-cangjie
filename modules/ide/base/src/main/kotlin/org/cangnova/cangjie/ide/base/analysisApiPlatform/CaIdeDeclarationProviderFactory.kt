@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import org.cangnova.cangjie.analysis.api.platform.CaDeserializedDeclarationsOrigin
import org.cangnova.cangjie.analysis.api.platform.CaPlatformSettings
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieCompositeDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProviderFactory
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProviderMerger
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieEmptyDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieFileBasedDeclarationProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.name.CallableId
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjClassLikeDeclaration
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

/**
 * IDE 平台的主声明 provider 工厂。
 *
 * 组织方式参考 Kotlin `IdeKotlinDeclarationProviderFactory`：
 * 工厂只负责基于作用域构造 provider，不把 XML 注册、包查询、注解查询揉到同一个实现中。
 */
class CaIdeDeclarationProviderFactory(
    private val project: Project,
) : CangJieDeclarationProviderFactory {
    override fun createDeclarationProvider(scope: GlobalSearchScope, contextualModule: CaModule?): CangJieDeclarationProvider {
        // IDE 宿主在 STUBS 模式下为库/全局作用域收集 `.cjo` stub 声明；
        // 但源码模块（CaSourceModule）的 declaration provider 服务于 LLCangJieSourceSymbolProvider，
        // 绝不能混入 compiled `.cjo` 文件，否则源码解析器会抛出 Binary PSI 断言异常。
        val includeCompiledFiles =
            contextualModule !is CaSourceModule &&
                CaPlatformSettings.getInstance(project).deserializedDeclarationsOrigin == CaDeserializedDeclarationsOrigin.STUBS
        val files = CaIdeScopeCangJieFileCollector(project).collectWithPackageFacts(
            scope,
            includeCompiledFiles = includeCompiledFiles,
        )
        if (files.isEmpty()) return CangJieEmptyDeclarationProvider
        if (files.size == 1) {
            val (file, precomputedPackageFqName) = files.single()
            return if (precomputedPackageFqName != null) {
                CangJieFileBasedDeclarationProvider(file, precomputedPackageFqName)
            } else {
                CangJieFileBasedDeclarationProvider(file)
            }
        }

        // 将已从 binary header 预解析出包名的 compiled 文件按包名分桶（O(1) 定位），
        // 避免每次跨包符号查找线性扫描全部 ~100+ 个 stdlib `.cjo` 文件并反复调用 psiManager.findFile。
        val compiledByPackage = LinkedHashMap<FqName, MutableList<CangJieDeclarationProvider>>()
        val dynamicSourceProviders = ArrayList<CangJieDeclarationProvider>()
        val allProviders = ArrayList<CangJieDeclarationProvider>(files.size)

        for ((file, precomputedPackageFqName) in files) {
            if (precomputedPackageFqName != null) {
                val provider = CangJieFileBasedDeclarationProvider(file, precomputedPackageFqName)
                compiledByPackage.getOrPut(precomputedPackageFqName) { ArrayList(1) }.add(provider)
                allProviders.add(provider)
            } else {
                val provider = CangJieFileBasedDeclarationProvider(file)
                dynamicSourceProviders.add(provider)
                allProviders.add(provider)
            }
        }

        if (compiledByPackage.isEmpty()) {
            return CangJieCompositeDeclarationProvider.create(allProviders)
        }

        return CaIdePackageBucketedDeclarationProvider(
            compiledByPackage = compiledByPackage,
            dynamicSourceProviders = dynamicSourceProviders,
            allProviders = allProviders,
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
 * 按包名对 compiled/builtins `.cjo` 声明 provider 分桶，源码文件仍动态读取当前包声明。
 *
 * `.cjo` 文件的包身份在创建时由 binary header 唯一确定；按包名分桶后，所有按 `ClassId`、
 * `CallableId`、`packageFqName` 的查询只需访问匹配包的 compiled provider + 少量源码 provider，
 * 避免全量遍历所有库/stdlib `.cjo` 文件。
 */
private class CaIdePackageBucketedDeclarationProvider(
    private val compiledByPackage: Map<FqName, List<CangJieDeclarationProvider>>,
    private val dynamicSourceProviders: List<CangJieDeclarationProvider>,
    private val allProviders: List<CangJieDeclarationProvider>,
) : CangJieDeclarationProvider {
    private fun providersForPackage(packageFqName: FqName): List<CangJieDeclarationProvider> {
        val compiled = compiledByPackage[packageFqName]
        if (compiled.isNullOrEmpty()) return dynamicSourceProviders
        if (dynamicSourceProviders.isEmpty()) return compiled
        return ArrayList<CangJieDeclarationProvider>(dynamicSourceProviders.size + compiled.size).apply {
            addAll(dynamicSourceProviders)
            addAll(compiled)
        }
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
        allProviders.flatMapTo(mutableListOf()) { it.getTopLevelExtends() }

    override fun getTopLevelExtendFiles(): Collection<CjFile> =
        allProviders.flatMapTo(mutableListOf()) { it.getTopLevelExtendFiles() }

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
            ArrayList<CangJieDeclarationProvider>(dynamicSourceProviders.size + 8).apply {
                addAll(dynamicSourceProviders)
                for ((pkg, providers) in compiledByPackage) {
                    if (pkg == packageFqName || pkg.startsWith(packageFqName)) {
                        addAll(providers)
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

    override fun computePackageNames(): Set<String>? =
        allProviders.flatMapToNullableSet { it.computePackageNames() }

    override val hasSpecificClassifierPackageNamesComputation: Boolean
        get() = allProviders.any { it.hasSpecificClassifierPackageNamesComputation }

    override fun computePackageNamesWithTopLevelClassifiers(): Set<String>? =
        allProviders.flatMapToNullableSet { it.computePackageNamesWithTopLevelClassifiers() }

    override val hasSpecificCallablePackageNamesComputation: Boolean
        get() = allProviders.any { it.hasSpecificCallablePackageNamesComputation }

    override fun computePackageNamesWithTopLevelCallables(): Set<String>? =
        allProviders.flatMapToNullableSet { it.computePackageNamesWithTopLevelCallables() }
}
