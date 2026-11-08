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

package org.cangnova.cangjie.cjpm.project

import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.cjpm.config.toml.CjpmEffectiveConfigBuilder
import org.cangnova.cangjie.cjpm.config.toml.CjpmTomlParser
import org.cangnova.cangjie.cjpm.path.CjpmLibraryFileRules
import org.cangnova.cangjie.cjpm.path.CjpmPathResolver
import org.cangnova.cangjie.cjpm.project.model.toml.CjpmTomlConfig
import org.cangnova.cangjie.cjpm.project.model.toml.DependencyConfig
import org.cangnova.cangjie.cjpm.project.model.toml.OutputType
import org.cangnova.cangjie.cjpm.project.model.toml.PackageConfig
import org.cangnova.cangjie.name.Name

import org.cangnova.cangjie.project.model.*
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * CJPM 模块实现
 */
class CjpmModuleImpl(
    override val name: String,
    override val rootDir: VirtualFile,
    override val project: CjProject,

    val packageConfig: PackageConfig
) : CjModule {

    /**
     * UserData 存储委托
     */
    private val userDataHolder = UserDataHolderBase()

    /**
     * 上层 workspace 根的 cjpm.toml（若本模块属于某个 workspace）。
     *
     * cjpm 语义：workspace 根的 `[dependencies]` 对所有成员生效，成员通常不再重复声明；
     * 因此 IDE 侧必须向上解析并与模块自身配置合并，否则 workspace 工程的依赖会整体缺失。
     */
    private val workspaceRootManifest: WorkspaceManifest? by lazy { resolveWorkspaceManifest() }

    /**
     * workspace 根配置（无 workspace 时为 null）。
     */
    private val workspaceRootConfig: CjpmTomlConfig?
        get() = workspaceRootManifest?.config

    /**
     * 由 workspace 根声明、对本模块可见的依赖名（编译 + 测试）。
     */
    override val workspaceDependencyNames: Set<String>
        get() = workspaceRootManifest?.let { manifest ->
            // 与依赖合并使用同一套"有效配置"（含 [target.<triple>] 段），
            // 否则 target 段下的 workspace 依赖会出现在依赖列表却不在本集合里。
            val targetTriple = project.intellijProject.cjSdk?.version?.targetPlatform
            val effective = CjpmEffectiveConfigBuilder.forTarget(manifest.config, targetTriple)
            effective.dependencies.keys + effective.testDependencies.keys
        }.orEmpty()

    /**
     * 向上查找包含本模块的 workspace 根 cjpm.toml。
     *
     * 判定依据：候选配置文件含 `[workspace]`，且 `members` 中某一项（相对或绝对路径）
     * 规范化后等于本模块根目录。
     */
    private fun resolveWorkspaceManifest(): WorkspaceManifest? {
        val modulePath = runCatching { rootDir.toNioPath().toAbsolutePath().normalize() }.getOrNull()
            ?: return null
        var dir: VirtualFile? = rootDir.parent
        var depth = 0
        while (dir != null && depth < 8) {
            val candidate = dir.findChild("cjpm.toml")
            if (candidate != null) {
                val config = CjpmTomlParser.parse(candidate)
                val members = config?.workspace?.members.orEmpty()
                if (!members.isEmpty()) {
                    val workspaceDir = runCatching { dir.toNioPath() }.getOrNull()
                    if (workspaceDir != null && members.any { member ->
                            val resolved = runCatching { java.nio.file.Paths.get(member) }.getOrNull()
                                ?: return@any false
                            val absolute = if (resolved.isAbsolute) resolved else workspaceDir.resolve(resolved)
                            runCatching { absolute.toAbsolutePath().normalize() == modulePath }.getOrDefault(false)
                        }
                    ) {
                        LOG.info("Resolved workspace root manifest for module '$name': ${candidate.path}")
                        return WorkspaceManifest(dir, requireNotNull(config) { "workspace manifest vanished: ${candidate.path}" })
                    }
                }
            }
            dir = dir.parent
            depth++
        }
        return null
    }

    /**
     * 合并后的依赖声明：配置 + 声明它的清单目录（解析相对路径用）。
     */
    private data class DeclaredDependency(
        val config: DependencyConfig,
        val declaringDir: java.nio.file.Path,
    )

    /**
     * workspace 根清单：配置 + 其所在目录（相对路径锚点）。
     */
    private data class WorkspaceManifest(
        val dir: VirtualFile,
        val config: CjpmTomlConfig,
    )

    companion object {
        private val LOG = com.intellij.openapi.diagnostic.logger<CjpmModuleImpl>()
    }

    // 实现 UserDataHolder 接口
    override fun <T> getUserData(key: Key<T>): T? = userDataHolder.getUserData(key)

    override fun <T> putUserData(key: Key<T>, value: T?) = userDataHolder.putUserData(key, value)

    override val configFile: VirtualFile?
        get() = rootDir.findChild("cjpm.toml")

    override val sourceSets: List<CjSourceSet> by lazy {
        buildSourceSets()
    }

    /**
     * 编译时依赖（源码依赖和二进制依赖）
     *
     * 从 cjpm.toml 中解析编译时依赖，包括：
     * - 外部库依赖 (Library)
     * - 路径依赖/模块依赖 (Path)
     * - Git 依赖 (Git)
     * - 二进制依赖 (Binary)
     * - 标准库依赖 (Stdlib)
     */
    override val dependencies: List<CjDependency> by lazy {
        buildCompileDependencies()
    }

    /**
     * 测试依赖
     *
     * 从 cjpm.toml 的 [test-dependencies] 中解析测试依赖
     */
    override val testDependencies: List<CjDependency> by lazy {
        buildTestDependencies()
    }

    /**
     * 模块元数据
     *
     * 从 cjpm.toml 的 [package] 配置中读取元数据信息
     */
    override val metadata: CjPackageMetadata by lazy {
        object : CjPackageMetadata {
            override val name: String = this@CjpmModuleImpl.name
            override val group: String? = null
            override val version: CjVersion = CjVersion(packageConfig.version)
            override val description: String? = packageConfig.description
            override val authors: List<String> = packageConfig.authors ?: emptyList()
            override val license: String? = packageConfig.license
            override val repositoryUrl: String? = packageConfig.repositoryUrl
            override val dependencies: List<CjDependency> = this@CjpmModuleImpl.dependencies
            override val localPath: java.nio.file.Path = rootDir.toNioPath()
            override val outputType: CjOutputType? = when (packageConfig.outputType) {
                OutputType.EXECUTABLE -> CjOutputType.EXECUTABLE
                OutputType.STATIC -> CjOutputType.STATIC
                OutputType.DYNAMIC -> CjOutputType.DYNAMIC
            }
        }
    }


    /**
     * 构建编译时依赖（源码依赖和二进制依赖）
     *
     * 从 cjpm.toml 的 [dependencies] 和当前目标平台的 [target.<triple>.dependencies] 及 [target.<triple>.bin-dependencies] 中解析编译时依赖
     */
    private fun buildCompileDependencies(): List<CjDependency> {
        val manifestFile = configFile ?: return emptyList()
        val config = CjpmTomlParser.parse(manifestFile) ?: return emptyList()

        val result = mutableListOf<CjDependency>()

        // 当前目标平台的有效配置（全局 + 平台段合成，L0 配置合成层）
        val sdk = project.intellijProject.cjSdk
        val targetTriple = sdk?.version?.targetPlatform
        val effective = CjpmEffectiveConfigBuilder.forTarget(config, targetTriple)

        // 1. 源码依赖：workspace 基线 + 模块自身声明
        //
        // cjpm 语义（cjpm_manual §workspace）：workspace 根的 [dependencies] 对所有成员生效。
        // 成员重复声明同名依赖时 cjpm 会判为同名冲突（实测），此处仍按"模块优先"合并，
        // 保证 IDE 侧能看到一份依赖，同时记录 warn 提示配置问题。
        val moduleDir = rootDir.toNioPath()
        val mergedDependencies = LinkedHashMap<String, DeclaredDependency>()
        workspaceRootManifest?.let { manifest ->
            val workspaceDir = manifest.dir.toNioPath()
            CjpmEffectiveConfigBuilder.forTarget(manifest.config, targetTriple).dependencies
                .forEach { (workspaceName, workspaceDependency) ->
                    mergedDependencies[workspaceName] = DeclaredDependency(workspaceDependency, workspaceDir)
                }
        }
        effective.dependencies.forEach { (name, depConfig) ->
            if (mergedDependencies.containsKey(name)) {
                LOG.warn(
                    "Dependency '$name' is declared in both the workspace root and this module's cjpm.toml; " +
                        "cjpm treats duplicated declarations as a same-name dependency conflict."
                )
            }
            mergedDependencies[name] = DeclaredDependency(depConfig, moduleDir)
        }
        mergedDependencies.forEach { (name, declared) ->
            result.add(
                createDependencyFromConfig(
                    name,
                    declared.config,
                    CjDependencyScope.COMPILE,
                    declaringDir = declared.declaringDir,
                )
            )
        }

        // 2. 平台段二进制依赖（workspace 基线 + 模块声明）
        val binDependencyConfigs = buildList {
            workspaceRootManifest?.let { manifest ->
                val workspaceDir = manifest.dir.toNioPath()
                CjpmEffectiveConfigBuilder.forTarget(manifest.config, targetTriple).binDependencies?.let {
                    add(it to workspaceDir)
                }
            }
            effective.binDependencies?.let { add(it to moduleDir) }
        }
        for ((binDepsConfig, binBaseDir) in binDependencyConfigs) {
            // workspace 根的 bin-dependencies 相对路径锚定 workspace 目录
            val moduleRoot = binBaseDir
            // 处理 package-option（明确指定的二进制依赖）
            binDepsConfig.packageOption?.forEach { (packageName, cjoPath) ->
                val cjoResolution = CjpmPathResolver.resolve(cjoPath, moduleRoot)
                val resolvedCjoPath = cjoResolution.path
                if (resolvedCjoPath == null) {
                    LOG.warn(
                        "package-option $packageName: " +
                            cjoResolution.issues.joinToString("; ") { it.localizedMessage() }
                    )
                    return@forEach
                }
                result.add(
                    CjDependency.Binary(
                        name = packageName,
                        cjoPath = resolvedCjoPath,
                        libPath = null,  // 自动查找
                        target = effective.targetTriple ?: "",
                        scope = CjDependencyScope.COMPILE,
                        sourceModule = this@CjpmModuleImpl
                    )
                )
            }

            // 处理 path-option（自动扫描的二进制依赖）
            binDepsConfig.pathOption?.forEach { pathStr ->
                val dirResolution = CjpmPathResolver.resolve(pathStr, moduleRoot)
                val scanDir = dirResolution.path
                when {
                    scanDir == null -> LOG.warn(
                        "bin-dependencies path-option: " +
                            dirResolution.issues.joinToString("; ") { it.localizedMessage() }
                    )
                    !scanDir.exists() || !scanDir.isDirectory() ->
                        LOG.warn("path-option directory does not exist: $pathStr")
                    else -> result.addAll(scanDirectoryForBinaryDependencies(scanDir, effective.targetTriple ?: ""))
                }
            }
        }

        // 3. 增加 stdlib
        sdk?.let {
            result.add(
                CjDependency.Stdlib(
                    name = "stdlib",
                    versionReq = VersionRequirement.Exact(CjVersion(it.version.toString())),
                    scope = CjDependencyScope.COMPILE,
                    sourceModule = this@CjpmModuleImpl
                )
            )
        }

        return result
    }

    /**
     * 构建测试依赖
     *
     * 从 cjpm.toml 的 [test-dependencies] 和当前目标平台的 [target.<triple>.test-dependencies] 中解析测试依赖
     */
    private fun buildTestDependencies(): List<CjDependency> {
        val manifestFile = configFile ?: return emptyList()
        val config = CjpmTomlParser.parse(manifestFile) ?: return emptyList()

        val result = mutableListOf<CjDependency>()

        // 全局 + 平台段测试依赖（workspace 基线 + 模块声明，同名时模块优先并记 warn）
        val sdk = project.intellijProject.cjSdk
        val targetTriple = sdk?.version?.targetPlatform
        val effective = CjpmEffectiveConfigBuilder.forTarget(config, targetTriple)

        val moduleDir = rootDir.toNioPath()
        val mergedTestDependencies = LinkedHashMap<String, DeclaredDependency>()
        workspaceRootManifest?.let { manifest ->
            val workspaceDir = manifest.dir.toNioPath()
            CjpmEffectiveConfigBuilder.forTarget(manifest.config, targetTriple).testDependencies
                .forEach { (workspaceName, workspaceDependency) ->
                    mergedTestDependencies[workspaceName] = DeclaredDependency(workspaceDependency, workspaceDir)
                }
        }
        effective.testDependencies.forEach { (name, depConfig) ->
            mergedTestDependencies[name] = DeclaredDependency(depConfig, moduleDir)
        }
        mergedTestDependencies.forEach { (name, declared) ->
            result.add(
                createDependencyFromConfig(
                    name,
                    declared.config,
                    CjDependencyScope.TEST,
                    declaringDir = declared.declaringDir,
                )
            )
        }

        return result
    }

    /**
     * 扫描目录查找所有符合规则的二进制依赖
     *
     * 规则：查找所有 .cjo 文件，包名从文件名提取（去除 .cjo 后缀）
     * 对应的库文件必须为 lib<包名>.so 或 lib<包名>.a
     */
    private fun scanDirectoryForBinaryDependencies(
        directory: java.nio.file.Path,
        targetPlatform: String
    ): List<CjDependency.Binary> {
        val result = mutableListOf<CjDependency.Binary>()

        try {
            java.nio.file.Files.walk(directory, 1).use { paths ->
                paths.filter { it.toString().endsWith(".cjo") }
                    .forEach { cjoPath ->
                        val cjoFileName = cjoPath.fileName.toString()
                        val packageName = cjoFileName.substringBeforeLast(".cjo")

                        // 库文件尽力查找：找不到时仍纳入依赖（libPath=null 语义为自动查找），
                        // 避免因命名变体漏配而让整个依赖从 IDE 中消失
                        val libPath = CjpmLibraryFileRules.find(cjoPath)
                        if (libPath == null) {
                            LOG.info("No matching library file for $cjoPath; adding dependency with libPath=null")
                        }
                        result.add(
                            CjDependency.Binary(
                                name = packageName,
                                cjoPath = cjoPath,
                                libPath = libPath,
                                target = targetPlatform,
                                scope = CjDependencyScope.COMPILE,
                                sourceModule = this@CjpmModuleImpl
                            )
                        )
                    }
            }
        } catch (e: Exception) {
            // 忽略扫描错误
        }

        return result
    }

    /**
     * 查找与 .cjo 文件对应的库文件
     *
     * 规则委托给 [CjpmLibraryFileRules]：按平台查找 lib<完整包名>.so/.a/.lib/.dll
     */
    private fun findLibraryFile(cjoPath: java.nio.file.Path): java.nio.file.Path? {
        return CjpmLibraryFileRules.find(cjoPath)
    }

    /**
     * 从配置创建依赖对象（新实现，使用 sealed class）
     */
    private fun createDependencyFromConfig(
        name: String,
        config: DependencyConfig,
        scope: CjDependencyScope,
        /**
         * 声明该依赖的清单所在目录。相对路径必须相对**声明清单**解析：
         * workspace 根的 `path = "../libs/x"` 锚点是 workspace 根，而不是成员模块目录。
         */
        declaringDir: java.nio.file.Path = rootDir.toNioPath(),
    ): CjDependency {
        val version = CjVersion(config.version)
        val versionReq = VersionRequirement.Exact(version)

        return when {
            // 路径依赖 - 立即解析相对路径为绝对路径
            config.path != null -> {
                val anchor = declaringDir
                val pathResolution = CjpmPathResolver.resolve(config.path, anchor)
                val resolvedPath = pathResolution.path
                    ?: run {
                        // 展开失败时保留原始字面量行为，交由后续依赖解析报错
                        LOG.warn(
                            "path dependency: " +
                                pathResolution.issues.joinToString("; ") { it.localizedMessage() } +
                                "; keeping raw value"
                        )
                        val rawPath = java.nio.file.Paths.get(config.path)
                        if (rawPath.isAbsolute) rawPath else anchor.resolve(rawPath).normalize()
                    }

                CjDependency.Path(
                    name = name,
                    path = resolvedPath,  // 存储绝对路径
                    versionReq = versionReq,
                    scope = scope,
                    sourceModule = this@CjpmModuleImpl
                )
            }

            // Git 依赖
            config.git != null -> {
                val ref = when {
                    config.branch != null -> GitRef.Branch(config.branch)
                    config.tag != null -> GitRef.Tag(config.tag)
                    config.rev != null -> GitRef.Rev(config.rev)
                    else -> GitRef.Branch("main")  // 默认分支
                }

                CjDependency.Git(
                    name = name,
                    url = config.git,
                    ref = ref,
                    versionReq = versionReq,
                    scope = scope,
                    sourceModule = this@CjpmModuleImpl
                )
            }

            // 库依赖（默认）
            else -> CjDependency.Library(
                name = name,
                versionReq = versionReq,
                scope = scope,
                sourceModule = this@CjpmModuleImpl
            )
        }
    }


    private fun buildSourceSets(): List<CjSourceSet> {
        val srcDir = packageConfig.srcDir
        val targetDir = packageConfig.targetDir
        val srcFile = rootDir.findFileByRelativePath(srcDir)

        return if (srcFile != null) {
            listOf(
                CjpmSourceSetImpl(
                    name = "main",
                    rootDir = rootDir,
                    srcDir = srcDir,
                    targetDir = targetDir,
                    isTest = false
                )
            )
        } else {
            emptyList()
        }
    }


}

