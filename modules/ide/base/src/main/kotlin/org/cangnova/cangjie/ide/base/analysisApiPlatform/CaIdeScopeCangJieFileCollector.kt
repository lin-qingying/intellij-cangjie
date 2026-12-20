@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import org.cangnova.cangjie.analysis.api.decompiled.CaDecompiledBinaryIndex
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaBuiltinsModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.lang.declarations.CangJieBuiltInFileType
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.utils.isCangJieFileType
import java.util.concurrent.CancellationException

/**
 * 按作用域收集 IDE 可见的仓颉文件。
 *
 * 组织方式对齐 Kotlin Analysis API 的平台层：
 * - declaration/package/annotation provider 不各自发明文件发现逻辑；
 * - source 侧只读取 project-structure 暴露的 source items；
 * - compiled 侧只走 decompiled index + decompiled PSI，并附带已解析的 binary header 包名。
 */
internal class CaIdeScopeCangJieFileCollector(
    private val project: Project,
) {
    /** 作用域内可见的单个仓颉文件；[precomputedPackageFqName] 非空时表示来自 binary header 索引。 */
    internal data class CollectedFile(
        val file: CjFile,
        val precomputedPackageFqName: FqName? = null,
    )

    private val psiManager: PsiManager = PsiManager.getInstance(project)
    private val projectStructureProvider: CaModuleProvider = CaModuleProvider.getInstance(project)
    private val decompiledBinaryIndex: CaDecompiledBinaryIndex? = try {
        CaDecompiledBinaryIndex.getInstance(project)
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    fun collect(scope: GlobalSearchScope, includeCompiledFiles: Boolean = true): List<CjFile> =
        collectWithPackageFacts(scope, includeCompiledFiles).map(CollectedFile::file)

    /**
     * 收集作用域内可见的仓颉文件；对 compiled/builtins `.cjo` 文件附带 binary index 已解析的包名，
     * 避免 declaration provider 每次按包过滤时物化所有 `.cjo` 的反编译 stub 树。
     */
    fun collectWithPackageFacts(scope: GlobalSearchScope, includeCompiledFiles: Boolean = true): List<CollectedFile> {
        val files = linkedMapOf<CjFile, FqName?>()
        collectSourceFiles(scope, files)
        if (includeCompiledFiles) {
            collectCompiledFiles(scope, files)
        }
        return files.entries.map { (file, packageFqName) -> CollectedFile(file, packageFqName) }
    }

    private fun collectSourceFiles(scope: GlobalSearchScope, destination: MutableMap<CjFile, FqName?>) {
        projectStructureProvider.allSourceFiles.forEach { item ->
            collectFromFileSystemItem(item, scope, destination)
        }
    }

    private fun collectCompiledFiles(scope: GlobalSearchScope, destination: MutableMap<CjFile, FqName?>) {
        val binaryIndex = decompiledBinaryIndex ?: return

        projectStructureProvider.allModules.forEach { module ->
            when (module) {
                is CaLibraryModule -> {
                    binaryIndex.getLibraryPackages(module, scope).forEach { (packageFqName, binaryFile) ->
                        val cjFile = psiManager.findFile(binaryFile) as? CjFile ?: return@forEach
                        destination.putIfAbsent(cjFile, packageFqName)
                    }
                    // 兼容存在无法由 package index 覆盖的 stub-origin 源文件（如有）
                    binaryIndex.getBinaryFiles(module)
                        .asSequence()
                        .filter(scope::contains)
                        .forEach { binaryFile ->
                            val cjFile = psiManager.findFile(binaryFile) as? CjFile ?: return@forEach
                            if (cjFile !in destination) {
                                destination[cjFile] = binaryIndex.findLibraryPackageFqName(module, binaryFile)
                            }
                        }
                }

                is CaBuiltinsModule -> {
                    binaryIndex.getBuiltinsPackages(module, scope).forEach { (packageFqName, binaryFile) ->
                        val cjFile = psiManager.findFile(binaryFile) as? CjFile ?: return@forEach
                        destination.putIfAbsent(cjFile, packageFqName)
                    }
                    binaryIndex.getBinaryFiles(module)
                        .asSequence()
                        .filter(scope::contains)
                        .forEach { binaryFile ->
                            val cjFile = psiManager.findFile(binaryFile) as? CjFile ?: return@forEach
                            if (cjFile !in destination) {
                                destination[cjFile] = binaryIndex.readPackageFqName(binaryFile)
                            }
                        }
                }
            }
        }
    }

    private fun collectFromFileSystemItem(
        item: PsiFileSystemItem,
        scope: GlobalSearchScope,
        destination: MutableMap<CjFile, FqName?>,
    ) {
        when (item) {
            is CjFile -> collectFile(item, scope, destination)
            is PsiFile -> (item as? CjFile)?.let { collectFile(it, scope, destination) }
            is PsiDirectory -> {
                VfsUtilCore.iterateChildrenRecursively(item.virtualFile, null) { virtualFile ->
                    ProgressManager.checkCanceled()
                    if (virtualFile.isDirectory || !virtualFile.isCangJieScopeCandidate()) {
                        return@iterateChildrenRecursively true
                    }
                    if (!scope.contains(virtualFile)) {
                        return@iterateChildrenRecursively true
                    }
                    (psiManager.findFile(virtualFile) as? CjFile)?.let { file ->
                        destination.putIfAbsent(file, null)
                    }
                    true
                }
            }
        }
    }

    private fun collectFile(file: CjFile, scope: GlobalSearchScope, destination: MutableMap<CjFile, FqName?>) {
        // 显式文件入口同样排除 sidecar，不能只依赖目录遍历的候选过滤。
        if (file.isDeclarationFile) return
        val virtualFile = file.virtualFile
        if (virtualFile == null || scope.contains(virtualFile)) {
            destination.putIfAbsent(file, null)
        }
    }

    /**
     * 故意不收集 `.cj.d`：它仅为实际选中 `.cjo` 提供注解，不注册第二套库声明。
     * 打开态 PSI 与语法高亮由声明文件类型承载，与声明提供者聚合无关。
     */
    private fun VirtualFile.isCangJieScopeCandidate(): Boolean {
        return fileType == CangJieBuiltInFileType ||
            extension.equals("cjo", ignoreCase = true) ||
            isCangJieFileType()
    }
}
