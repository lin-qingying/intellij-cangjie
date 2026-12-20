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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.lsp

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.util.io.systemIndependentPath
import kotlinx.coroutines.runBlocking
import org.cangnova.cangjie.project.model.*
import org.cangnova.cangjie.project.service.CjDependencyService
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.eclipse.lsp4j.*
import java.net.URI
import java.nio.file.Paths

/** 将仓颉项目与 SDK 设置编码为官方语言服务器的 LSP 初始化参数。 */
fun toString(virtualFile: VirtualFile): String {
    val path = virtualFile.toNioPathOrNull()
    return if (path != null) {
        path.toUri().toString()
    } else {
        // 使用多参 URI 构造器正确转义空格与特殊字符（Windows 盘符前补前导斜杠）
        val normalized = virtualFile.path.replace("\\", "/")
        val uriPath = if (normalized.startsWith("/")) normalized else "/$normalized"
        URI("file", null, uriPath, null).toString()
    }
}

private fun resolveProjectRootUri(project: Project): String? {
    @Suppress("DEPRECATION")
    project.baseDir?.let { return toString(it) }
    val basePath = project.basePath ?: return null
    return runCatching { Paths.get(basePath).toUri().toString() }.getOrNull()
}

internal class CangJieLspInitializationOptions(private val project: Project) {

    /**
     * 创建 WorkspaceFolders 信息
     * 根据项目类型（单模块/工作空间）返回适当的工作空间文件夹列表
     */
    private fun createWorkspaceFolders(): List<WorkspaceFolder> {
        val cjProject = project.cjProject
        val folders = mutableListOf<WorkspaceFolder>()

        if (cjProject.isWorkspace) {
            // 工作空间项目：为每个模块创建一个 WorkspaceFolder
            cjProject.workspace?.modules?.forEach { module ->
                folders.add(WorkspaceFolder().apply {
                    uri = toString(module.rootDir)
                    name = module.name
                })
            }
        } else {
            // 单模块项目：为项目根目录创建一个 WorkspaceFolder
            cjProject.module?.let { module ->
                folders.add(WorkspaceFolder().apply {
                    uri = toString(module.rootDir)
                    name = module.name
                })
            }
        }

        // 如果没有找到任何模块，至少添加项目根目录
        if (folders.isEmpty()) {
            resolveProjectRootUri(project)?.let { rootUri ->
                folders.add(WorkspaceFolder().apply {
                    uri = rootUri
                    name = project.name
                })
            }
        }

        return folders
    }


    fun configureInitializeParams(initializeParams: InitializeParams): InitializeParams {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()

        initializeParams.clientInfo = ClientInfo("Intellij CangJie", "1.0.0")
        initializeParams.processId = ProcessHandle.current().pid().toInt()
        initializeParams.locale = "zh_cn"
        initializeParams.trace = "off"

        if (initializeParams.rootUri == null) {
            resolveProjectRootUri(project)?.let {
                initializeParams.rootUri = it
            }
        }
        if (initializeParams.rootPath == null) {
            initializeParams.rootPath = project.basePath


        }

        // 添加 WorkspaceFolders 信息
        initializeParams.workspaceFolders = createWorkspaceFolders()

        if (sdk != null) {
            // 使用cangjie-project模型创建initializationOptions
            initializeParams.initializationOptions = createInitializationOptions(sdk)
        }
        return initializeParams
    }