/**
 * CJPM 源码集实现
 */
class CjpmSourceSetImpl(
    override val name: String,
    private val rootDir: VirtualFile,
    private val srcDir: String,
    private val targetDir: String,
    override val isTest: Boolean
) : CjSourceSet {

    companion object {
        private val LOG = com.intellij.openapi.diagnostic.logger<CjpmSourceSetImpl>()
    }

    override val sourceRoots: List<VirtualFile>
        get() {
            if (!rootDir.isValid) {
                LOG.debug("Source roots check: rootDir is invalid for $srcDir")
                return emptyList()
            }
            val srcFile = rootDir.findFileByRelativePath(srcDir)
            if (srcFile == null) {
                LOG.debug("Source roots check: srcFile not found at path: ${rootDir.path}/$srcDir")
                return emptyList()
            }
            if (!srcFile.isValid) {
                LOG.debug("Source roots check: srcFile is invalid: ${srcFile.path}")
                return emptyList()
            }
            if (!srcFile.isDirectory) {
                LOG.debug("Source roots check: srcFile is not a directory: ${srcFile.path}")
                return emptyList()
            }
            LOG.debug("Source roots check: found valid source root: ${srcFile.path}")
            return listOf(srcFile)
        }

    override val resourceRoots: List<VirtualFile>
        get() {
            if (!rootDir.isValid) return emptyList()
            val resourcesDir = rootDir.findFileByRelativePath("resources")
            return if (resourcesDir != null && resourcesDir.isValid && resourcesDir.isDirectory) {
                listOf(resourcesDir)
            } else {
                emptyList()
            }
        }

    override val outputDirectory: List<VirtualFile>
        get() {
            if (!rootDir.isValid) {
                LOG.debug("Output directory check: rootDir is invalid for $targetDir")
                return emptyList()
            }
            val targetDirFile = rootDir.findFileByRelativePath(targetDir)
            if (targetDirFile == null) {
                LOG.debug("Output directory check: targetDir not found at path: ${rootDir.path}/$targetDir")
                return emptyList()
            }
            if (!targetDirFile.isValid) {
                LOG.debug("Output directory check: targetDir is invalid: ${targetDirFile.path}")
                return emptyList()
            }
            if (!targetDirFile.isDirectory) {
                LOG.debug("Output directory check: targetDir is not a directory: ${targetDirFile.path}")
                return emptyList()
            }
            LOG.debug("Output directory check: found valid output directory: ${targetDirFile.path}")
            return listOf(targetDirFile)
        }
}

 