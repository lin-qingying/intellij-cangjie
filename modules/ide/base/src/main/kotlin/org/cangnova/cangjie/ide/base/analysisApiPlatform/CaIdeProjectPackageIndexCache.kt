@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import org.cangnova.cangjie.CjSourceKind
import org.cangnova.cangjie.analysis.api.decompiled.CaDecompiledBinaryIndex
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieFileBasedDeclarationProvider
import org.cangnova.cangjie.analysis.api.platform.modification.CaModificationTracker
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaBuiltinsModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider.CaIdeProjectStructureState
import org.cangnova.cangjie.lang.declarations.CangJieBuiltInFileType
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.utils.isCangJieFileType
import java.util.concurrent.CancellationException

/**
 * IDE 项目级的源码/编译包索引共享缓存。
 *
 * 将“源码目录 VFS 枚举”“源码文件到包名分桶”“顶层 extend 文件集合”“已编译 `.cjo` 包分桶”提升为
 * 项目级跨 provider 共享快照，消除每次 `createDeclarationProvider` / `createPackageProvider` /
 * `CangJiePsiFacade.findPackage` 重复递归遍历工程与库源码（如 `stdx`）目录树的 O(N²) 开销。
 *
 * 失效分层：
 * 1. 物理文件列表与 `.cjo` 包映射仅绑定结构戳（ProjectRoot + VFS 结构 + 项目结构显式失效），普通源码编辑不重扫 VFS；
 * 2. 单文件 `packageFqName` 与 `hasTopLevelExtends` 经 [CachedValuesManager] 挂在单文件 [CjFile] 上，编辑单文件不波及未改动文件；
 * 3. 项目级 `SourcePackageSnapshot` 绑定 `(structureStamp, contentModCount)`，无编辑查询命中 O(1) 缓存。
 */
