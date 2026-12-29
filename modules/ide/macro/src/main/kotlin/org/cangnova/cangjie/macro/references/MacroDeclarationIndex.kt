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

package org.cangnova.cangjie.macro.references

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.cangnova.cangjie.lang.CangJieFileType
import org.cangnova.cangjie.ide.base.index.CangJieStubIndexKeys
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjImportItem
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name

/** 宏解析、completion 共用的宿主 stub-index 访问层。 */
internal object MacroDeclarationIndex {
    private val visibleDeclarationsCacheKey =
        Key.create<com.intellij.psi.util.CachedValue<List<VisibleMacroDeclaration>>>("cangjie.macro.visible.declarations")

    fun findByName(project: Project, name: String): List<CjMacroDeclaration> {
        if (DumbService.isDumb(project)) return emptyList()

        return StubIndex.getElements(
            CangJieStubIndexKeys.TOP_LEVEL_MACRO,
            name,
            project,
            GlobalSearchScope.allScope(project),
            CjDeclaration::class.java,
        ).filterIsInstance<CjMacroDeclaration>()
            .filter(::isEligibleMacroDeclaration)
    }

    fun all(project: Project): List<CjMacroDeclaration> {
        if (DumbService.isDumb(project)) return emptyList()

        val index = StubIndex.getInstance()
        val scope = GlobalSearchScope.allScope(project)
        return index.getAllKeys(CangJieStubIndexKeys.TOP_LEVEL_MACRO, project)
            .flatMap { name ->
                com.intellij.openapi.progress.ProgressManager.checkCanceled()
                StubIndex.getElements(
                    CangJieStubIndexKeys.TOP_LEVEL_MACRO,
                    name,
                    project,
                    scope,
                    CjDeclaration::class.java,
                ).filterIsInstance<CjMacroDeclaration>()
                    .filter(::isEligibleMacroDeclaration)
            }
            .distinct()
    }

    /** 返回宏包 API 视图，包含通过 public/protected import 暴露的宏别名。 */
    fun allVisible(project: Project): List<VisibleMacroDeclaration> {
        if (DumbService.isDumb(project)) return emptyList()

        return CachedValuesManager.getManager(project).getCachedValue(
            project,
            visibleDeclarationsCacheKey,
            {
                CachedValueProvider.Result.create(
                    buildVisibleDeclarations(project),
                    // 可见声明和重导出关系来自 PSI；任何 PSI 修改都可能改变跨文件解析结果。
                    PsiModificationTracker.getInstance(project),
                    ProjectRootModificationTracker.getInstance(project),
                )
            },
            false,
        )
    }

