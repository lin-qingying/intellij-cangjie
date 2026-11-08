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

package org.cangnova.cangjie.macro.compiler

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.SystemInfo
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.io.systemIndependentPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.*
import org.cangnova.cangjie.project.service.CjProjectsService
import org.cangnova.cangjie.result.CjResult
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * 编译器宏编译提供者
 *
 * 通过调用 `cjc -p <package_dir> --compile-macro` 命令来编译宏声明。
 * 参照 LSP/CJLint 实现，每个宏包独立编译，输出动态库到构建输出目录。
 *
 * ## 命令格式
 *
 * ```
 * cjc -p <package_dir> --compile-macro
 * ```
 *
 * ## 输出目录
 *
 * 输出目录通过 `cangjie-project` 模块的 `CjSourceSet.outputDirectory` 获取，
 * 与项目正常构建输出路径一致。
 * 完整输出路径为 `<outputDirectory>/release/<targetPlatform>/`。
 *
 * ## 输出说明
 *
 * `--compile-macro` 会编译宏声明并生成动态库文件：
 * - Windows: `lib-macro_<package_name>.dll`
 * - Linux: `lib-macro_<package_name>.so`
 * - macOS: `lib-macro_<package_name>.dylib`
 */
class CompilerMacroCompilationProvider(private val project: Project) {

    private val logger = Logger.getInstance(CompilerMacroCompilationProvider::class.java)

    /**
     * 最近一次编译成功的宏包目录列表
     *
     * 用于在宏展开时添加到 import path 中，让编译器能找到动态库
     */
    @Volatile
    var compiledMacroPackageDirs: List<String> = emptyList()
        private set

    /** 宏函数调试构建独立记录，避免覆盖普通展开引擎使用的宏库搜索路径。 */
    @Volatile
    var debugCompiledMacroPackageDirs: List<String> = emptyList()
        private set

    /**
     * 检查编译器是否可用
     */
    fun isAvailable(): Boolean {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
        if (sdk == null || !sdk.isValid) {
            return false
        }

        return sdk.getExecutable("cjc").toFile().exists()
    }

