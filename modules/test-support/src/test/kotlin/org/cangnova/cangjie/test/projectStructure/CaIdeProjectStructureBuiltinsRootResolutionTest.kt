/*
 * Copyright 2026 LinQingYing. and contributors.
 */

package org.cangnova.cangjie.test.projectStructure

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProviderBaseImpl
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `BuiltinsVirtualFileProvider.areAllInBuiltinRoot` 的批量判定回归测试。
 *
 * ## 这条回归是怎么来的
 *
 * `CaIdeProjectStructureState.isBinaryContentCoveredByBuiltins` 要判断“库的 `.cjo` 是否已被
 * builtins 通道完整覆盖”。它最初对每个 `.cjo` 逐个调用 `isInBuiltinRoot`，而基类实现每次调用
 * 都要重新解析 builtins 根——IDE 宿主里这一步是 `CjProjectSdkConfig` 服务查找
 * + `CjSdk.stdlibPath` 的 `Files.exists` + VFS 查找，全是真磁盘 I/O。
 *
 * 这段代码位于 `buildSnapshot` 内，而快照的失效戳是 `PsiModificationTracker.modificationCount`。
 * 用户每敲一个字符本身就是一次 PSI 修改，戳在进入这段代码之前就已经变了，缓存不可能命中；
 * 再叠加 `LLCfirDeclarationModificationService.writeActionFinished` 在**写动作内**冲刷延迟修改
 * 并访问模块，整条链路于是每键必跑，还持着写锁把 EDT 挡住——表现为“每输入一次就卡一下”，
 * 严重时就是 PerformanceWatcher 记下的 UI freeze。真实 SDK 有 40 多个 `.cjo`，
 * 乘上模块依赖数就是每键上百次重复 I/O。
 *
 * 修法是引入批量入口：根集合一次取出，再对整组文件做包含判断。
 *
 * ## 为什么直接测 provider 而不测依赖图
 *
 * 依赖图那一层的计数会受快照缓存、结构戳推进时机影响，测出来的数会漂移；
 * 而这里要锁的契约本身就在 provider 上：**传 N 个文件只解析一次根**。
 * 这个断言在逐文件解析的实现下必然变红，且不受任何夹具时序影响。
 * 判定结论是否仍然正确，由同文件的 [testCoverageVerdictIsUnaffectedByRootReuse] 端到端覆盖。
 */
class CaIdeProjectStructureBuiltinsRootResolutionTest : AbstractCangJieAnalysisStructureTest() {

    /**
     * 主回归用例：整组文件一起判定时，builtins 根只解析一次，与文件个数无关。
     */
    fun testBatchRootContainmentResolvesRootsOnceRegardlessOfFileCount() {
        val sdk = registerSlimSdk()
        val stdlibRoot = slimSdkStdlibRoot(sdk)
        val cjoFiles = cjoFilesIn(stdlibRoot)
        assertTrue(cjoFiles.size > 1, "前提：slim SDK 标准库目录下应当有多个 `.cjo`，否则测不出“与个数无关”。")

        val counting = CountingBuiltinsProvider(setOf(stdlibRoot))

        counting.reset()
        val verdict = counting.areAllInBuiltinRoot(cjoFiles, project)

        assertEquals(
            1,
            counting.projectRootResolutions.get(),
            """
            批量判定 ${cjoFiles.size} 个 `.cjo` 时只应解析一次 builtins 根，实际解析了
            ${counting.projectRootResolutions.get()} 次。
            每多解析一次就是一次 SDK 服务查找 + Files.exists + VFS 查找，
            而这条路径落在每次按键的写动作尾部。
            """.trimIndent(),
        )
        assertTrue(
            verdict,
            "slim SDK 自己的 `.cjo` 应当被判定为落在 builtins 根内。",
        )
    }