    private fun buildVisibleDeclarations(project: Project): List<VisibleMacroDeclaration> {
        val visibleByFqName = linkedMapOf<MacroVisibleName, MutableList<CjMacroDeclaration>>()
        for (declaration in all(project)) {
            com.intellij.openapi.progress.ProgressManager.checkCanceled()
            if (!declaration.isPublicMacroPackageDeclaration()) continue
            val fqName = declaration.fqName ?: continue
            val organizationName = declaration.containingCjFile.packageDirective?.organizationName
            visibleByFqName.getOrPut(MacroVisibleName(fqName, organizationName)) { mutableListOf() }.add(declaration)
        }

        // 若项目与库中不存在任何公开宏声明，则不可能存在宏重导出，直接短路避免遍历 allScope 的全部 .cj 文件。
        if (visibleByFqName.isEmpty()) return emptyList()

        // 同名宏同时存在源码声明与编译产物（.cjo）时，优先源码声明，避免已编译产物造成多目标歧义。
        for (declarations in visibleByFqName.values) {
            val sourceDeclarations = declarations.filter { !it.containingCjFile.isCompiled }
            if (sourceDeclarations.isNotEmpty() && sourceDeclarations.size < declarations.size) {
                declarations.clear()
                declarations.addAll(sourceDeclarations)
            }
        }

        val psiManager = PsiManager.getInstance(project)
        val reexports = FileTypeIndex.getFiles(CangJieFileType.INSTANCE, GlobalSearchScope.allScope(project))
            .asSequence()
            .onEach { com.intellij.openapi.progress.ProgressManager.checkCanceled() }
            .filterNot(::isInsideMacroBuildDirectory)
            .filterNot { org.cangnova.cangjie.CjSourceKind.isMacroCallOutputFileName(it.name) }
            .mapNotNull { psiManager.findFile(it) as? CjFile }
            .filterNot { it.isDeclarationFile || it.sourceKind == org.cangnova.cangjie.CjSourceKind.MACRO_CALL }
            .filter { it.packageDirective?.isMacroPackage == true }
            .flatMap { file ->
                val exportingPackage = file.packageFqName
                val exportingOrganizationName = file.packageDirective?.organizationName
                file.importDirectives.asSequence()
                    .filter { directive ->
                        directive.hasModifier(CjTokens.PUBLIC_KEYWORD) ||
                            directive.hasModifier(CjTokens.PROTECTED_KEYWORD)
                    }
                    .flatMap { it.importItems.asSequence() }
                    .filter { item -> item.isValidImport }
                    .mapNotNull { item -> item.toMacroReexport(exportingPackage, exportingOrganizationName) }
            }
            .toList()

        // 每轮把已知的真实宏声明沿 public import 边投影到导出包；循环导入由有限的 FQ 名集合收敛。
        var changed: Boolean
        do {
            changed = false
            for (reexport in reexports) {
                val targets = if (reexport.isAllUnder) {
                    visibleByFqName.entries
                        .asSequence()
                        .filter { (name, _) ->
                            name.fqName.parent() == reexport.importedPackage &&
                                (reexport.importedOrganizationName == null ||
                                    name.organizationName == reexport.importedOrganizationName)
                        }
                        .flatMap { (visibleFqName, declarations) ->
                            declarations.asSequence().map { visibleFqName.fqName.shortName().asString() to it }
                        }
                        .toList()
                } else {
                    val importedFqName = reexport.importedPackage.child(Name.identifier(requireNotNull(reexport.importedName)))
                    visibleByFqName.entries
                        .asSequence()
                        .filter { (name, _) ->
                            name.fqName == importedFqName &&
                                (reexport.importedOrganizationName == null ||
                                    name.organizationName == reexport.importedOrganizationName)
                        }
                        .flatMap { (_, declarations) -> declarations.asSequence().map { reexport.importedName to it } }
                        .toList()
                }

                for ((targetVisibleName, target) in targets) {
                    val exportedName = if (reexport.isAllUnder) {
                        targetVisibleName
                    } else {
                        requireNotNull(reexport.exportedName)
                    }
                    val projectedName = MacroVisibleName(
                        reexport.exportingPackage.child(Name.identifier(exportedName)),
                        reexport.exportingOrganizationName,
                    )
                    val declarations = visibleByFqName.getOrPut(projectedName) { mutableListOf() }
                    if (target !in declarations) {
                        declarations += target
                        changed = true
                    }
                }
            }
        } while (changed)

        return visibleByFqName.flatMap { (fqName, declarations) ->
            declarations.map { VisibleMacroDeclaration(fqName.fqName, fqName.organizationName, it) }
        }
    }

    /** 过滤掉 `.cj.d` 声明侧车、`.macrocall` 宏展开输出和 `.macro-build` 临时编译缓存中的宏声明。 */
    private fun isEligibleMacroDeclaration(declaration: CjMacroDeclaration): Boolean {
        val file = declaration.containingFile as? CjFile ?: return false
        if (file.isDeclarationFile ||
            file.sourceKind == org.cangnova.cangjie.CjSourceKind.MACRO_CALL ||
            org.cangnova.cangjie.CjSourceKind.isMacroCallOutputFileName(file.name)
        ) {
            return false
        }
        val virtualFile = file.virtualFile
        if (virtualFile != null && isInsideMacroBuildDirectory(virtualFile)) return false
        return true
    }

    private fun isInsideMacroBuildDirectory(virtualFile: VirtualFile): Boolean {
        var dir = virtualFile.parent
        while (dir != null) {
            if (dir.name == ".macro-build") return true
            dir = dir.parent
        }
        return false
    }
}

/** 一个宏声明在具体宏包 API 下可见的名称；声明仍指向最初的真实 PSI 定义。 */
internal data class VisibleMacroDeclaration(
    val visibleFqName: FqName,
    val organizationName: Name?,
    val declaration: CjMacroDeclaration,
)

/** 组织名是包身份的一部分，避免同名 package 的不同模块在索引投影中互相覆盖。 */
private data class MacroVisibleName(
    val fqName: FqName,
    val organizationName: Name?,
)

private data class MacroReexport(
    val exportingPackage: FqName,
    val exportingOrganizationName: Name?,
    val importedPackage: FqName,
    val importedOrganizationName: Name?,
    val importedName: String?,
    val exportedName: String?,
    val isAllUnder: Boolean,
)

private fun CjImportItem.toMacroReexport(
    exportingPackage: FqName,
    exportingOrganizationName: Name?,
): MacroReexport? {
    val importedFqName = importedFqName ?: return null
    val importedPackage = if (isAllUnder) importedFqName else importedFqName.parent()
    return MacroReexport(
        exportingPackage = exportingPackage,
        exportingOrganizationName = exportingOrganizationName,
        importedPackage = importedPackage,
        importedOrganizationName = organizationName,
        importedName = importedFqName.shortName().asString().takeUnless { isAllUnder },
        exportedName = (aliasName ?: importedFqName.shortName().asString()).takeUnless { isAllUnder },
        isAllUnder = isAllUnder,
    )
}
