@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.test

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.testFramework.registerServiceInstance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.cangnova.cangjie.project.model.CjDependency
import org.cangnova.cangjie.project.model.CjModule
import org.cangnova.cangjie.project.model.CjOutputType
import org.cangnova.cangjie.project.model.CjPackage
import org.cangnova.cangjie.project.model.CjPackageMetadata
import org.cangnova.cangjie.project.model.CjProject
import org.cangnova.cangjie.project.model.CjSourceSet
import org.cangnova.cangjie.project.model.CjVersion
import org.cangnova.cangjie.project.model.CjWorkspace
import org.cangnova.cangjie.project.model.PackageId
import org.cangnova.cangjie.project.model.ResolvedDependency
import org.cangnova.cangjie.project.model.ResolvedGraph
import org.cangnova.cangjie.project.model.SourceId
import org.cangnova.cangjie.project.model.VersionRequirement
import org.cangnova.cangjie.project.model.cjSdk
import org.cangnova.cangjie.project.service.CjDependencyService
import org.cangnova.cangjie.project.workspace.CjWorkspaceModelSync
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 中心仓**源码依赖**的建模集成测试。
 *
 * 验证目标（对应 cjpm 语义与 IntelliJ 模型契约）：
 * 1. 源码依赖（`CjPackage.Library` 且落在本地缓存）会被建模为**独立模块**（承担解析）；
 * 2. 宿主模块以 `ModuleDependency` 指向它（写入 iml 的前提）；
 * 3. 库实体同时存在（External Libraries 展示，根指向包根）；
 * 4. 重复 sync 幂等：模块不重建、不重复创建（避免模块 id 失效导致 import 无法解析）。
 */
class CjWorkspaceModelSyncRegistryDependencyTest : AbstractCangJieMultiModuleTest() {
    override val runTestInDispatchThread: Boolean = false

    override fun setUp() {
        super.setUp()
    }

    fun testSourceOnlyRegistryDependencyIsModeledAsLibrary() {
        val depDir = createRegistryPackageDir()
        project.registerServiceInstance(
            CjDependencyService::class.java,
            RegistryDependencyService(project, mapOf(REGISTRY_DEP_NAME to depDir)),
        )
        val cjProject = createProjectWithRegistryDependency(depDir)

        runBlocking(Dispatchers.Default) {
            project.service<CjWorkspaceModelSync>().syncProject(cjProject)
        }

        val snapshot = project.workspaceModel.currentSnapshot

        // 1) 依赖是库（出现在 External Libraries），带源码根
        val library = snapshot.entities(LibraryEntity::class.java)
            .firstOrNull { entity -> entity.name.startsWith("$REGISTRY_DEP_NAME:") }
        assertNotNull(library, "源码依赖应建模为库，实际库列表：${snapshot.entities(LibraryEntity::class.java).map { it.name }.toList()}")
        assertTrue(
            library.roots.any { root -> root.url.url.replace('\\', '/').endsWith("/src") },
            "纯源码库必须有 SOURCES 根（导航/解析依赖它），实际：${library.roots.map { it.url.url }}",
        )

        // 2) 不把依赖建成项目模块（不得污染 modules.xml / 模块列表）
        val dependencyModule = snapshot.entities(ModuleEntity::class.java)
            .firstOrNull { entity -> entity.name == REGISTRY_DEP_NAME }
        assertNull(dependencyModule, "源码依赖不应创建项目模块，实际模块：${snapshot.entities(ModuleEntity::class.java).map { it.name }.toList()}")
    }

    fun testRepeatedSyncKeepsLibraryStable() {
        val depDir = createRegistryPackageDir()
        project.registerServiceInstance(
            CjDependencyService::class.java,
            RegistryDependencyService(project, mapOf(REGISTRY_DEP_NAME to depDir)),
        )
        val cjProject = createProjectWithRegistryDependency(depDir)
        val sync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) { sync.syncProject(cjProject) }
        val first = libraryState()
        runBlocking(Dispatchers.Default) { sync.syncProject(cjProject) }
        val second = libraryState()

