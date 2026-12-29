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
import org.cangnova.cangjie.CjSourceKind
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
     * 仅收集作用域内可见的源码 `.cj` 文件（跳过 compiled/builtins 索引）。
     */
    fun collectSourceFiles(scope: GlobalSearchScope): List<CjFile> {
        val files = linkedMapOf<CjFile, FqName?>()
        collectSourceFiles(scope, files)
        return files.keys.toList()
    }

    /**
     * 仅收集已注册的非物理（内存态 / 无 VFS ID）源码文件；不触发 VFS 目录遍历。
     * 用于在 StubIndex 快路径中补全尚未落盘的临时内存文件。
     */
    fun collectNonPhysicalSourceFiles(scope: GlobalSearchScope): List<CjFile> {
        val result = ArrayList<CjFile>()
        projectStructureProvider.allSourceFiles.forEach { item ->
            val file = item as? CjFile ?: return@forEach
            if (file.isDeclarationFile || file.isCompiled || file.isMacroCallOutputFile()) return@forEach
            val virtualFile = file.virtualFile
            val isIndexedPhysical = file.isPhysical && virtualFile is com.intellij.openapi.vfs.VirtualFileWithId
            if (isIndexedPhysical) return@forEach
            if (virtualFile == null || scope.contains(virtualFile)) {
                result.add(file)
            }
        }
        return result
    }

    /**
     * 仅收集作用域内可见的 compiled/builtins `.cjo` 文件及预解析包名（不扫描源码目录）。
     */
    fun collectCompiledWithPackageFacts(scope: GlobalSearchScope): List<CollectedFile> {
        val files = linkedMapOf<CjFile, FqName?>()
        collectCompiledFiles(scope, files)
        return files.entries.map { (file, packageFqName) -> CollectedFile(file, packageFqName) }
    }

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
                VfsUtilCore.iterateChildrenRecursively(
                    item.virtualFile,
                    { dirOrFile -> !dirOrFile.isDirectory || dirOrFile.name != ".macro-build" },
                ) { virtualFile ->
                    ProgressManager.checkCanceled()
                    if (virtualFile.isDirectory || !virtualFile.isCangJieSourceFileCandidate()) {
                        return@iterateChildrenRecursively true
                    }
                    if (!scope.contains(virtualFile)) {
                        return@iterateChildrenRecursively true
                    }
                    (psiManager.findFile(virtualFile) as? CjFile)?.let { file ->
                        if (!file.isDeclarationFile && !file.isCompiled && !file.isMacroCallOutputFile()) {
                            destination.putIfAbsent(file, null)
                        }
                    }
                    true
                }
            }
        }
    }

    private fun collectFile(file: CjFile, scope: GlobalSearchScope, destination: MutableMap<CjFile, FqName?>) {
        // 显式文件入口同样排除 sidecar、宏展开调试产物与已编译 `.cjo` 文件，不能把非编译单元 PSI 混入源码集合。
        if (file.isDeclarationFile || file.isCompiled || file.isMacroCallOutputFile()) return
        val virtualFile = file.virtualFile
        if (virtualFile == null || scope.contains(virtualFile)) {
            destination.putIfAbsent(file, null)
        }
    }

    private fun CjFile.isMacroCallOutputFile(): Boolean =
        sourceKind == CjSourceKind.MACRO_CALL || CjSourceKind.isMacroCallOutputFileName(name)

    /**
     * 源码目录遍历只收集普通 `.cj` 源码文件：
     * 排除 `.cj.d`（仅为 `.cjo` 提供注解）、`.macrocall`（`--debug-macro` 调试展开输出）、
     * `.cjo` 和 builtins 文件（归 `collectCompiledFiles` 路径）。
     */
    private fun VirtualFile.isCangJieSourceFileCandidate(): Boolean {
        if (fileType == CangJieBuiltInFileType || extension.equals("cjo", ignoreCase = true)) {
            return false
        }
        if (CjSourceKind.isMacroCallOutputFileName(name)) {
            return false
        }
        return isCangJieFileType()
    }
}