    /**
     * 使用cangjie-project模型创建initializationOptions
     * 根据LSP服务器的要求格式化配置选项
     *
     * 注意：LSP服务器是单项目单实例模式，一个CjProject对应一个LSP服务器
     */
    private fun createInitializationOptions(sdk: CjSdk): Map<String, Any> {

//仓颉lsp不支持同时处理多个项目
        // 获取当前项目（每个LSP服务器实例应该只对应一个CjProject）
        val currentProject = project.cjProject

        return mutableMapOf<String, Any>().apply {
            // 核心配置选项
            put("modulesHomeOption", sdk.homePath.systemIndependentPath.replacePathBySystem())

//            // 标准库路径（如果SDK有提供）
            put("stdLibPathOption", getStdLibPath(sdk))

            // 目标库路径（用于宏库路径）
            put("targetLib", getTargetLibPath(currentProject))

            // 多模块配置 - 基于当前项目的模块
            put(
                "multiModuleOption",
                createMultiModuleOption(currentProject)
            )
//
            // 条件编译配置
            put("conditionCompileOption", mutableMapOf<String, String>())
            put("singleConditionCompileOption", mutableMapOf<String, Map<String, String>>())
            put("conditionCompilePaths", getConditionCompilePaths(currentProject))

            // 宏展开配置
            put("enableMacroInLSP", true)
            put("macroExpansionOptions", mapOf(
                "enabled" to true,
                "parallelExpansion" to true
            ))

            // DevEco IDE专用配置（如果需要）
            put("cjdCachePathOption", getCjdCachePath(currentProject))
        }
    }

    /**
     * 获取标准库路径
     */
    private fun getStdLibPath(sdk: CjSdk): String {
        return sdk.stdlibPath.systemIndependentPath
    }

    /**
     * 获取目标库路径
     */
    private fun getTargetLibPath(project: CjProject?): String {
        return project?.rootDir?.path?.let {
            "$it/.cache/lsp"
        } ?: ""
    }


    /**
     * 为模块列表创建配置选项
     */
    private fun createMultiModuleOption(cjProject: CjProject): Map<String, Any> {
        val modules = if (cjProject.isWorkspace) {
            cjProject.workspace?.modules ?: emptyList()
        } else {
            cjProject.module?.let { listOf(it) } ?: emptyList()
        }

        if (modules.isEmpty()) return mutableMapOf()

        // 收集所有需要配置的模块信息（主模块 + 依赖模块）
        val allModuleInfos = mutableMapOf<String, ModuleConfigInfo>()

        // 首先收集主模块（优先级最高）
        for (module in modules) {
            val moduleUri = toString(module.rootDir)
            allModuleInfos[moduleUri] = ModuleConfigInfo.Main(module)
        }

        // 然后收集依赖模块（仅源码依赖：Git、Path）
        val externalDependencies = mutableMapOf<String, DependencyModuleInfo>()
        for (module in modules) {
            collectSourceDependencies(module, externalDependencies)
        }

        // 将依赖模块添加到 allModuleInfos（跳过已存在的主模块）
        for ((depUri, depInfo) in externalDependencies) {
            if (!allModuleInfos.containsKey(depUri)) {
                allModuleInfos[depUri] = ModuleConfigInfo.Dependency(depInfo)
            }
        }

        // 统一生成配置
        return allModuleInfos.mapValues { (_, moduleInfo) ->
            when (moduleInfo) {
                is ModuleConfigInfo.Main -> createModuleConfig(moduleInfo.module, externalDependencies)
                is ModuleConfigInfo.Dependency -> createDependencyModuleConfig(moduleInfo.info)
            }
        }
    }

    /**
     * 模块配置信息的密封类
     *
     * 用于统一表示主模块和依赖模块，便于统一处理
     */
    private sealed class ModuleConfigInfo {
        /**
         * 主模块（工作空间中的模块或单模块项目）
         */
        data class Main(val module: CjModule) : ModuleConfigInfo()

        /**
         * 依赖模块（Git/Path 源码依赖）
         */
        data class Dependency(val info: DependencyModuleInfo) : ModuleConfigInfo()
    }

    /**
     * 依赖模块信息
     */
    private data class DependencyModuleInfo(
        val name: String,
        val rootPath: VirtualFile,
        val dependency: CjDependency,
        val resolvedPackage: CjPackage? = null  // 已解析的包信息（用于获取传递依赖）
    )