@Service(Service.Level.PROJECT)
internal class CaIdeProjectPackageIndexCache(
    private val project: Project,
) : Disposable {
    internal data class StructureStamp(
        val projectRootModificationCount: Long,
        val vfsStructureModificationCount: Long,
        val structureModificationCount: Long,
    )

    internal data class SourceSnapshotStamp(
        val structureStamp: StructureStamp,
        val contentModificationCount: Long,
    )

    internal class SourcePackageSnapshot(
        val stamp: SourceSnapshotStamp,
        val byPackage: Map<FqName, List<VirtualFile>>,
        val allPhysicalFiles: List<VirtualFile>,
        val nonPhysicalFiles: List<CjFile>,
    )

    internal class SourceExtendSnapshot(
        val stamp: SourceSnapshotStamp,
        val extendPhysicalFiles: List<VirtualFile>,
        val extendNonPhysicalFiles: List<CjFile>,
    )

    internal class CompiledPackageSnapshot(
        val stamp: StructureStamp,
        val byPackage: Map<FqName, List<VirtualFile>>,
        val allFiles: List<Pair<VirtualFile, FqName?>>,
    )

    private class PhysicalFileListCache(
        val stamp: StructureStamp,
        val physicalFiles: List<VirtualFile>,
    )

    @Volatile
    private var cachedPhysicalFileList: PhysicalFileListCache? = null

    @Volatile
    private var cachedSourcePackageSnapshot: SourcePackageSnapshot? = null

    @Volatile
    private var cachedSourceExtendSnapshot: SourceExtendSnapshot? = null

    @Volatile
    private var cachedCompiledPackageSnapshot: CompiledPackageSnapshot? = null

    private val psiManager: PsiManager
        get() = PsiManager.getInstance(project)

    private val projectStructureProvider: CaModuleProvider
        get() = CaModuleProvider.getInstance(project)

    private val projectStructureState: CaIdeProjectStructureState
        get() = project.getService(CaIdeProjectStructureState::class.java)

    private val modificationTracker: CaModificationTracker?
        get() = CaModificationTracker.getInstance(project)

    private val decompiledBinaryIndex: CaDecompiledBinaryIndex?
        get() = try {
            CaDecompiledBinaryIndex.getInstance(project)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    fun currentStructureStamp(): StructureStamp = StructureStamp(
        projectRootModificationCount = ProjectRootModificationTracker.getInstance(project).modificationCount,
        vfsStructureModificationCount = VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS.modificationCount,
        structureModificationCount = projectStructureState.structureModificationCount,
    )

    fun currentSourceSnapshotStamp(): SourceSnapshotStamp = SourceSnapshotStamp(
        structureStamp = currentStructureStamp(),
        contentModificationCount = modificationTracker?.modificationCount
            ?: PsiModificationTracker.getInstance(project).modificationCount,
    )

    /**
     * 获取当前项目级源码包分桶快照（不含顶层 extend 扫描，避免包查询触发全量 Stub 加载）。
     */
    fun getSourcePackageSnapshot(): SourcePackageSnapshot {
        val stamp = currentSourceSnapshotStamp()
        cachedSourcePackageSnapshot?.let { existing ->
            if (existing.stamp == stamp) return existing
        }

        val physicalFiles = getPhysicalSourceFiles(stamp.structureStamp)
        val nonPhysicalFiles = collectNonPhysicalSourceFiles()
        val byPackage = LinkedHashMap<FqName, MutableList<VirtualFile>>()
        val validPhysicalFiles = ArrayList<VirtualFile>(physicalFiles.size)

        for (virtualFile in physicalFiles) {
            ProgressManager.checkCanceled()
            if (!virtualFile.isValid) continue
            val cjFile = psiManager.findFile(virtualFile) as? CjFile ?: continue
            if (!isEligibleSourceFile(cjFile)) continue
            validPhysicalFiles.add(virtualFile)
            val pkg = cachedPackageFqName(cjFile)
            byPackage.getOrPut(pkg) { ArrayList(2) }.add(virtualFile)
        }

        return SourcePackageSnapshot(
            stamp = stamp,
            byPackage = byPackage,
            allPhysicalFiles = validPhysicalFiles,
            nonPhysicalFiles = nonPhysicalFiles,
        ).also {
            cachedSourcePackageSnapshot = it
        }
    }

    /**
     * 仅在确实查询顶层 `extend` 时惰性计算并缓存含 `extend` 的源码文件集合。
     */
    fun getSourceExtendSnapshot(): SourceExtendSnapshot {
        val sourceSnapshot = getSourcePackageSnapshot()
        cachedSourceExtendSnapshot?.let { existing ->
            if (existing.stamp == sourceSnapshot.stamp) return existing
        }

        val extendPhysicalFiles = ArrayList<VirtualFile>()
        for (virtualFile in sourceSnapshot.allPhysicalFiles) {
            ProgressManager.checkCanceled()
            if (!virtualFile.isValid) continue
            val cjFile = psiManager.findFile(virtualFile) as? CjFile ?: continue
            if (cachedHasTopLevelExtends(cjFile)) {
                extendPhysicalFiles.add(virtualFile)
            }
        }

        val extendNonPhysicalFiles = sourceSnapshot.nonPhysicalFiles.filter { file ->
            ProgressManager.checkCanceled()
            file.isValid && cachedHasTopLevelExtends(file)
        }

        return SourceExtendSnapshot(
            stamp = sourceSnapshot.stamp,
            extendPhysicalFiles = extendPhysicalFiles,
            extendNonPhysicalFiles = extendNonPhysicalFiles,
        ).also {
            cachedSourceExtendSnapshot = it
        }
    }

    /**
     * 获取当前项目级已编译 `.cjo` 包分桶快照（仅保存 `VirtualFile -> FqName?`，不提前物化反编译 PSI）。
     */
    fun getCompiledPackageSnapshot(): CompiledPackageSnapshot {
        val stamp = currentStructureStamp()
        cachedCompiledPackageSnapshot?.let { existing ->
            if (existing.stamp == stamp) return existing
        }

        val binaryIndex = decompiledBinaryIndex
        if (binaryIndex == null) {
            return CompiledPackageSnapshot(stamp, emptyMap(), emptyList()).also {
                cachedCompiledPackageSnapshot = it
            }
        }

        val fileToPackage = LinkedHashMap<VirtualFile, FqName?>()
        for (module in projectStructureProvider.allModules) {
            ProgressManager.checkCanceled()
            when (module) {
                is CaLibraryModule -> {
                    for (binaryFile in binaryIndex.getBinaryFiles(module)) {
                        ProgressManager.checkCanceled()
                        if (!binaryFile.isValid) continue
                        fileToPackage.putIfAbsent(binaryFile, binaryIndex.findLibraryPackageFqName(module, binaryFile))
                    }
                }

                is CaBuiltinsModule -> {
                    for (binaryFile in binaryIndex.getBinaryFiles(module)) {
                        ProgressManager.checkCanceled()
                        if (!binaryFile.isValid) continue
                        fileToPackage.putIfAbsent(binaryFile, binaryIndex.readPackageFqName(binaryFile))
                    }
                }
            }
        }

        val byPackage = LinkedHashMap<FqName, MutableList<VirtualFile>>()
        val allFiles = ArrayList<Pair<VirtualFile, FqName?>>(fileToPackage.size)
        for ((binaryFile, pkg) in fileToPackage) {
            allFiles.add(binaryFile to pkg)
            if (pkg != null) {
                byPackage.getOrPut(pkg) { ArrayList(1) }.add(binaryFile)
            }
        }

        return CompiledPackageSnapshot(
            stamp = stamp,
            byPackage = byPackage,
            allFiles = allFiles,
        ).also {
            cachedCompiledPackageSnapshot = it
        }
    }

    /**
     * 收集非物理源码文件（内存态测试文件、代码片段等），直接遍历根列表不走 VFS 递归。
     */
    fun collectNonPhysicalSourceFiles(): List<CjFile> {
        val result = ArrayList<CjFile>()
        for (item in projectStructureProvider.allSourceFiles) {
            val file = item as? CjFile ?: continue
            if (!isEligibleSourceFile(file)) continue
            val virtualFile = file.virtualFile
            val isIndexedPhysical = file.isPhysical && virtualFile is VirtualFileWithId
            if (!isIndexedPhysical) {
                result.add(file)
            }
        }
        return result
    }

    private fun getPhysicalSourceFiles(structureStamp: StructureStamp): List<VirtualFile> {
        cachedPhysicalFileList?.let { existing ->
            if (existing.stamp == structureStamp) return existing.physicalFiles
        }

        val files = LinkedHashSet<VirtualFile>()
        for (item in projectStructureProvider.allSourceFiles) {
            ProgressManager.checkCanceled()
            when (item) {
                is PsiDirectory -> {
                    val dirVf = item.virtualFile
                    if (!dirVf.isValid) continue
                    VfsUtilCore.iterateChildrenRecursively(
                        dirVf,
                        { dirOrFile -> !dirOrFile.isDirectory || dirOrFile.name != ".macro-build" },
                    ) { virtualFile ->
                        ProgressManager.checkCanceled()
                        if (!virtualFile.isDirectory && virtualFile.isCangJieSourceFileCandidate()) {
                            files.add(virtualFile)
                        }
                        true
                    }
                }

                is CjFile -> {
                    val vf = item.virtualFile
                    if (vf != null && vf.isValid && item.isPhysical && vf is VirtualFileWithId && vf.isCangJieSourceFileCandidate()) {
                        files.add(vf)
                    }
                }

                is PsiFile -> {
                    val cjFile = item as? CjFile ?: continue
                    val vf = cjFile.virtualFile
                    if (vf != null && vf.isValid && cjFile.isPhysical && vf is VirtualFileWithId && vf.isCangJieSourceFileCandidate()) {
                        files.add(vf)
                    }
                }
            }
        }

        val result = files.toList()
        cachedPhysicalFileList = PhysicalFileListCache(structureStamp, result)
        return result
    }

    private fun cachedPackageFqName(file: CjFile): FqName =
        CachedValuesManager.getCachedValue(file, FILE_PACKAGE_KEY) {
            CachedValueProvider.Result.create(file.packageFqName, file)
        }

    private fun cachedHasTopLevelExtends(file: CjFile): Boolean =
        CachedValuesManager.getCachedValue(file, FILE_HAS_EXTENDS_KEY) {
            val hasExtends = CangJieFileBasedDeclarationProvider(file).getTopLevelExtends().isNotEmpty()
            CachedValueProvider.Result.create(hasExtends, file)
        }

    private fun isEligibleSourceFile(file: CjFile): Boolean =
        !file.isDeclarationFile &&
            !file.isCompiled &&
            file.sourceKind != CjSourceKind.MACRO_CALL &&
            !CjSourceKind.isMacroCallOutputFileName(file.name)

    private fun VirtualFile.isCangJieSourceFileCandidate(): Boolean {
        if (fileType == CangJieBuiltInFileType || extension.equals("cjo", ignoreCase = true)) {
            return false
        }
        if (CjSourceKind.isMacroCallOutputFileName(name)) {
            return false
        }
        return isCangJieFileType()
    }

    override fun dispose() {
        cachedPhysicalFileList = null
        cachedSourcePackageSnapshot = null
        cachedSourceExtendSnapshot = null
        cachedCompiledPackageSnapshot = null
    }

    companion object {
        private val FILE_PACKAGE_KEY: Key<CachedValue<FqName>> =
            Key.create("org.cangnova.cangjie.ide.packageIndex.filePackageFqName")

        private val FILE_HAS_EXTENDS_KEY: Key<CachedValue<Boolean>> =
            Key.create("org.cangnova.cangjie.ide.packageIndex.fileHasTopLevelExtends")

        fun getInstance(project: Project): CaIdeProjectPackageIndexCache =
            project.getService(CaIdeProjectPackageIndexCache::class.java)
    }
}
