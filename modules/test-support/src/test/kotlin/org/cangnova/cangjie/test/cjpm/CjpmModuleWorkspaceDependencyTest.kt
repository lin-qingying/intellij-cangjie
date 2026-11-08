/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package org.cangnova.cangjie.test.cjpm

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.cjpm.project.model.toml.PackageConfig
import org.cangnova.cangjie.cjpm.project.CjpmModuleImpl
import org.cangnova.cangjie.project.model.CjDependency
import org.cangnova.cangjie.project.model.CjModule
import org.cangnova.cangjie.project.model.CjPackageMetadata
import org.cangnova.cangjie.project.model.CjProject
import org.cangnova.cangjie.project.model.CjWorkspace
import org.cangnova.cangjie.cjpm.project.model.toml.OutputType
import org.cangnova.cangjie.test.AbstractCangJieMultiModuleTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue

/**
 * cjpm workspace 作用域回归测试。
 *
 * cjpm 语义（`cjpm_manual` §workspace）：workspace 根 `cjpm.toml` 的 `[dependencies]`
 * 对所有成员模块生效，成员**不重复声明**（实测重复声明会被 cjpm 判为同名冲突）。
 * 因此 IDE 侧必须向上解析 workspace 根并与模块自身依赖合并，否则 workspace 工程
 * 的依赖会整体缺失。
 */
class CjpmModuleWorkspaceDependencyTest : AbstractCangJieMultiModuleTest() {

    override val runTestInDispatchThread: Boolean = false

    fun testWorkspaceRootDependenciesAreMergedIntoMember() {
        val workspaceRoot = Files.createTempDirectory("cjpm-workspace")
        writeWorkspaceManifest(workspaceRoot)
        val moduleRoot = writeModuleManifest(workspaceRoot, moduleName = "app")

        val module = createModule(moduleRoot, project)

        val dependencyNames = module.dependencies.map { dependency -> dependency.name }
        assertTrue(
            "stdx" in dependencyNames,
            "workspace 根声明的依赖必须对成员可见，实际依赖：$dependencyNames",
        )
        assertTrue(
            "stdx" in module.workspaceDependencyNames,
            "workspace 来源的依赖名应记录在 workspaceDependencyNames，实际：${module.workspaceDependencyNames}",
        )
    }

    fun testModuleDeclaredDependencyIsNotMarkedAsWorkspaceScoped() {
        val workspaceRoot = Files.createTempDirectory("cjpm-workspace-local")
        writeWorkspaceManifest(workspaceRoot)
        val moduleRoot = writeModuleManifest(
            workspaceRoot,
            moduleName = "app",
            extraDependencies = """
                [dependencies]
                mycrypto = "1.0.0"
            """.trimIndent(),
        )

        val module = createModule(moduleRoot, project)

        val dependencyNames = module.dependencies.map { dependency -> dependency.name }
        assertTrue("stdx" in dependencyNames, "workspace 基线依赖应合并进来，实际：$dependencyNames")
        assertTrue("mycrypto" in dependencyNames, "模块自身声明应保留，实际：$dependencyNames")
        assertTrue(
            "mycrypto" !in module.workspaceDependencyNames,
            "模块级依赖不应被标记为 workspace 作用域，实际：${module.workspaceDependencyNames}",
        )
    }

    private fun createModule(moduleRoot: VirtualFile, intellijProject: Project): CjpmModuleImpl {
        val cjProject = FakeCjProject(intellijProject, moduleRoot.parent)
        return CjpmModuleImpl(
            name = "app",
            rootDir = moduleRoot,
            project = cjProject,
            packageConfig = PackageConfig(
                cjcVersion = "1.0.0",
                name = "app",
                version = "0.1.0",
                outputType = OutputType.EXECUTABLE,
            ),
        )
    }

    private fun writeWorkspaceManifest(workspaceRoot: Path) {
        Files.writeString(
            workspaceRoot.resolve("cjpm.toml"),
            """
            [workspace]
            members = ["app"]

            [dependencies]
            stdx = "1.1.0"
            """.trimIndent(),
        )
    }

    private fun writeModuleManifest(
        workspaceRoot: Path,
        moduleName: String,
        extraDependencies: String = "",
    ): VirtualFile {
        val moduleDir = workspaceRoot.resolve(moduleName)
        Files.createDirectories(moduleDir)
        val manifest = buildString {
            appendLine("[package]")
            appendLine("cjc-version = \"1.0.0\"")
            appendLine("name = \"$moduleName\"")
            appendLine("version = \"0.1.0\"")
            appendLine("output-type = \"executable\"")
            if (extraDependencies.isNotEmpty()) {
                appendLine()
                append(extraDependencies)
            }
        }
        Files.writeString(moduleDir.resolve("cjpm.toml"), manifest)
        return createLocalDirectory(moduleDir)
    }

    private class FakeCjProject(
        override val intellijProject: Project,
        override val rootDir: VirtualFile,
    ) : CjProject {
        override val name: String = "workspace"
        override val isWorkspace: Boolean = true
        override val module: CjModule? = null
        override val workspace: CjWorkspace = object : CjWorkspace {
            override val name: String = "workspace"
            override val rootDir: VirtualFile = this@FakeCjProject.rootDir
            override val project: CjProject = this@FakeCjProject
            override val modules: List<CjModule> = emptyList()
            override val configFile: VirtualFile? = null
            override val sourceSets: List<org.cangnova.cangjie.project.model.CjSourceSet> = emptyList()
            override fun findModule(name: String): CjModule? = null
        }
        override val isValid: Boolean = true

        override fun refresh(onComplete: (() -> Unit)?) {
            onComplete?.invoke()
        }

        override fun findModule(name: String): CjModule? = null

        @Suppress("unused")
        val metadata: CjPackageMetadata? = null

        @Suppress("unused")
        val unused: CjDependency? = null
    }
}