    /**
     * 收集模块的所有源码依赖（Git、Path 依赖），包括传递依赖
     */
    private fun collectSourceDependencies(
        module: CjModule,
        dependencyModules: MutableMap<String, DependencyModuleInfo>
    ) {
        val allDeps = module.dependencies + module.buildDependencies + module.testDependencies
        collectSourceDependenciesRecursive(allDeps, dependencyModules, mutableSetOf())
    }

    /**
     * 递归收集源码依赖，包括传递依赖
     *
     * @param dependencies 当前层级的依赖列表
     * @param dependencyModules 已收集的依赖模块映射
     * @param visited 已访问的依赖路径集合（用于防止循环依赖）
     */
    private fun collectSourceDependenciesRecursive(
        dependencies: List<CjDependency>,
        dependencyModules: MutableMap<String, DependencyModuleInfo>,
        visited: MutableSet<String>
    ) {
        for (dep in dependencies) {
            when (dep) {
                is CjDependency.Git -> {
                    // Git 依赖：解析并添加到依赖模块列表
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Git) {
                        val virtualFile = VirtualFileManager.getInstance()
                            .findFileByNioPath(resolvedPackage.checkoutPath)
                        virtualFile?.let {
                            val uri = toString(it)

                            // 防止重复处理和循环依赖
                            if (visited.contains(uri)) return@let
                            visited.add(uri)

                            if (!dependencyModules.containsKey(uri)) {
                                val depInfo = DependencyModuleInfo(
                                    name = dep.name,
                                    rootPath = it,
                                    dependency = dep,
                                    resolvedPackage = resolvedPackage
                                )
                                dependencyModules[uri] = depInfo

                                // 递归处理传递依赖
                                val transitiveDeps = getTransitiveDependencies(resolvedPackage)
                                if (transitiveDeps.isNotEmpty()) {
                                    collectSourceDependenciesRecursive(transitiveDeps, dependencyModules, visited)
                                }
                            }
                        }
                    }
                }
                is CjDependency.Path -> {
                    // Path 依赖：解析并添加到依赖模块列表
                    // 注意：dep.path 可能是相对路径（如 ../abc），需要先解析为绝对路径
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Path) {
                        val virtualFile = VirtualFileManager.getInstance()
                            .findFileByNioPath(resolvedPackage.path)
                        virtualFile?.let {
                            val uri = toString(it)

                            // 防止重复处理和循环依赖
                            if (visited.contains(uri)) return@let
                            visited.add(uri)

                            if (!dependencyModules.containsKey(uri)) {
                                val depInfo = DependencyModuleInfo(
                                    name = dep.name,
                                    rootPath = it,
                                    dependency = dep,
                                    resolvedPackage = resolvedPackage
                                )
                                dependencyModules[uri] = depInfo

                                // 递归处理传递依赖
                                val transitiveDeps = getTransitiveDependencies(resolvedPackage)
                                if (transitiveDeps.isNotEmpty()) {
                                    collectSourceDependenciesRecursive(transitiveDeps, dependencyModules, visited)
                                }
                            }
                        }
                    }
                }
                is CjDependency.Library -> {
                    // 中心仓依赖：cjpm update 后源码落在 ~/.cjpm/repository/...，
                    // 按源码模块接入 LSP（补全/跳转可用），编译语义仍由 cjpm build 负责
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Library) {
                        resolvedPackage.downloadPath?.let { downloadPath ->
                            val virtualFile = VirtualFileManager.getInstance()
                                .findFileByNioPath(downloadPath)
                            virtualFile?.let {
                                val uri = toString(it)

                                // 防止重复处理和循环依赖
                                if (visited.contains(uri)) return@let
                                visited.add(uri)

                                if (!dependencyModules.containsKey(uri)) {
                                    val depInfo = DependencyModuleInfo(
                                        name = dep.name,
                                        rootPath = it,
                                        dependency = dep,
                                        resolvedPackage = resolvedPackage
                                    )
                                    dependencyModules[uri] = depInfo

                                    // 递归处理传递依赖
                                    val transitiveDeps = getTransitiveDependencies(resolvedPackage)
                                    if (transitiveDeps.isNotEmpty()) {
                                        collectSourceDependenciesRecursive(transitiveDeps, dependencyModules, visited)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    // Library 和 Binary 依赖不需要在这里处理
                }
            }
        }
    }

    /**
     * 获取已解析包的传递依赖
     */
    private fun getTransitiveDependencies(pkg: CjPackage): List<CjDependency> {
        return when (pkg) {
            is CjPackage.Git -> {
                // 从 Git 包中获取依赖信息
                // Git 包解析后应该包含依赖信息
                pkg.dependencies
            }
            is CjPackage.Path -> {
                // Path 包的传递依赖                // 依赖解析器已经从 cjpm.toml 中读取并解析了传递依赖
                pkg.dependencies
            }
            is CjPackage.Library -> {
                // Library 包的传递依赖
                pkg.dependencies
            }
            else -> emptyList()
        }
    }

    /**
     * 创建主模块配置
     */
    private fun createModuleConfig(
        module: CjModule,
        dependencyModules: Map<String, DependencyModuleInfo>
    ): Map<String, Any> {
        return mutableMapOf<String, Any>().apply {
            put("name", module.name)
            put("package_requires", createPackageRequires(module))
            put("source_sets", createSourceSetsInfo(module))

            // 添加 requires 字段，声明源码依赖关系
            val requires = createRequires(module, dependencyModules)
            if (requires.isNotEmpty()) {
                put("requires", requires)
            }
        }
    }

    /**
     * 创建依赖模块配置
     */
    private fun createDependencyModuleConfig(depInfo: DependencyModuleInfo): Map<String, Any> {
        return mutableMapOf<String, Any>().apply {
            put("name", depInfo.name)

            // 源码集配置：推断标准目录结构
            put("source_sets", mutableMapOf<String, Any>().apply {
                put("main", mutableMapOf<String, Any>().apply {
                    val srcDir = depInfo.rootPath.findChild("src")
                    put("source_roots", if (srcDir != null) listOf(toString(srcDir)) else emptyList())
                    put("resource_roots", emptyList<String>())
                    put("output_directory", emptyList<String>())
                    put("is_test", false)
                })
            })

            // package_requires：处理依赖模块的 Library 和 Binary 依赖
            val transitiveDeps = depInfo.resolvedPackage?.let { getTransitiveDependencies(it) } ?: emptyList()
            put("package_requires", createPackageRequiresForDependency(transitiveDeps))

            // requires：处理依赖模块的 Git/Path 源码依赖
            val requires = createRequiresForDependency(transitiveDeps)
            if (requires.isNotEmpty()) {
                put("requires", requires)
            }
        }
    }

    /**
     * 为依赖模块创建 package_requires 配置
     */
    private fun createPackageRequiresForDependency(dependencies: List<CjDependency>): Map<String, Any> {
        val pathOptions = mutableSetOf<String>()
        val packageOptions = mutableMapOf<String, String>()

        processDependencies(dependencies, pathOptions, packageOptions)

        return mutableMapOf<String, Any>().apply {
            put("path_option", pathOptions.toList())
            put("package_option", packageOptions)
        }
    }

    /**
     * 为依赖模块创建 requires 字段
     */
    private fun createRequiresForDependency(dependencies: List<CjDependency>): Map<String, Map<String, String>> {
        val requires = mutableMapOf<String, Map<String, String>>()

        for (dep in dependencies) {
            when (dep) {
                is CjDependency.Git -> {
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Git) {
                        val virtualFile = VirtualFileManager.getInstance()
                            .findFileByNioPath(resolvedPackage.checkoutPath)
                        virtualFile?.let {
                            val uri = toString(it)
                            requires[dep.name] = mapOf("path" to uri)
                        }
                    }
                }
                is CjDependency.Path -> {
                    // 解析 Path 依赖以处理相对路径
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Path) {
                        val virtualFile = VirtualFileManager.getInstance()
                            .findFileByNioPath(resolvedPackage.path)
                        virtualFile?.let {
                            val uri = toString(it)
                            requires[dep.name] = mapOf("path" to uri)
                        }
                    }
                }
                is CjDependency.Library -> {
                    // 中心仓源码依赖：cjpm update 后源码落在本地缓存，作为工作区源码模块参与解析。
                    // 该依赖没有编译产物（纯源码），必须通过模块依赖边让 `import <包名>` 可解析。
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Library) {
                        resolvedPackage.downloadPath?.let { downloadPath ->
                            VirtualFileManager.getInstance().findFileByNioPath(downloadPath)?.let {
                                requires[dep.name] = mapOf("path" to toString(it))
                            }
                        }
                    }
                }
                else -> {
                    // Binary 等依赖不在 requires 中（由 package_requires 处理）
                }
            }
        }

