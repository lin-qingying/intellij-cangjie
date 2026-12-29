package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileSystemItem
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider
import org.cangnova.cangjie.lang.declarations.CangJieBuiltInFileType

/**
 * 对位 Kotlin `CandidateCollector`。
 *
 * 仓颉 IDE 当前不依赖 Kotlin 那套 Workspace Model entity 候选，
 * 但仍显式保留候选收集层，避免 provider 直接把文件分类逻辑写死。
 */
internal object CaIdeCandidateCollector {
    fun collectCandidates(
        item: PsiFileSystemItem,
        state: CaIdeProjectStructureState,
    ): Sequence<CaModuleCandidate> {
        val virtualFile = item.virtualFile
            ?: return sequenceOf(CaModuleCandidate.NotUnderContentRoot(item))

        return sequence {
            yieldAll(collectBuiltinsCandidates(virtualFile, state))
            yieldAll(collectCandidatesByVirtualFile(item, virtualFile, state))
        }
    }

    /**
     * builtins 候选按根路径包含判断，不走 `contentScope`。
     *
     * `CaIdeBuiltinsModule.contentScope` 每次访问都会重新遍历整个 SDK 目录
     * （`BuiltinsVirtualFileProvider.createBuiltinsScope`），而本方法在 PSI 侧收集候选时对每个文件调用；
     * 更糟的是 `.cjo` stub 构建期间对 builtins 范围的查询会同线程重入 builtins session 创建。
     */
    private fun collectBuiltinsCandidates(
        virtualFile: VirtualFile,
        state: CaIdeProjectStructureState,
    ): Collection<CaModuleCandidate> {
        val builtinsModules = state.getBuiltinsModules()
        if (builtinsModules.isEmpty()) return emptyList()

        val provider = BuiltinsVirtualFileProvider.getInstance()
        return builtinsModules
            .filter { builtinsModule -> provider.isInBuiltinRoot(virtualFile, builtinsModule.project) }
            .map(CaModuleCandidate::FixedModule)
    }

    private fun collectCandidatesByVirtualFile(
        item: PsiFileSystemItem,
        virtualFile: VirtualFile,
        state: CaIdeProjectStructureState,
    ): Collection<CaModuleCandidate> {
        if (state.isInLibrarySource(virtualFile)) {
            return listOf(CaModuleCandidate.LibrarySourceFile(virtualFile))
        }

        if (state.isInLibraryClasses(virtualFile)) {
            return listOf(CaModuleCandidate.LibraryBinaryFile(virtualFile))
        }

        if (virtualFile.fileType !is CangJieBuiltInFileType) {
            val sourceRoot = state.getSourceRootForFile(virtualFile)
            if (sourceRoot != null && state.isInSource(virtualFile)) {
                return listOf(CaModuleCandidate.SourceRoot(sourceRoot))
            }
        }

        return listOf(CaModuleCandidate.NotUnderContentRoot(item))
    }
}
