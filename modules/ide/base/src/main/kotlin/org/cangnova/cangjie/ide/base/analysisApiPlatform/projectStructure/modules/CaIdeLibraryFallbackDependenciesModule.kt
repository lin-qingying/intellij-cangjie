@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.ProjectScope
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryFallbackDependenciesModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider
import org.cangnova.cangjie.platform.TargetPlatform

/**
 * IDE 中的库兜底依赖模块。
 *
 * 契约见 [CaLibraryFallbackDependenciesModule]：内容范围是"项目里除被兜底库以外的所有库"，
 * 自身不携带任何依赖边。可见性完全由内容范围表达，依赖边保持为空——
 * 这也是 Kotlin `KaLibraryFallbackDependenciesModuleImpl` 的形态。
 */
internal class CaIdeLibraryFallbackDependenciesModule(
    project: Project,
    override val dependentLibrary: CaLibraryModule,
    private val ownerStableName: String,
    override val targetPlatform: TargetPlatform,
) : CaIdeMutableModule(project, { emptyList() }, includeLibrariesInScope = true), CaLibraryFallbackDependenciesModule {
    override val stableModuleName: String
        get() = "$ownerStableName.fallback"

    override val isResolvable: Boolean
        get() = false

    override val baseContentScope: GlobalSearchScope
        get() = CaIdeLibraryFallbackDependenciesScope(project, dependentLibrary)

    override val moduleDescription: String
        get() = "IDE fallback dependencies of ${dependentLibrary.libraryName}"
}

/**
 * "项目全部库 − 被兜底库 − builtins 覆盖的库"的内容范围。
 *
 * 用谓词而不是枚举构造：
 * - `ProjectScope.getLibrariesScope` 同时覆盖库的 classes 与 sources；
 * - 减去 `dependentLibrary.contentScope` 才有 Kotlin 的"覆盖其它库"语义；
 * - 减去 builtins 根，避免 SDK 标准库同时经 builtins 通道与库通道反序列化两次
 *   （那会触发 `classifierRedeclarationAmbiguity` / `AMBIGUOUS_USE`）。
 *
 * `isInBuiltinRoot` 只做根路径前缀判断，不枚举 SDK 目录，因此可以在 session 构造期安全求值。
 */
private class CaIdeLibraryFallbackDependenciesScope(
    private val owningProject: Project,
    private val dependentLibrary: CaLibraryModule,
) : GlobalSearchScope(owningProject) {
    private val projectLibraries: GlobalSearchScope by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ProjectScope.getLibrariesScope(owningProject)
    }

    override fun contains(file: VirtualFile): Boolean {
        if (dependentLibrary.contentScope.contains(file)) return false
        if (!projectLibraries.contains(file)) return false
        return !BuiltinsVirtualFileProvider.getInstance().isInBuiltinRoot(file, owningProject)
    }

    override fun isSearchInModuleContent(module: Module): Boolean = false

    override fun isSearchInLibraries(): Boolean = true

    override fun getProject(): Project? = owningProject

    override fun toString(): String =
        "CangJie IDE fallback dependencies scope for `${dependentLibrary.libraryName}`"
}
