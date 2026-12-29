/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
)

package org.cangnova.cangjie.test.projectStructure

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnostic
import org.cangnova.cangjie.analysis.api.diagnostics.getDefaultMessageWithFactoryName
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.api.session.CaSessionProvider
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import org.cangnova.cangjie.projectStructure.CangJieIdeProjectStructureProvider
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import java.nio.file.Files
import org.cangnova.cangjie.toolchain.api.CjSdk
import kotlin.test.assertTrue

/**
 * 源码模块之间的依赖（`ModuleDependency`）在分析层的可见性回归测试。
 *
 * 背景：cjpm 的中心仓源码依赖（如 `stdx = "1.1.0"`）会建模为独立模块，宿主模块以
 * `ModuleDependency` 引用它。此前依赖都是库形态，这条路径从未存在，于是：
 * `import stdx.*` 时本模块的符号提供器越界查到依赖模块的声明，又用本模块的解析组件
 * 构建其 CFIR，触发 `Modules are inconsistent`。
 *
 * 本测试守住：依赖模块必须出现在宿主模块的分析依赖图里，且依赖模块的文件归属
 * 解析到依赖模块自身。
 */
class CaIdeSourceModuleDependencyTest : AbstractCangJieAnalysisStructureTest() {

    private lateinit var sdk: CjSdk

    override fun setUp() {
        super.setUp()
        sdk = registerSlimSdk()
    }

    fun testSourceModuleDependencyEntersAnalysisGraph() {
        val dependencyModule = createModuleInTmpDir("stdx") {
            listOf(FileWithText("stdx/lib.cj", "package stdx\n\npublic func hello(): Int64 {\n    return 1\n}\n"))
        }
        val appModule = createModuleInTmpDir("app") {
            listOf(
                FileWithText(
                    "app/main.cj",
                    "package app\n\nimport stdx.*\n\nmain(): Int64 {\n    return hello()\n}\n",
                )
            )
        }
        appModule.addDependency(dependencyModule)

        val appCaModule = caSourceModuleOf(appModule)
        // 用依赖模块的文件作为锚点触发 snapshot 构建（依赖在 buildSnapshot 阶段刷新）
        val dependencyFile = sourceFileOf(dependencyModule, "stdx/lib.cj")
        projectStructureProvider().getModule(dependencyFile, appCaModule)

        val dependencies = appCaModule.directRegularDependencies
        assertTrue(
            dependencies.any { dependency -> moduleNameOf(dependency).contains("stdx") },
            "源码模块依赖应进入分析依赖图，实际依赖为：${dependencies.map { moduleNameOf(it) }}",
        )
    }

    fun testDependencyModuleFileBelongsToDependencyModule() {
        val dependencyModule = createModuleInTmpDir("stdx") {
            listOf(FileWithText("stdx/lib.cj", "package stdx\n"))
        }
        val appModule = createModuleInTmpDir("app") {
            listOf(FileWithText("app/main.cj", "package app\n"))
        }
        appModule.addDependency(dependencyModule)

        val appCaModule = caSourceModuleOf(appModule)
        val dependencyFile = sourceFileOf(dependencyModule, "stdx/lib.cj")

        val resolved = projectStructureProvider().getModule(dependencyFile, appCaModule)
        assertTrue(
            moduleNameOf(resolved).contains("stdx"),
            "依赖模块的文件必须归属到依赖模块，实际归属：${moduleNameOf(resolved)}",
        )
    }

    /**
     * 端到端：**纯源码库**依赖（无 `.cjo` 产物）的 `import` 必须能解析。
     *
     * 这是 cjpm 中心仓源码依赖的真实形态：库只带源码根，不带二进制。
     * 依赖由库的源码孪生参与解析（`CaLibrarySourceModule`），**不应**被建模成项目模块
     * —— 否则会污染 modules.xml 与模块列表。
     */
    fun testImportOfSourceOnlyLibraryDependencyResolves() {
        val packageRoot = Files.createTempDirectory("cjpm-stdx-1.0.0")
        val packageSrc = packageRoot.resolve("src").resolve("stdx")
        Files.createDirectories(packageSrc)
        Files.writeString(packageSrc.resolve("lib.cj"), "package stdx\n\npublic func hello(): Int64 {\n    return 1\n}\n")

        val dependencyRoot = createLocalDirectory(packageRoot)
        val dependencySrcRoot = createLocalDirectory(packageRoot.resolve("src"))

        val appModule = createModuleInTmpDir("app") {
            listOf(
                FileWithText(
                    "app/main.cj",
                    "package app\n\nimport stdx.*\n\nmain(): Int64 {\n    return hello()\n}\n",
                )
            )
        }
        // 纯源码库：classes 根指向包根（无产物），sources 根指向 src
        appModule.addProjectLibrary(
            libraryName = "stdx:1.0.0@registry",
            classesRoot = dependencyRoot,
            sourcesRoot = dependencySrcRoot,
        )

        // 库源码依赖通过真实 StubIndex 查询，不能在新库尚未索引时创建并缓存解析 session。
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val mainFile = sourceFileOf(appModule, "app/main.cj") as CjFile
        val report = collectDiagnostics(mainFile)
        assertTrue(
            report.none { message -> message.contains("UNRESOLVED") },
            "纯源码库依赖的 `import stdx.*` 不应报未解析，实际诊断：\n${report.joinToString("\n") { "  - $it" }}",
        )
    }

    /**
     * 收集文件诊断。分析 API 禁止在 EDT 上运行，且 lifetime owner 不能越过 analyze 块。
     */
    private fun collectDiagnostics(file: CjFile): List<String> =
        com.intellij.openapi.application.ApplicationManager.getApplication()
            .executeOnPooledThread<List<String>> {
                com.intellij.openapi.application.ReadAction.compute<List<String>, RuntimeException> {
                    org.cangnova.cangjie.analysis.api.analyze(file) {
                        file.collectDiagnostics(CaDiagnosticCheckerFilter.EXTENDED_AND_COMMON_CHECKERS)
                            .map { diagnostic -> diagnostic.getDefaultMessageWithFactoryName() }
                    }
                }
            }.get()

    private fun projectStructureProvider(): CangJieIdeProjectStructureProvider =
        CangJieProjectStructureProvider.getInstance(project) as CangJieIdeProjectStructureProvider

    private fun caSourceModuleOf(module: Module): CaModule {
        val caModule = runProjectStructureReadAction {
            projectStructureProvider().getCaSourceModule(module, CaSourceModuleKind.PRODUCTION)
        }
        return requireNotNull(caModule) { "无法为 IntelliJ module `${module.name}` 解析出仓颉 source module。" }
    }

    private fun sourceFileOf(module: Module, relativeToSrc: String): com.intellij.psi.PsiElement {
        // createModuleInTmpDir 把 <root>/src 注册为源根，文件相对源根书写
        val sourceRoot = ModuleRootManager.getInstance(module).sourceRoots.firstOrNull()
            ?: error("模块 `${module.name}` 没有源根")
        val virtualFile = requireNotNull(sourceRoot.findFileByRelativePath(relativeToSrc)) {
            "模块 `${module.name}` 的源根下找不到 $relativeToSrc"
        }
        return requireNotNull(PsiManager.getInstance(project).findFile(virtualFile)) { "无法为 $relativeToSrc 创建 PSI 文件" }
    }

    private fun moduleNameOf(module: CaModule): String =
        module.stableModuleName ?: module.moduleDescription
}