        return requires
    }

    /**
     * 创建 requires 字段，声明源码依赖关系
     */
    private fun createRequires(
        module: CjModule,
        dependencyModules: Map<String, DependencyModuleInfo>
    ): Map<String, Map<String, String>> {
        val requires = mutableMapOf<String, Map<String, String>>()
        // 生产模块的 requires 不能包含 test-only 依赖：cjpm 的 [test-dependencies]
        // 仅供测试构建使用，混入会让生产源码错误地"看到"测试专用包。
        val allDeps = (module.dependencies + module.buildDependencies + module.testDependencies)
            .filterNot { dependency -> dependency.scope == org.cangnova.cangjie.project.model.CjDependencyScope.TEST }

        for (dep in allDeps) {
            when (dep) {
                is CjDependency.Git -> {
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Git) {
                        val virtualFile = VirtualFileManager.getInstance()
                            .findFileByNioPath(resolvedPackage.checkoutPath)
                        virtualFile?.let {
                            val uri = toString(it)
                            requires[dep.name] = mapOf("path" to uri)
                        }
                    }
                }
                is CjDependency.Path -> {
                    // 解析 Path 依赖以处理相对路径
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Path) {
                        val virtualFile = VirtualFileManager.getInstance()
                            .findFileByNioPath(resolvedPackage.path)
                        virtualFile?.let {
                            val uri = toString(it)
                            requires[dep.name] = mapOf("path" to uri)
                        }
                    }
                }
                is CjDependency.Library -> {
                    // 中心仓源码依赖：cjpm update 后源码落在本地缓存，作为工作区源码模块参与解析。
                    // 该依赖没有编译产物（纯源码），必须通过模块依赖边让 `import <包名>` 可解析。
                    val resolvedPackage = resolveDependency(project, dep)
                    if (resolvedPackage is CjPackage.Library) {
                        resolvedPackage.downloadPath?.let { downloadPath ->
                            VirtualFileManager.getInstance().findFileByNioPath(downloadPath)?.let {
                                requires[dep.name] = mapOf("path" to toString(it))
                            }
                        }
                    }
                }
                else -> {
                    // Binary 等依赖不在 requires 中（由 package_requires 处理）
                }
            }
        }

        return requires
    }

    /**
     * 创建模块的依赖配置
     * 将所有类型的依赖转换为 LSP 服务器期望的格式
     */
    private fun createPackageRequires(module: CjModule): Map<String, Any> {
        return mutableMapOf<String, Any>().apply {
            // 收集所有路径依赖（使用 Set 自动去重）
            val pathOptions = mutableSetOf<String>()
            val packageOptions = mutableMapOf<String, String>()

            // 处理编译依赖
            processDependencies(module.dependencies, pathOptions, packageOptions)

            // 处理构建依赖
            processDependencies(module.buildDependencies, pathOptions, packageOptions)

            // 处理测试依赖
            processDependencies(module.testDependencies, pathOptions, packageOptions)



            put("path_option", pathOptions.toList())
            put("package_option", packageOptions)
        }
    }

    /**
     * 处理依赖列表，将其转换为 LSP 格式
     *
     * 注意：
     * - Git/Path 依赖（源码依赖）会在 multiModuleOption 顶层声明，不在 path_option 中
     * - Binary 依赖放在 path_option 中（LSP 会扫描 .cjo 文件）
     * - Library 依赖放在 package_option 中
     */
    private fun processDependencies(
        dependencies: List<CjDependency>,
        pathOptions: MutableSet<String>,
        packageOptions: MutableMap<String, String>
    ) {
        dependencies.forEach { dependency ->
            when (dependency) {
                is CjDependency.Library -> {
                    // 库依赖：添加到 package_option
                    val depId = if (dependency.group != null) {
                        "${dependency.group}:${dependency.name}"
                    } else {
                        dependency.name
                    }
                    packageOptions[depId] = dependency.versionReq.toString()
                }

                is CjDependency.Path -> {
                    // 路径依赖（源码）：已在 multiModuleOption 中声明，这里不处理
                    // 源码依赖会通过 collectSourceDependencies 和 createRequires 处理
                }

                is CjDependency.Git -> {
                    // Git 依赖（源码）：已在 multiModuleOption 中声明，这里不处理
                    // 源码依赖会通过 collectSourceDependencies 和 createRequires 处理
                }

                is CjDependency.Binary -> {
                    // 二进制依赖：添加包含 .cjo 文件的目录到 path_option
                    // LSP 会扫描该目录下的所有 .cjo 文件
                    val virtualFile = VirtualFileManager.getInstance()
                        .findFileByNioPath(dependency.cjoPath)
                    virtualFile?.let {
                        val parent = it.parent
                        if (parent != null) {
                            pathOptions.add(toString(parent))
                        }
                    }
                }

                is  CjDependency.Stdlib -> {
                    // 标准库依赖：由 SDK 的 stdLibPathOption 处理，这里不需要额外配置
                }
            }
        }
    }

    /**
     * 解析依赖，获取依赖的详细信息
     *
     * 使用 CjDependencyService 来解析依赖
     */
    private fun resolveDependency(project: Project, dependency: CjDependency): CjPackage? {
        val dependencyService = CjDependencyService.getInstance(project)
        return try {
            // 使用 runBlocking 在同步上下文中调用挂起函数
            runBlocking {
                dependencyService.resolveSingle(dependency).getOrNull()
            }
        } catch (e: com.intellij.openapi.progress.ProcessCanceledException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 解析失败时返回 null，这样 LSP 会跳过这个 Git 依赖
            null
        }
    }

    /**
     * 创建源码集信息
     */
    private fun createSourceSetsInfo(module: CjModule): Map<String, Any> {
        return mutableMapOf<String, Any>().apply {
            module.sourceSets.forEach { sourceSet ->
                put(sourceSet.name, mutableMapOf<String, Any>().apply {
                    put("source_roots", sourceSet.sourceRoots.map { toString(it) })
                    put("resource_roots", sourceSet.resourceRoots.map { toString(it) })
                    put("output_directory", sourceSet.outputDirectory.map { toString(it) })
                    put("is_test", sourceSet.isTest)
                })
            }
        }
    }

    /**
     * 获取条件编译路径
     */
    private fun getConditionCompilePaths(project: CjProject?): List<String> {
        return project?.let { listOf(it.rootDir.path) } ?: emptyList()
    }

    /**
     * 获取CJD缓存路径
     */
    private fun getCjdCachePath(project: CjProject?): String {
        return project?.rootDir?.path?.let {
            "$it/.idea/cjdIdx"
        } ?: ""
    }
}