    /**
     * 对照用例：逐文件调用才是需要被批量入口取代的形态。
     *
     * 这里同时钉住两件事——批量入口确实比逐个调用少解析根，以及两者判定结论一致，
     * 避免批量判定在优化 I/O 的过程中悄悄改了语义。
     */
    fun testBatchAndPerFileAgreeOnVerdictButNotOnRootResolutionCount() {
        val sdk = registerSlimSdk()
        val stdlibRoot = slimSdkStdlibRoot(sdk)
        val cjoFiles = cjoFilesIn(stdlibRoot)
        val outsideFile = copyCjoOutsideSdk(sdk).let { root -> cjoFilesIn(root) }

        val counting = CountingBuiltinsProvider(setOf(stdlibRoot))

        counting.reset()
        val perFileVerdict = cjoFiles.all { file -> counting.isInBuiltinRoot(file, project) }
        val perFileResolutions = counting.projectRootResolutions.get()

        counting.reset()
        val batchVerdict = counting.areAllInBuiltinRoot(cjoFiles, project)
        val batchResolutions = counting.projectRootResolutions.get()

        assertEquals(perFileVerdict, batchVerdict, "批量判定与逐文件判定的结论必须一致，优化不得改变语义。")
        assertTrue(perFileVerdict, "slim SDK 自己的 `.cjo` 逐文件判定也应为真，两种方式才对得上。")
        assertEquals(1, batchResolutions, "批量判定只解析一次根。")
        assertEquals(
            cjoFiles.size,
            perFileResolutions,
            "逐文件判定每个文件解析一次根——这正是批量入口要取代的形态。",
        )
        assertTrue(
            batchResolutions < perFileResolutions,
            "批量入口必须比逐文件调用少解析根，否则它没有存在意义。",
        )

        // 根外的文件两种方式都必须判否。
        counting.reset()
        assertTrue(
            !counting.areAllInBuiltinRoot(outsideFile, project),
            "SDK 之外的 `.cjo` 不应被判定为落在 builtins 根内。",
        )
    }

    /**
     * 对照用例：判定逻辑本身仍然正确——builtins 覆盖到的库不进依赖图，覆盖不到的进。
     *
     * 与计数用例互补：修复只应该改变“根被解析几次”，不应该改变“判成什么”。
     * 这里走生产 provider，不装计数器。
     */
    fun testCoverageVerdictIsUnaffectedByRootReuse() {
        val sdk = registerSlimSdk()
        val stdlibRoot = slimSdkStdlibRoot(sdk)
        val module = createSourceModule("app")
        addBinaryLibrary(module, "stdlib", stdlibRoot)

        assertEquals(
            emptyList(),
            libraryDependenciesCovering(module, stdlibRoot),
            "builtins 已覆盖 SDK 标准库目录，stdlib 库不应进入分析依赖图。",
        )

        val thirdPartyRoot = copyCjoOutsideSdk(sdk)
        val thirdPartyModule = createSourceModule("app-third-party")
        addBinaryLibrary(thirdPartyModule, "third-party", thirdPartyRoot)

        assertEquals(
            listOf("third-party"),
            libraryDependenciesCovering(thirdPartyModule, thirdPartyRoot),
            "第三方库不在 builtins 根内，必须仍然进入分析依赖图。",
        )
    }

    /**
     * 断言：模块依赖中覆盖给定文件的库模块名，按依赖顺序返回。
     */
    private fun libraryDependenciesCovering(
        module: com.intellij.openapi.module.Module,
        target: VirtualFile,
    ): List<String> =
        analysisDependenciesOf(module)
            .filterIsInstance<org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule>()
            .filter { library -> library.contentScope.contains(target) }
            .map { library -> library.libraryName }

    /**
     * 只统计“按工程解析根”这条路径——卡顿热路径上真正重复执行的那次调用。
     *
     * 根集合由用例直接给定，不做二次解析，否则计数本身就会引入被计数的 I/O。
     */
    private class CountingBuiltinsProvider(
        private val roots: Set<VirtualFile>,
    ) : BuiltinsVirtualFileProviderBaseImpl() {

        val projectRootResolutions = AtomicInteger()

        fun reset() {
            projectRootResolutions.set(0)
        }

        override fun getBuiltinRootVirtualFiles(): Set<VirtualFile> = roots

        override fun getBuiltinRootVirtualFiles(project: Project): Set<VirtualFile> {
            projectRootResolutions.incrementAndGet()
            return roots
        }
    }
}