        assertEquals(first, second, "重复 sync 不应改变库定义（否则分析层缓存反复失效）")
    }

    private fun libraryState(): List<String> = project.workspaceModel.currentSnapshot
        .entities(LibraryEntity::class.java)
        .filter { entity -> entity.name.startsWith("$REGISTRY_DEP_NAME:") }
        .flatMap { entity -> entity.roots.map { root -> "${root.type}:${root.url.url}" } }
        .sorted()
        .toList()

    /**
     * 源码依赖的产物是"可能没有"的：库根必须能从"仅源码"演进到"二进制 + 源码"。
     *
     * 未构建时只有包根与 src；`cjpm build` 产出 `.cjo` 后重新同步，库根应新增该产物。
     * 这条规则守护"库根永不刷新"的缺陷（会导致 IDE 永远用源码解析、忽略已构建产物）。
     */
    fun testLibraryRootsEvolveWhenCompiledArtifactsAppear() {
        val depDir = createRegistryPackageDir()
        project.registerServiceInstance(
            CjDependencyService::class.java,
            RegistryDependencyService(project, mapOf(REGISTRY_DEP_NAME to depDir)),
        )
        val cjProject = createProjectWithRegistryDependency(depDir)
        val sync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) { sync.syncProject(cjProject) }
        val rootsBefore = libraryRoots()
        assertTrue(
            rootsBefore.none { url -> url.endsWith(".cjo") },
            "未构建时库不应有 .cjo 根，实际：$rootsBefore",
        )

        // 模拟 cjpm build 产出（findCompiledFiles 会扫描依赖包内 depth<=3 的产物）
        val targetDir = depDir.resolve("target")
        Files.createDirectories(targetDir)
        Files.writeString(targetDir.resolve("stdx.cjo"), "fake-cjo")
        createLocalDirectory(targetDir)

        runBlocking(Dispatchers.Default) { sync.syncProject(cjProject) }
        val rootsAfter = libraryRoots()
        assertTrue(
            rootsAfter.any { url -> url.endsWith(".cjo") },
            "构建产物出现后库根应新增 .cjo，实际：$rootsAfter",
        )
        // 演进不能丢源码根（导航依赖它）
        assertTrue(
            rootsAfter.any { url -> url.contains("/src") },
            "演进后必须保留源码根，实际：$rootsAfter",
        )
    }

    private fun libraryRoots(): List<String> = project.workspaceModel.currentSnapshot
        .entities(LibraryEntity::class.java)
        .filter { entity -> entity.name.startsWith("$REGISTRY_DEP_NAME:") }
        .flatMap { entity -> entity.roots.map { root -> root.url.url } }
        .toList()

    private fun dependencyModuleRoots(): List<String> = project.workspaceModel.currentSnapshot
        .entities(ModuleEntity::class.java)
        .filter { entity -> entity.name == REGISTRY_DEP_NAME }
        .flatMap { entity -> entity.contentRoots.map { it.url.url } }
        .sorted()
        .toList()

    private fun createRegistryPackageDir(): Path {
        val depRoot = Files.createTempDirectory("cjpm-registry-$REGISTRY_DEP_NAME-1.0.0")
        val packageSrc = depRoot.resolve("src").resolve(REGISTRY_DEP_NAME)
        Files.createDirectories(packageSrc)
        Files.writeString(packageSrc.resolve("$REGISTRY_DEP_NAME.cj"), "package $REGISTRY_DEP_NAME\n")
        return depRoot
    }

    private fun createProjectWithRegistryDependency(depDir: Path): TestProject {
        val workspaceRoot = createLocalDirectory(Files.createTempDirectory("cangjie-registry-dep"))
        val projectModel = TestProject(
            name = PROJECT_NAME,
            rootDir = workspaceRoot,
            intellijProject = project,
        )
        val hostModule = createModule(projectModel, HOST_MODULE_NAME)
        // 源码依赖：模拟 `cjpm.toml` 的 `stdx = "1.0.0"`
        hostModule.declaredDependencies = listOf(
            stdlibDependency(hostModule),
            CjDependency.Library(
                name = REGISTRY_DEP_NAME,
                versionReq = VersionRequirement.Exact(CjVersion("1.0.0")),
                sourceModule = hostModule,
            ),
        )
        projectModel.workspaceValue = TestWorkspace(
            name = projectModel.name,
            rootDir = workspaceRoot,
            project = projectModel,
            modules = listOf(hostModule),
        )
        // 触发一次 VFS 刷新，确保依赖目录可见（createLocalDirectory 已刷新，这里确保 depDir 也在 VFS 中）
        createLocalDirectory(depDir)
        return projectModel
    }

    private fun createModule(projectModel: TestProject, moduleName: String): TestModule {
        val moduleRootPath = projectModel.rootDir.toNioPath().resolve(moduleName)
        val moduleRoot = createLocalDirectory(moduleRootPath)
        val sourceRoot = createLocalDirectory(moduleRootPath.resolve("src"))
        val module = TestModule(
            name = moduleName,
            rootDir = moduleRoot,
            project = projectModel,
            sourceSets = listOf(TestSourceSet(name = "main", sourceRoots = listOf(sourceRoot))),
        )
        module.declaredDependencies = listOf(stdlibDependency(module))
        return module
    }

    private fun stdlibDependency(module: CjModule) = CjDependency.Stdlib(
        name = "stdlib",
        versionReq = VersionRequirement.Exact(CjVersion("0.0.0")),
        sourceModule = module,
    )

    private class RegistryDependencyService(
        private val intellijProject: Project,
        private val libraryPackages: Map<String, Path>,
    ) : CjDependencyService {
        override suspend fun resolveGraph(root: CjPackage): Result<ResolvedGraph> {
            val rootModule = root as? CjPackage.LocalModule
                ?: error("Expected local module root, got ${root::class.simpleName}")
            val packages = linkedMapOf<PackageId, CjPackage>(rootModule.id to rootModule)
            val dependencies = mutableListOf<ResolvedDependency>()

            for (dependency in rootModule.dependencies) {
                val resolved = when (dependency) {
                    is CjDependency.Stdlib -> resolveStdlib(dependency)
                    is CjDependency.Library -> resolveLibrary(dependency)
                    else -> null
                } ?: continue
                packages[resolved.id] = resolved
                dependencies += ResolvedDependency(
                    declaration = dependency,
                    resolvedTo = resolved.id,
                    enabledFeatures = emptySet(),
                    scope = dependency.scope,
                )
            }

            return Result.success(
                ResolvedGraph(
                    packages = packages,
                    dependencies = mapOf(rootModule.id to dependencies),
                    root = rootModule.id,
                    enabledFeatures = emptyMap(),
                )
            )
        }

        override suspend fun resolveSingle(
            dependency: CjDependency,
            enabledFeatures: Set<String>,
        ): Result<CjPackage> {
            val resolved = when (dependency) {
                is CjDependency.Stdlib -> resolveStdlib(dependency)
                is CjDependency.Library -> resolveLibrary(dependency)
                else -> null
            }
            return resolved?.let(Result.Companion::success)
                ?: Result.failure(IllegalStateException("Unresolved dependency: $dependency"))
        }

        override fun clearCache() = Unit

        private fun resolveStdlib(dependency: CjDependency.Stdlib): CjPackage.Stdlib? {
            val sdk = intellijProject.cjSdk ?: return null
            return CjPackage.Stdlib(
                id = PackageId(
                    name = dependency.name,
                    version = CjVersion(sdk.version?.semver?.parsedVersion),
                    sourceId = SourceId.Stdlib,
                ),
                path = sdk.stdlibPath,
            )
        }

        private fun resolveLibrary(dependency: CjDependency.Library): CjPackage.Library? {
            val downloadPath = libraryPackages[dependency.name] ?: return null
            val version = CjVersion("1.0.0")
            return CjPackage.Library(
                id = PackageId(dependency.name, version, SourceId.Registry("test-registry")),
                metadata = object : CjPackageMetadata {
                    override val name: String = dependency.name
                    override val group: String? = null
                    override val version: CjVersion = version
                    override val description: String? = null
                    override val authors: List<String> = emptyList()
                    override val license: String? = null
                    override val repositoryUrl: String? = null
                    override val dependencies: List<CjDependency> = emptyList()
                    override val localPath: Path? = downloadPath
                    override val outputType: CjOutputType? = null
                },
                dependencies = emptyList(),
                features = emptyMap(),
                registry = null,
                downloadPath = downloadPath,
                checksum = null,
            )
        }
    }

    private class TestProject(
        override val name: String,
        override val rootDir: VirtualFile,
        override val intellijProject: Project,
    ) : CjProject {
        lateinit var workspaceValue: CjWorkspace

        override val isWorkspace: Boolean = false
        override val module: CjModule
            get() = workspaceValue.modules.single()
        override val workspace: CjWorkspace
            get() = workspaceValue
        override val isValid: Boolean = true

        override fun refresh(onComplete: (() -> Unit)?) {
            onComplete?.invoke()
        }

        override fun findModule(name: String): CjModule? = workspaceValue.modules.firstOrNull { it.name == name }
    }

    private class TestWorkspace(
        override val name: String,
        override val rootDir: VirtualFile,
        override val project: CjProject,
        override val modules: List<CjModule>,
    ) : CjWorkspace {
        override val configFile: VirtualFile? = null
        override val sourceSets: List<CjSourceSet> = emptyList()

        override fun findModule(name: String): CjModule? = modules.firstOrNull { it.name == name }
    }

    private class TestModule(
        override val name: String,
        override val rootDir: VirtualFile,
        override val project: CjProject,
        override val sourceSets: List<CjSourceSet>,
    ) : UserDataHolderBase(), CjModule {
        lateinit var declaredDependencies: List<CjDependency>

        override val configFile: VirtualFile? = null
        override val dependencies: List<CjDependency>
            get() = declaredDependencies
        override val metadata: CjPackageMetadata = object : CjPackageMetadata {
            override val name: String = this@TestModule.name
            override val group: String? = null
            override val version: CjVersion = CjVersion("0.0.1")
            override val description: String? = null
            override val authors: List<String> = emptyList()
            override val license: String? = null
            override val repositoryUrl: String? = null
            override val dependencies: List<CjDependency>
                get() = declaredDependencies
            override val localPath: Path = rootDir.toNioPath()
            override val outputType: CjOutputType? = null
        }
    }

    private class TestSourceSet(
        override val name: String,
        override val sourceRoots: List<VirtualFile>,
    ) : CjSourceSet {
        override val resourceRoots: List<VirtualFile> = emptyList()
        override val outputDirectory: List<VirtualFile> = emptyList()
        override val isTest: Boolean = false
    }

    private companion object {
        private const val PROJECT_NAME = "registry-dep-project"
        private const val HOST_MODULE_NAME = "app"
        private const val REGISTRY_DEP_NAME = "stdx"
    }
}
