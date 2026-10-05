/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package org.cangnova.cangjie.test.projectStructure

import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import org.cangnova.cangjie.toolchain.api.CjSdk
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `CaIdeProjectStructureState` 的 builtins 覆盖判据测试。
 *
 * IDE 宿主把 `sdk.stdlibPath` 同时交给两条通道：builtins session 的搜索根，以及项目级库的
 * 二进制根。两者指向同一批 `.cjo`，而低阶 session 工厂会在每个 source session 的依赖 provider
 * 里无条件并入 builtins 的 symbol provider。因此这类库一旦也进入分析依赖图，同一个包就会被
 * 反序列化两次：class-like 侧 `CfirTypeResolver.classifierRedeclarationAmbiguity` 按候选数 ≥2
 * 报 `AMBIGUOUS_USE`，callable 侧则因两份副本的可见性判定不一致而报
 * `NO_MATCH_FUNCTION_DECLARATION_FOR_CALL`。
 *
 * 反向用例同样重要：判据若退化成“一律丢弃库依赖”，第三方依赖就会从依赖图里消失。
 */
class CaIdeProjectStructureBuiltinsCoverageTest : AbstractCangJieAnalysisStructureTest() {

    private lateinit var sdk: CjSdk

    override fun setUp() {
        super.setUp()
        sdk = registerSlimSdk()
    }

    /**
     * 生产形态之一：库根是 SDK 标准库目录本身。
     */
    fun testStdlibLibraryWithDirectoryRootIsNotAnAnalysisDependency() {
        val module = createSourceModule("app")
        val stdlibRoot = slimSdkStdlibRoot(sdk)
        addBinaryLibrary(module, "stdlib", stdlibRoot)

        assertLibraryIsRegistered("stdlib", "前提：库必须真的挂到了模块上，否则下面的断言会空转。")

        assertEquals(
            emptyList(),
            dependenciesCovering(module, listOf(stdlibRoot)),
            "builtins 已覆盖 SDK 标准库目录，stdlib 库不应再作为分析依赖进入依赖图。",
        )
    }

    /**
     * 生产形态之二：`CjWorkspaceModelSync.addPackageRoots` 走 `findCompiledFiles`，
     * 给 stdlib 登记的是一个个 `.cjo` 文件而不是目录。
     */
    fun testStdlibLibraryWithPerFileCjoRootsIsNotAnAnalysisDependency() {
        val module = createSourceModule("app")
        val cjoFiles = cjoFilesIn(slimSdkStdlibRoot(sdk))
        assertTrue(cjoFiles.isNotEmpty(), "slim SDK 标准库目录下应当有 `.cjo` 文件。")

        cjoFiles.forEach { file -> addBinaryLibrary(module, "stdlib-${file.name}", file) }

        assertEquals(
            emptyList(),
            dependenciesCovering(module, cjoFiles),
            "按 `.cjo` 文件登记根时，builtins 同样已覆盖，stdlib 库不应再作为分析依赖。",
        )
    }

    /**
     * 反向对照：位于 SDK 之外的第三方库必须仍然是分析依赖。
     */
    fun testThirdPartyLibraryIsKeptAsAnalysisDependency() {
        val module = createSourceModule("app")
        val thirdPartyRoot = copyCjoOutsideSdk(sdk)
        addBinaryLibrary(module, "third-party", thirdPartyRoot)
        assertLibraryIsRegistered("third-party", "前提：第三方库必须真的挂到了模块上。")

        assertEquals(
            1,
            dependenciesCovering(module, cjoFilesIn(thirdPartyRoot)).size,
            "第三方库不在 builtins 根内，必须仍然作为分析依赖进入依赖图。",
        )
    }

    /**
     * 断言：模块依赖中覆盖给定文件的库模块名，按依赖顺序返回。
     */
    private fun dependenciesCovering(module: Module, targets: List<VirtualFile>): List<String> =
        analysisDependenciesOf(module)
            .filterIsInstance<CaLibraryModule>()
            .filter { library -> targets.any { target -> library.contentScope.contains(target) } }
            .map { library -> library.libraryName }

    /**
     * 断言前提：库实体确实落进了 workspace model，即依赖边不是凭空消失的。
     */
    private fun assertLibraryIsRegistered(libraryName: String, message: String) {
        val registered = project.workspaceModel.currentSnapshot
            .entities(LibraryEntity::class.java)
            .any { entity -> entity.name == libraryName }
        assertTrue(registered, message)
    }
}