    /**
     * 编译项目中的所有宏声明
     *
     * 扫描项目中所有包含 `macro package` 声明的源文件，
     * 确定各宏包的源码目录，然后逐个编译。
     *
     * @param contextFile 触发宏展开的源文件，传入后将优先通过语义定位器精确查找相关宏包；
     *                    null 表示全项目范围扫描
     */
    suspend fun compileAllMacrosInProject(
        options: MacroCompilationOptions,
        contextFile: VirtualFile? = null
    ): CjResult<MacroCompilationResult, MacroCompilationError> {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: return CjResult.Err(MacroCompilationError.SdkNotConfigured())

        if (!sdk.isValid) {
            return CjResult.Err(MacroCompilationError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.sdk.invalid")))
        }

        val cjProject = CjProjectsService.getInstance(project).cjProject
        if (!cjProject.isValid) {
            return CjResult.Err(MacroCompilationError.InternalError(CangJieMacroBundle.message("macro.compilation.error.project.dir.unavailable")))
        }

        val projectDir = cjProject.rootDir

        // 查找宏包目录（每个宏包的源码目录）
        val macroPackageDirs = findMacroPackageDirectories(projectDir, contextFile)
        if (macroPackageDirs.isEmpty()) {
            return CjResult.Err(MacroCompilationError.NoMacrosFound(projectDir.path))
        }

        return try {
            compileAllMacroPackages(sdk, macroPackageDirs, options)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CjResult.Err(MacroCompilationError.InternalError(e.message ?: CangJieMacroBundle.message("macro.error.unknown"), e))
        }
    }

    /**
     * 编译指定文件所在的宏包
     */
    suspend fun compileMacros(
        file: VirtualFile,
        options: MacroCompilationOptions
    ): CjResult<MacroCompilationResult, MacroCompilationError> {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: return CjResult.Err(MacroCompilationError.SdkNotConfigured())

        if (!sdk.isValid) {
            return CjResult.Err(MacroCompilationError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.sdk.invalid")))
        }

        // 宏包目录 = 宏源文件的父目录
        val packageDir = file.parent?.path
            ?: return CjResult.Err(MacroCompilationError.InternalError(CangJieMacroBundle.message("macro.compilation.error.macro.pkg.dir.unavailable")))

        return try {
            compileAllMacroPackages(sdk, listOf(packageDir), options)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CjResult.Err(MacroCompilationError.InternalError(e.message ?: CangJieMacroBundle.message("macro.error.unknown"), e))
        }
    }

    /**
     * 获取宏编译输出目录
     *
     * 优先使用 cangjie-project 提供的模块输出目录（`CjSourceSet.outputDirectory`）；
     * 若模块尚未构建（输出目录不存在），回退到 null。
     */
    fun getOutputDirectory(file: VirtualFile): Path? {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk() ?: return null
        val packagePath = file.parent?.let { Path.of(it.path) } ?: return null
        val baseDirectory = defaultOutputDirectory(sdk) ?: return null
        val fingerprint = macroPackageFingerprint(sdk, packagePath, debugSymbols = false)
        return MacroCompilerOutputCache.outputDirectory(baseDirectory, packagePath, fingerprint)
    }

    /**
     * 检查文件是否需要重新编译
     */
    fun needsRecompilation(file: VirtualFile): Boolean {
        val outputDir = getOutputDirectory(file) ?: return true
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk() ?: return true
        val packagePath = file.parent?.let { Path.of(it.path) } ?: return true
        val fingerprint = macroPackageFingerprint(sdk, packagePath, debugSymbols = false)
        return !MacroCompilerOutputCache.isSuccessful(outputDir, fingerprint)
    }

    /**
     * 逐个编译宏包
     *
     * 命令：`cjc -p <package_src_dir> --compile-macro`，工作目录设置为输出目录。
     *
     * 输出目录优先使用 cangjie-project 提供的模块输出目录；
     * 若输出目录尚不存在（首次构建前），回退到项目根目录。
     */
    private suspend fun compileAllMacroPackages(
        sdk: CjSdk,
        packageDirs: List<String>,
        options: MacroCompilationOptions
    ): CjResult<MacroCompilationResult, MacroCompilationError> = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val allOutputFiles = mutableListOf<Path>()
        val allCompiledOutputDirs = mutableListOf<String>()
        val allOutput = StringBuilder()

        // 确定输出目录：从 cangjie-project 获取已有的模块输出目录
        val cjProject = CjProjectsService.getInstance(project).cjProject
        val outputBaseDirectory = options.outputDir?.toAbsolutePath()?.normalize()
            ?: defaultOutputDirectory(sdk)
            ?: Files.createTempDirectory("cj-macro-build")

        var hasFailures = false
        var hasTimedOut = false

        for (packageDir in packageDirs) {
            val packageDirFile = File(packageDir)
            if (!packageDirFile.exists() || !packageDirFile.isDirectory) {
                logger.warn("宏包目录不存在: $packageDir")
                hasFailures = true
                continue
            }

            try {
                val packagePath = Path.of(packageDir).toAbsolutePath().normalize()
                val forcedBuildId = if (options.forceRecompile) UUID.randomUUID().toString() else null
                val fingerprint = macroPackageFingerprint(
                    sdk = sdk,
                    packagePath = packagePath,
                    debugSymbols = options.debugSymbols,
                    forcedBuildId = forcedBuildId,
                )
                val outputDirectory = MacroCompilerOutputCache.outputDirectory(
                    outputBaseDirectory,
                    packagePath,
                    fingerprint,
                )

                MacroCompilerOutputCache.lockFor(outputDirectory).withLock {
                    if (!options.forceRecompile && MacroCompilerOutputCache.isSuccessful(outputDirectory, fingerprint)) {
                        logger.debug("复用已验证的宏编译产物: $packageDir -> $outputDirectory")
                        allCompiledOutputDirs.add(outputDirectory.toString())
                        allOutputFiles += MacroCompilerArtifacts.findIn(outputDirectory)
                            .filterNot(allOutputFiles::contains)
                        return@withLock
                    }

                    // CJC 将宏产物写入工作目录；`--compile-macro` 不支持 `-o`。
                    val stagingDirectory = outputDirectory.resolveSibling(
                        "${outputDirectory.fileName}.compile-${UUID.randomUUID()}",
                    )
                    Files.createDirectories(stagingDirectory)
                    try {
                        val normalizedStage = stagingDirectory.toAbsolutePath().normalize()
                        val workingDirectory = if (SystemInfo.isWindows && normalizedStage.toString().length >= 240) {
                            // Windows 长路径：加 \\?\ 前缀，避免 CreateProcess error=267。
                            Path.of("\\\\?\\" + normalizedStage)
                        } else {
                            normalizedStage
                        }
                        val commandLine = GeneralCommandLine().apply {
                            exePath = sdk.getExecutable("cjc").systemIndependentPath
                            addParameters(MacroCompilerArguments.compilePackage(packageDir, options.debugSymbols))
                            workDirectory = shortWindowsPath(workingDirectory.toFile())
                            charset = Charset.forName("UTF-8")
                            environment.putAll(sdk.getEnvironment())
                        }

                        logger.debug("执行宏编译命令: ${commandLine.commandLineString}")

                        val handler = CapturingProcessHandler(commandLine)
                        val timeoutMs = (options.timeoutMs.takeIf { it > 0 }
                            ?: Registry.intValue("cangjie.macro.compilation.timeout.ms").toLong()).toInt()
                        val indicator = ProgressManager.getGlobalProgressIndicator()
                        val output = if (indicator != null) {
                            handler.runProcessWithProgressIndicator(indicator, timeoutMs)
                        } else {
                            handler.runProcess(timeoutMs)
                        }

                        if (output.isTimeout) {
                            hasFailures = true
                            hasTimedOut = true
                            logger.warn("宏包编译超时 (${timeoutMs}ms): $packageDir")
                            allOutput.appendLine("宏包编译超时 (${timeoutMs}ms): $packageDir")
                            allOutput.appendLine(output.stderr)
                            return@withLock
                        }

                        if (output.exitCode != 0) {
                            hasFailures = true
                            logger.warn(
                                "宏包编译失败 (SDK ${sdk.id} at ${sdk.homePath}, " +
                                    "${sdk.getExecutable("cjc")}, $packageDir): ${output.stderr}"
                            )
                            allOutput.appendLine(CangJieMacroBundle.message("macro.compilation.output.failed", packageDir, output.stderr))
                            return@withLock
                        }

                        if (!MacroCompilerArtifacts.hasCompleteMacroArtifacts(stagingDirectory)) {
                            hasFailures = true
                            allOutput.appendLine("宏包编译未生成完整的宏库与 CJO 产物: $packageDir")
                            return@withLock
                        }

                        val completedFingerprint = macroPackageFingerprint(
                            sdk = sdk,
                            packagePath = packagePath,
                            debugSymbols = options.debugSymbols,
                            forcedBuildId = forcedBuildId,
                        )
                        if (completedFingerprint != fingerprint) {
                            hasFailures = true
                            allOutput.appendLine("宏包源码或工具链在编译期间发生变化，未发布编译产物: $packageDir")
                            return@withLock
                        }

                        MacroCompilerOutputCache.publish(stagingDirectory, outputDirectory, fingerprint)
                        allCompiledOutputDirs.add(outputDirectory.toString())
                        allOutputFiles += MacroCompilerArtifacts.findIn(outputDirectory)
                            .filterNot(allOutputFiles::contains)
                        allOutput.appendLine(output.stdout)
                        allOutput.appendLine(output.stderr)
                    } finally {
                        MacroCompilerOutputCache.deleteTree(stagingDirectory)
                    }
                }
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hasFailures = true
                logger.warn("编译宏包失败 ($packageDir): ${e.message}")
                allOutput.appendLine(CangJieMacroBundle.message("macro.compilation.output.exception", packageDir, e.message ?: ""))
            }
        }

        val compilationTime = System.currentTimeMillis() - startTime

        if (hasFailures || allCompiledOutputDirs.isEmpty()) {
            if (hasTimedOut) {
                return@withContext CjResult.Err(MacroCompilationError.Timeout(options.timeoutMs))
            }
            return@withContext CjResult.Err(
                MacroCompilationError.CompilationFailed(
                    commandLine = "cjc -p <dirs> --compile-macro",
                    exitCode = 1,
                    stderr = allOutput.toString()
                )
            )
        }

        // 普通与调试产物分开记录，避免 attach 调试所需的 `-g -O0` 输出污染普通展开路径。
        if (options.debugSymbols) {
            debugCompiledMacroPackageDirs = allCompiledOutputDirs
        } else {
            compiledMacroPackageDirs = allCompiledOutputDirs
        }

        CjResult.Ok(
            MacroCompilationResult(
                compiledFiles = packageDirs,
                outputFiles = allOutputFiles,
                outputDirectory = Path.of(allCompiledOutputDirs.first()),
                compilationTimeMs = compilationTime,
                compilerOutput = allOutput.toString()
            )
        )
    }

    private fun defaultOutputDirectory(sdk: CjSdk): Path? {
        val cjProject = CjProjectsService.getInstance(project).cjProject
        val allModules = buildList {
            cjProject.module?.let(::add)
            cjProject.workspace?.modules?.let(::addAll)
        }
        val baseDirectory = allModules
            .flatMap { it.sourceSets }
            .flatMap { it.outputDirectory }
            .firstOrNull()
            ?.path

        if (baseDirectory != null) {
            val targetPlatform = sdk.version?.targetPlatform
            return if (targetPlatform != null) {
                Path.of(baseDirectory, "release", targetPlatform)
            } else {
                Path.of(baseDirectory)
            }
        }

        if (!cjProject.isValid) return null
        val targetPlatform = sdk.version?.targetPlatform
        return if (targetPlatform != null) {
            Path.of(cjProject.rootDir.path, "target", "release", targetPlatform)
        } else {
            Path.of(cjProject.rootDir.path, "target")
        }
    }

    private fun macroPackageFingerprint(
        sdk: CjSdk,
        packagePath: Path,
        debugSymbols: Boolean,
        forcedBuildId: String? = null,
    ): String {
        val compilerExecutable = sdk.getExecutable("cjc")
        return MacroCompilerOutputCache.fingerprint(
            sourceRoot = packagePath,
            compilerExecutable = compilerExecutable,
            toolchainIdentity = "${sdk.id}|${sdk.homePath}|${sdk.version}",
            compilerEnvironment = sdk.getEnvironment(),
            compilerArguments = MacroCompilerArguments.compilePackage(packagePath.toString(), debugSymbols),
            forcedBuildId = forcedBuildId,
        )
    }

    /**
     * 查找宏包目录
     *
     * 优先使用 [MacroDeclarationLocator] 扩展点（按优先级降序尝试），
     * 若所有实现均返回 null，则回退到内置文本正则扫描逻辑。
     *
     * 每个目录对应一个宏包，作为 `cjc -p <dir>` 的参数。
     */
    private fun findMacroPackageDirectories(projectDir: VirtualFile, contextFile: VirtualFile? = null): List<String> {
        MacroDeclarationLocator.EP_NAME.extensionList
            .sortedByDescending { it.priority }
            .forEach { locator ->
                val dirs = locator.findMacroPackageDirs(project, contextFile)
                if (dirs != null) return dirs
            }
        // 兜底：内置文本正则扫描
        return findMacroPackageFiles(projectDir)
            .mapNotNull { it.parent?.path }
            .distinct()
    }

    /**
     * 查找项目中包含 `macro package` 声明的源文件
     */
    private fun findMacroPackageFiles(projectDir: VirtualFile): List<VirtualFile> {
        val allFiles = findSourceFiles(projectDir)
        return allFiles.filter { file ->
            try {
                val content = String(file.contentsToByteArray(), Charsets.UTF_8)
                // 匹配 "macro package" 声明（可能前面有 public/internal 等修饰符）
                content.contains(Regex("""(^|\n)\s*(\w+\s+)*macro\s+package\s"""))
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * 查找项目中的所有源文件
     *
     * 通过 cangjie-project 模块获取各模块的源码根目录，
     * 并排除输出目录（避免扫描编译产物）。
     */
    private fun findSourceFiles(projectDir: VirtualFile): List<VirtualFile> {
        val result = mutableListOf<VirtualFile>()
        val projectsService = CjProjectsService.getInstance(project)
        val cjProject = projectsService.cjProject
        val allModules = buildList {
            cjProject.module?.let { add(it) }
            cjProject.workspace?.modules?.let { addAll(it) }
        }

        if (allModules.isNotEmpty()) {
            // 收集所有输出目录路径（用于排除，避免扫描编译产物）
            val excludedPaths = allModules.flatMap { module ->
                module.sourceSets.flatMap { it.outputDirectory }
            }.map { it.path }.toSet()

            // 遍历所有模块的源码根目录
            for (module in allModules) {
                for (sourceSet in module.sourceSets) {
                    for (sourceRoot in sourceSet.sourceRoots) {
                        collectCjFiles(sourceRoot, excludedPaths, result)
                    }
                }
            }
        } else {
            // 回退：扫描整个项目目录（不排除特定目录名）
            collectCjFiles(projectDir, emptySet(), result)
        }

        return result
    }

    /**
     * 递归收集目录中的 .cj 源文件
     *
     * @param dir 起始目录
     * @param excludedPaths 需要跳过的目录路径集合（输出目录）
     * @param result 收集结果列表
     */
    private fun collectCjFiles(
        dir: VirtualFile,
        excludedPaths: Set<String>,
        result: MutableList<VirtualFile>
    ) {
        for (child in dir.children) {
            when {
                child.isDirectory && child.path !in excludedPaths && !child.name.startsWith(".") -> {
                    collectCjFiles(child, excludedPaths, result)
                }
                child.extension == "cj" -> result.add(child)
            }
        }
    }

    /**
     * 检查是否存在已编译的宏动态库
     *
     * 检查项目所有输出目录中是否存在 `lib-macro_*` 文件。
     */
    fun hasCompiledMacroLibs(): Boolean {
        val cjProject = CjProjectsService.getInstance(project).cjProject
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk() ?: return false
        val baseDirectory = defaultOutputDirectory(sdk) ?: return false
        val packageDirs = findMacroPackageDirectories(cjProject.rootDir)
        return packageDirs.isNotEmpty() && packageDirs.all { packageDir ->
            val packagePath = Path.of(packageDir).toAbsolutePath().normalize()
            val fingerprint = macroPackageFingerprint(sdk, packagePath, debugSymbols = false)
            val outputDirectory = MacroCompilerOutputCache.outputDirectory(baseDirectory, packagePath, fingerprint)
            MacroCompilerOutputCache.isSuccessful(outputDirectory, fingerprint)
        }
    }

    /**
     * 查找目录中的宏动态库文件
     *
     * 查找匹配 `lib-macro_*` 模式的动态库文件（.dll/.so/.dylib）
     */
    internal fun findMacroLibsInDir(dir: File): List<File> {
        if (!dir.exists() || !dir.isDirectory) {
            return emptyList()
        }

        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: return emptyList()
        val ext = sdk.macroLibExtension
        return dir.listFiles()?.filter { file ->
            file.name.startsWith("lib-macro_") && file.name.endsWith(".$ext")
        } ?: emptyList()
    }
}

private interface ShortPathKernel32 : Library {
    fun GetShortPathNameW(lpLongPath: WString, lpShortPath: CharArray, cchBuffer: Int): Int
}

private val shortPathKernel32: ShortPathKernel32 by lazy {
    Native.load("kernel32", ShortPathKernel32::class.java)
}

/** Windows 长路径：优先转 8.3 短路径作为子进程工作目录，失败则原样返回。 */
private fun shortWindowsPath(file: java.io.File): java.io.File {
    if (!SystemInfo.isWindows) return file
    return try {
        val buffer = CharArray(1024)
        val length = shortPathKernel32.GetShortPathNameW(WString(file.absolutePath), buffer, buffer.size)
        if (length in 1 until buffer.size) java.io.File(String(buffer, 0, length)) else file
    } catch (_: Throwable) {
        file
    }
}