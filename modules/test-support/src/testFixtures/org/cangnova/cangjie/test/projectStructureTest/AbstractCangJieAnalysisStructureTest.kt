/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
)

package org.cangnova.cangjie.test.projectStructureTest

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.projectStructure.CangJieIdeProjectStructureProvider
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import org.cangnova.cangjie.test.AbstractCangJieMultiModuleTest
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJiePluginTestCaseBase
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createDirectories

/**
 * 分析用项目结构夹具：注册 slim SDK，并搭建“源码模块 + 二进制库依赖”。
 *
 * 与只往 workspace model 里直接写 [com.intellij.platform.workspace.jps.entities.ModuleEntity]
 * 的做法不同，本夹具一律走 IntelliJ 正规 API（`createModule` / `ModuleRootModificationUtil`），
 * 由平台自身把这些操作同步进 workspace model。
 *
 * 这条区别是必须的：`CaIdeProjectStructureState.sourceModuleEntries()` 枚举的是
 * `projectRootManager.contentSourceRoots`，`moduleEntityId()` 又要求 IntelliJ module 能通过
 * `findModuleEntity` 找回 workspace 实体。两侧不同步时模块根本不会出现在快照里，
 * 依赖图恒为空 —— 那种夹具下任何依赖断言都会空转。
 */
abstract class AbstractCangJieAnalysisStructureTest : AbstractCangJieMultiModuleTest() {

    /**
     * 注册一个只含指定 `.cjo` 的 slim SDK，并把它设为项目 SDK。
     *
     * slim SDK 的 `modules/<platform>/` 就是 [CjSdk.stdlibPath]，也正是 IDE builtins provider
     * 解析出来的 builtins 搜索根。
     */
    protected fun registerSlimSdk(
        displayName: String = "CangJie Analysis Structure SDK",
        vararg stdlibRelativePaths: String,
    ): CjSdk {
        val paths = if (stdlibRelativePaths.isEmpty()) DEFAULT_SLIM_STDLIB_PATHS else stdlibRelativePaths
        return CangJiePluginTestCaseBase.registerProjectToolchain(
            project = project,
            parentDisposable = testRootDisposable,
            sdkHome = CangJiePluginTestCaseBase.createSlimToolchainHome(*paths),
            displayName = displayName,
        )
    }

    /**
     * 创建带 source content root 的源码模块。
     */
    protected fun createSourceModule(name: String): Module = createModuleInTmpDir(name)

    /**
     * 给模块挂一个只含二进制根的项目库（COMPILE scope）。
     *
     * @param classesRoot 库的二进制根；可以是单个 `.cjo` 文件，也可以是包含它们的目录
     */
    protected fun addBinaryLibrary(
        module: Module,
        name: String,
        classesRoot: VirtualFile,
    ): Library = CangJieConfigLibraryUtil.addLibrary(
        module = module,
        name = name,
        classesRoot = classesRoot,
    )

    /**
     * 读取模块经 IDE 项目结构解析出的直接 regular 依赖。
     *
     * 必须走 provider：`toCaSourceModule` 只构造模块，不触发依赖刷新，
     * 依赖是在 `buildSnapshot` 里 refresh 的。
     */
    protected fun analysisDependenciesOf(module: Module): List<CaModule> {
        val provider = CangJieProjectStructureProvider.getInstance(project) as CangJieIdeProjectStructureProvider
        val caModule = runProjectStructureReadAction {
            provider.getCaSourceModule(module, CaSourceModuleKind.PRODUCTION)
        }
        return requireNotNull(caModule) { "无法为 IntelliJ module `${module.name}` 解析出仓颉 source module。" }
            .directRegularDependencies
            .toList()
    }

    /**
     * 取注册 SDK 的标准库根（同时也是 builtins 搜索根）。
     */
    protected fun slimSdkStdlibRoot(sdk: CjSdk): VirtualFile = refreshAndFind(sdk.stdlibPath)

    /**
     * 在 SDK 之外复制若干 `.cjo`，构成一个不受 builtins 覆盖的对照库。
     */
    protected fun copyCjoOutsideSdk(sdk: CjSdk, vararg stdlibRelativePaths: String): VirtualFile {
        val target: Path = Files.createTempDirectory("cangjie-third-party-lib").also { it.createDirectories() }
        val paths = if (stdlibRelativePaths.isEmpty()) DEFAULT_SLIM_STDLIB_PATHS else stdlibRelativePaths
        for (relativePath in paths) {
            val source = sdk.stdlibPath.resolve(relativePath)
            val destination = target.resolve(relativePath)
            destination.parent.createDirectories()
            Files.copy(source, destination)
        }
        return refreshAndFind(target)
    }

    /**
     * 逐个取出目录下的 `.cjo` 文件，用于验证“按文件登记根”的库根粒度。
     */
    protected fun cjoFilesIn(root: VirtualFile): List<VirtualFile> = buildList {
        VfsUtilCore.iterateChildrenRecursively(root, null) { file ->
            if (!file.isDirectory && file.extension == "cjo") add(file)
            true
        }
    }.sortedBy { it.name }

    private fun refreshAndFind(path: Path): VirtualFile = requireNotNull(
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
    ) { "无法把路径映射进 VFS：$path" }

    private companion object {
        /**
         * slim SDK 默认携带的标准库文件：一个顶层 module 与两个常用子包。
         */
        private val DEFAULT_SLIM_STDLIB_PATHS = arrayOf("std.cjo", "std/std.core.cjo", "std/std.objectpool.cjo")
    }
}