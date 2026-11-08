@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.test

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.testFramework.registerServiceInstance
import kotlinx.coroutines.Dispatchers
import com.intellij.psi.PsiManager
import org.cangnova.cangjie.analysis.api.platform.analysisMessageBus
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEventListener
import org.cangnova.cangjie.analysis.api.platform.modification.publishGlobalSourceModuleStateModificationEvent
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider
import org.cangnova.cangjie.analysis.decompiled.psi.file.CjDecompiledFile
import kotlinx.coroutines.runBlocking
import org.cangnova.cangjie.psi.stubs.CangJieCompiledFileErrors
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import org.cangnova.cangjie.projectStructure.toCaSourceModule
import org.cangnova.cangjie.project.model.CjDependency
import org.cangnova.cangjie.project.model.CjModule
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
import org.cangnova.cangjie.project.model.cjSdk
import org.cangnova.cangjie.project.service.CjDependencyService
import org.cangnova.cangjie.project.workspace.CjWorkspaceModelSync
import org.cangnova.cangjie.toolchain.api.CANGJIE_PROJECT_SDK_CONFIG_TOPIC
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfigChangedEvent
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfigListener
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertEquals as assertEqualsKt
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CjWorkspaceModelSyncStdlibTest : AbstractCangJieMultiModuleTest() {
    override val runTestInDispatchThread: Boolean = false

    override fun setUp() {
        super.setUp()
        registerToolchain("CangJie Test SDK", "std.cjo", "std/std.core.cjo", "std/std.objectpool.cjo")
    }

    fun testDeclarationSidecarsAreExcludedFromSourceContent() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))
        val cjProject = createWorkspaceProject()
        val root = cjProject.rootDir.toNioPath()
        val paths = listOf("app/src/api.cj.d", "app/src/nested/api.cj.d", "lib/src/api.cj.d", "app/src/impl.cj")
        for (relative in paths) {
            val path = root.resolve(relative)
            Files.createDirectories(path.parent)
            Files.writeString(path, "package sample\nclass Box {}")
        }
        runBlocking(Dispatchers.Default) {
            project.service<CjWorkspaceModelSync>().syncProject(cjProject)
        }
        val fileSystem = com.intellij.openapi.vfs.LocalFileSystem.getInstance()
        val index = com.intellij.openapi.roots.ProjectFileIndex.getInstance(project)
        for (relative in paths) {
            val file = requireNotNull(fileSystem.refreshAndFindFileByNioFile(root.resolve(relative)))
            com.intellij.openapi.application.ReadAction.run<RuntimeException> {
                val isSidecar = relative.endsWith(org.cangnova.cangjie.CjSourceKind.DECLARATION_SUFFIX)
                assertEquals(isSidecar, index.isExcluded(file), relative)
                assertEquals(!isSidecar, index.isInSourceContent(file), relative)
            }
        }
    }

    fun testWorkspaceStdlibIsRegisteredAsSingleProjectLibrary() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()

        runBlocking(Dispatchers.Default) {
            project.service<CjWorkspaceModelSync>().syncProject(cjProject)
        }

        val sdk = requireNotNull(project.cjSdk)
        val snapshot = project.workspaceModel.currentSnapshot
        val stdlibLibraries = snapshot.entities(LibraryEntity::class.java)
            .filter(::isStdlibProjectLibrary)
            .toList()

        assertEquals(1, stdlibLibraries.size)
        assertTrue(stdlibLibraries.single().roots.any { root ->
            root.url.url.replace('\\', '/').contains(sdk.stdlibPath.toString().replace('\\', '/'))
        })

        val appModuleEntity = snapshot.entities(ModuleEntity::class.java).first { it.name == "sync-workspace.app" }
        val libModuleEntity = snapshot.entities(ModuleEntity::class.java).first { it.name == "sync-workspace.lib" }
        val appStdlibDependency = appModuleEntity.dependencies.filterIsInstance<LibraryDependency>().single(::isStdlibDependency)
        val libStdlibDependency = libModuleEntity.dependencies.filterIsInstance<LibraryDependency>().single(::isStdlibDependency)

        assertEquals(appStdlibDependency.library, libStdlibDependency.library)
    }

    fun testWorkspaceStdlibProjectLibraryIsVisibleThroughOpenApiLibraryTable() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()

        runBlocking(Dispatchers.Default) {
            project.service<CjWorkspaceModelSync>().syncProject(cjProject)
        }

        val stdlibName = currentStdlibLibraryName()
        val openApiLibrary = LibraryTablesRegistrar.getInstance()
            .getLibraryTable(project)
            .getLibraryByName(stdlibName)

        assertNotNull(openApiLibrary, "stdlib project library must be bridged into Project Library Table")
        assertTrue(openApiLibrary.getFiles(com.intellij.openapi.roots.OrderRootType.CLASSES).isNotEmpty())
    }

    fun testStaleStdlibProjectLibraryIsCollapsedToCurrentSdkLibrary() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        val workspaceSync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        injectStaleStdlibProjectLibrary()

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val snapshot = project.workspaceModel.currentSnapshot
        val stdlibLibraries = snapshot.entities(LibraryEntity::class.java)
            .filter(::isStdlibProjectLibrary)
            .toList()

        assertEquals(1, stdlibLibraries.size)
        assertEquals(currentStdlibLibraryName(), stdlibLibraries.single().name)
    }

    fun testRemovingSdkClearsStdlibLibraryAndDependencies() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        val workspaceSync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        CjProjectSdkConfig.getInstance(project).setProjectSdkId(null)

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val snapshot = project.workspaceModel.currentSnapshot
        val stdlibLibraries = snapshot.entities(LibraryEntity::class.java)
            .filter(::isStdlibProjectLibrary)
            .toList()

        assertTrue(stdlibLibraries.isEmpty())

        val moduleLibraryDependencies = snapshot.entities(ModuleEntity::class.java)
            .filter { it.name == "sync-workspace.app" || it.name == "sync-workspace.lib" }
            .flatMap { entity -> entity.dependencies.filterIsInstance<LibraryDependency>() }

        assertTrue(moduleLibraryDependencies.none(::isStdlibDependency))
    }

    fun testSwitchingSdkRefreshesSharedStdlibLibraryRoots() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        val workspaceSync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val firstRoots = currentStdlibRoots()
        val switchedSdk = registerToolchain("switched-sdk", "std.cjo", "std/std.core.cjo", "std/std.objectpool.cjo")

        CjProjectSdkConfig.getInstance(project).setProjectSdkId(switchedSdk.id)

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val stdlibLibrary = currentStdlibLibrary()
        val refreshedRoots = stdlibLibrary.roots.map { it.url.url }.toSet()

        assertEquals(1, project.workspaceModel.currentSnapshot.entities(LibraryEntity::class.java).count(::isStdlibProjectLibrary))
        assertTrue(refreshedRoots != firstRoots)
        assertTrue(refreshedRoots.any { it.replace('\\', '/').contains(switchedSdk.stdlibPath.toString().replace('\\', '/')) })
    }

    fun testUnusableSdkClearsStdlibLibraryAndDependencies() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        val workspaceSync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val unusableSdkHome = Files.createTempDirectory("cangjie-plugin-broken-sdk").also { sdkHome ->
            Files.createDirectories(sdkHome.resolve("bin"))
        }
        val unusableSdk = CangJiePluginTestCaseBase.registerProjectToolchain(
            project = project,
            parentDisposable = testRootDisposable,
            sdkHome = unusableSdkHome,
            displayName = "Broken Test SDK",
        )

        CjProjectSdkConfig.getInstance(project).setProjectSdkId(unusableSdk.id)

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val snapshot = project.workspaceModel.currentSnapshot
        val stdlibLibraries = snapshot.entities(LibraryEntity::class.java)
            .filter(::isStdlibProjectLibrary)
            .toList()

        assertTrue(stdlibLibraries.isEmpty())

        val moduleLibraryDependencies = snapshot.entities(ModuleEntity::class.java)
            .filter { it.name == "sync-workspace.app" || it.name == "sync-workspace.lib" }
            .flatMap { entity -> entity.dependencies.filterIsInstance<LibraryDependency>() }

        assertTrue(moduleLibraryDependencies.none(::isStdlibDependency))
    }

    fun testDanglingStdlibDependencyDoesNotBreakProjectStructureAndIsRebuilt() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        val workspaceSync = project.service<CjWorkspaceModelSync>()

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        injectDanglingStdlibDependencyOnAppModule()

        val danglingAppModule = project.workspaceModel.currentSnapshot.entities(ModuleEntity::class.java)
            .first { it.name == "sync-workspace.app" }

        runProjectStructureReadAction {
            val sourceModule = requireNotNull(danglingAppModule.toCaSourceModule(project, CaSourceModuleKind.PRODUCTION))
            sourceModule.directRegularDependencies.toList()
        }

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }

        val refreshedAppModule = project.workspaceModel.currentSnapshot.entities(ModuleEntity::class.java)
            .first { it.name == "sync-workspace.app" }
        val stdlibDependencies = refreshedAppModule.dependencies
            .filterIsInstance<LibraryDependency>()
            .filter(::isStdlibDependency)

        assertEquals(1, stdlibDependencies.size)
        assertEquals(currentStdlibLibraryName(), stdlibDependencies.single().library.name)
    }

    fun testProjectSdkConfigPublishesChangeEventsOnlyWhenSdkIdChanges() {
        val sdkConfig = CjProjectSdkConfig.getInstance(project)
        val initialSdkId = requireNotNull(sdkConfig.getProjectSdkId())
        val events = mutableListOf<CjProjectSdkConfigChangedEvent>()

        project.messageBus.connect(testRootDisposable).subscribe(
            CANGJIE_PROJECT_SDK_CONFIG_TOPIC,
            object : CjProjectSdkConfigListener {
                override fun projectSdkChanged(event: CjProjectSdkConfigChangedEvent) {
                    events += event
                }
            },
        )

        val switchedSdk = registerToolchain("event-sdk", "std.cjo")
        events.clear()

        sdkConfig.setProjectSdkId(initialSdkId)
        sdkConfig.setProjectSdkId(initialSdkId)
        sdkConfig.setProjectSdkId(null)

        assertEquals(
            listOf(
                CjProjectSdkConfigChangedEvent(switchedSdk.id, initialSdkId),
                CjProjectSdkConfigChangedEvent(initialSdkId, null),
            ),
            events,
        )
    }

    fun testStdlibRootChangesPublishGlobalModuleStateEventOnlyWhenRootsChange() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        val workspaceSync = project.service<CjWorkspaceModelSync>()
        val events = mutableListOf<KotlinModificationEvent>()
        project.analysisMessageBus.connect(testRootDisposable).subscribe(
            KotlinModificationEvent.TOPIC,
            KotlinModificationEventListener { event -> events += event },
        )

        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }
        // 首次同步：stdlib 库从无到有，根集合变化，必须发布一次全局模块状态事件，
        // 否则先于同步建好的 builtins session 会把空搜索根烤死。
        assertEquals(1, events.count { it is KotlinGlobalModuleStateModificationEvent })
        val firstRoots = currentStdlibRoots()

        events.clear()
        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }
        // 根集合未变：不发布，避免每次项目打开都丢掉全部 session。
        assertTrue(
            events.none { it is KotlinGlobalModuleStateModificationEvent },
            "global module state event must not be published when stdlib roots are unchanged; events=$events",
        )
        assertEquals(firstRoots, currentStdlibRoots())

        val switchedSdk = registerToolchain("event-sdk-roots", "std.cjo", "std/std.core.cjo", "std/std.objectpool.cjo")
        CjProjectSdkConfig.getInstance(project).setProjectSdkId(switchedSdk.id)
        events.clear()
        runBlocking(Dispatchers.Default) {
            workspaceSync.syncProject(cjProject)
        }
        assertEquals(1, events.count { it is KotlinGlobalModuleStateModificationEvent })
        assertNotEquals(firstRoots, currentStdlibRoots())
    }

    fun testRestoredCjoTabDocumentTextIsAvailableForFoldingRecovery() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        runBlocking(Dispatchers.Default) {
            project.service<CjWorkspaceModelSync>().syncProject(cjProject)
        }

        val cjoFile = BuiltinsVirtualFileProvider.getInstance().getBuiltinVirtualFiles(project)
            .firstOrNull { file -> file.name == "std.core.cjo" }
        assertNotNull(cjoFile, "builtins provider must expose `std.core.cjo` after sync")

        // `CodeFoldingNecromancer` 恢复折叠状态时读的是 document 文本（`FileDocumentManager.getDocument`），
        // 与 `openFilesOnStartup` 走的 `PsiManager.findFile` 是两条入口；两条都必须拿到真实反编译文本，
        // 不能是工厂降级出来的空文本或 `CangJieCompiledFileErrors` 的占位。
        val (documentText, psiText) = ReadAction.compute<Pair<String, String>, RuntimeException> {
            // `PsiFile` 在当前平台的类型注解里带 `@Nullable`，即便收窄成非空也传不进 `getDocument` 的
            // `@NotNull VirtualFile` 形参，直接传它自己声明为非空的 `virtualFile`。
            val psiFile = PsiManager.getInstance(project).findFile(requireNotNull(cjoFile))
                ?: error("restored `.cjo` tab must produce a PSI file")
            val document = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance()
                .getDocument(psiFile.virtualFile)
            requireNotNull(document) { "restored `.cjo` tab must produce a document for folding recovery" }
            document.text to psiFile.text.orEmpty()
        }
        for ((label, text) in listOf("document" to documentText, "psi" to psiText)) {
            assertFalse(
                text.startsWith(CangJieCompiledFileErrors.DECOMPILE_FAILURE_PREFIX),
                "$label text must not be the decompile failure placeholder",
            )
            assertTrue(text.contains("package std.core"), "$label text must carry the real package directive")
        }
        // 基类继承 JUnit3 `TestCase`，`assertEquals(msg, expected, actual)` 三参重载会抢在 `kotlin.test` 之前，
        // 显式限定为 `kotlin.test.assertEquals`（expected, actual, message）。
        assertEqualsKt(documentText, psiText, "document and PSI text must come from the same decompiled content")
    }

    fun testOpeningBuiltinsCjoAfterProjectOpenDoesNotThrow() {
        project.registerServiceInstance(CjDependencyService::class.java, TestDependencyService(project))

        val cjProject = createWorkspaceProject()
        runBlocking(Dispatchers.Default) {
            project.service<CjWorkspaceModelSync>().syncProject(cjProject)
        }

        val cjoFile = BuiltinsVirtualFileProvider.getInstance().getBuiltinVirtualFiles(project)
            .firstOrNull { file -> file.name == "std.objectpool.cjo" }
        assertNotNull(cjoFile, "builtins provider must expose `std.objectpool.cjo` after sync")
        // 枚举缓存按“根 + 修改计数”缓存，跨用例时上一个用例已删除的 SDK 目录若漏进结果，
        // 这里会看到无效文件；把 SDK 路径带进消息便于定位。
        val sdkHome = requireNotNull(project.cjSdk).homePath
        assertTrue(requireNotNull(cjoFile).isValid, "enumerated builtins `.cjo` must exist on disk, sdk=$sdkHome, path=${cjoFile.path}")

        // 复现启动恢复 `.cjo` 标签页的入口：平台通过 PsiManager 走 view provider 工厂，
        // 历史上这里会抛 `IllegalStateException: decompiler is not registered`。
        //
        // 整段必须包在读动作里：`PsiManager.findFile` / `PsiFile.getText` 都要求读访问，
        // 反编译 stub 构建期间还会经 `CaIdeProjectStructureState` 回到 `PsiManager.findDirectory`。
        val (text, rereadText) = ReadAction.compute<Pair<String, String>, RuntimeException> {
            val psiFile = requireNotNull(PsiManager.getInstance(project).findFile(requireNotNull(cjoFile))) {
                "restored `.cjo` tab must produce a PSI file"
            }
            assertTrue(
                psiFile is CjDecompiledFile,
                "restored `.cjo` must be a decompiled file, got ${psiFile::class.java.name}",
            )
            // `PsiFile.getText()` 在当前平台签名上可空；空文本由下面的包声明断言兜住。
            psiFile.text.orEmpty() to psiFile.text.orEmpty()
        }
        assertFalse(
            text.startsWith(CangJieCompiledFileErrors.DECOMPILE_FAILURE_PREFIX),
            "builtins `.cjo` must decompile instead of falling back to the failure placeholder",
        )
        assertTrue(text.contains("package std.objectpool"), "decompiled text must carry the real package directive")

        // 第二次读取模拟已打开标签页的折叠恢复：内容来自缓存，不应再次失败。
        assertEquals(text, rereadText)
    }

    private fun createWorkspaceProject(): TestCjProject {
        val workspaceRoot = createLocalDirectory(Files.createTempDirectory("cangjie-sync-workspace"))
        val projectModel = TestCjProject(
            name = "sync-workspace",
            rootDir = workspaceRoot,
            intellijProject = project,
        )

        val appModule = createWorkspaceModule(projectModel, "app")
        val libModule = createWorkspaceModule(projectModel, "lib")
        val workspace = TestCjWorkspace(
            name = projectModel.name,
            rootDir = workspaceRoot,
            project = projectModel,
            modules = listOf(appModule, libModule),
        )

        projectModel.workspaceValue = workspace
        return projectModel
    }

    private fun createWorkspaceModule(projectModel: TestCjProject, moduleName: String): TestCjModule {
        val moduleRootPath = projectModel.rootDir.toNioPath().resolve(moduleName)
        val moduleRoot = createLocalDirectory(moduleRootPath)
        val sourceRoot = createLocalDirectory(moduleRootPath.resolve("src"))
        val module = TestCjModule(
            name = moduleName,
            rootDir = moduleRoot,
            project = projectModel,
            sourceSets = listOf(TestCjSourceSet(name = "main", sourceRoots = listOf(sourceRoot))),
        )
        module.declaredDependencies = listOf(
            CjDependency.Stdlib(
                name = "stdlib",
                versionReq = org.cangnova.cangjie.project.model.VersionRequirement.Exact(CjVersion("0.0.0")),
                sourceModule = module,
            )
        )
        return module
    }

    private fun isStdlibProjectLibrary(library: LibraryEntity): Boolean {
        return library.tableId == LibraryTableId.ProjectLibraryTableId &&
            library.name.startsWith("stdlib:") &&
            library.name.endsWith("@stdlib")
    }

    private fun isStdlibDependency(dependency: LibraryDependency): Boolean {
        return dependency.library.tableId == LibraryTableId.ProjectLibraryTableId &&
            dependency.library.presentableName.startsWith("stdlib:")
    }

    private fun currentStdlibLibrary(): LibraryEntity {
        return project.workspaceModel.currentSnapshot.entities(LibraryEntity::class.java)
            .first(::isStdlibProjectLibrary)
    }

    private fun currentStdlibLibraryName(): String = requireNotNull(project.cjSdk).let { sdk ->
        PackageId(
            name = "stdlib",
            version = CjVersion(sdk.version?.semver?.parsedVersion),
            sourceId = SourceId.Stdlib,
        ).toString()
    }

    private fun currentStdlibRoots(): Set<String> {
        return currentStdlibLibrary().roots.map { it.url.url }.toSet()
    }

    private fun injectStaleStdlibProjectLibrary() {
        val currentLibrary = currentStdlibLibrary()
        val urlManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
        val staleRoot = createLocalDirectory(Files.createTempDirectory("cangjie-sync-stale-stdlib-root"))

        runBlocking(Dispatchers.Default) {
            project.workspaceModel.update("Inject stale stdlib project library") { builder ->
                builder.addEntity(
                    LibraryEntity(
                        name = "stdlib:9.9.9@stdlib",
                        tableId = LibraryTableId.ProjectLibraryTableId,
                        roots = listOf(LibraryRoot(urlManager.getOrCreateFromUrl(staleRoot.url), LibraryRootTypeId.COMPILED)),
                        entitySource = currentLibrary.entitySource,
                    )
                )
            }
        }
    }

    private fun injectDanglingStdlibDependencyOnAppModule() {
        val danglingDependency = LibraryDependency(
            library = LibraryId("stdlib:9.9.9@stdlib", LibraryTableId.ProjectLibraryTableId),
            exported = false,
            scope = DependencyScope.COMPILE,
        )

        runBlocking(Dispatchers.Default) {
            project.workspaceModel.update("Inject dangling stdlib dependency") { builder ->
                val appModule = builder.entities(ModuleEntity::class.java)
                    .first { it.name == "sync-workspace.app" }
                val contentRoots = appModule.contentRoots.map { contentRoot ->
                    val sourceRoots = contentRoot.sourceRoots.map { sourceRoot ->
                        SourceRootEntity(
                            url = sourceRoot.url,
                            rootTypeId = sourceRoot.rootTypeId,
                            entitySource = sourceRoot.entitySource,
                        )
                    }

                    ContentRootEntity(
                        url = contentRoot.url,
                        excludedPatterns = contentRoot.excludedPatterns,
                        entitySource = contentRoot.entitySource,
                    ) {
                        this.sourceRoots = sourceRoots.toMutableList()
                    }
                }
                val entitySource = appModule.entitySource

                builder.removeEntity(appModule)
                builder.addEntity(
                    ModuleEntity(
                        name = "sync-workspace.app",
                        dependencies = listOf(ModuleSourceDependency, InheritedSdkDependency, danglingDependency),
                        entitySource = entitySource,
                    ) {
                        this.contentRoots = contentRoots.toMutableList()
                    }
                )
            }
        }

        // 本测试类 runTestInDispatchThread=false，写动作必须切到 EDT
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeAndWait {
            runWriteAction {
                project.publishGlobalSourceModuleStateModificationEvent()
            }
        }
    }

    private fun registerToolchain(displayName: String, vararg relativeStdlibPaths: String): CjSdk {
        val sdkHome = CangJiePluginTestCaseBase.createSlimToolchainHome(*relativeStdlibPaths)
        return CangJiePluginTestCaseBase.registerProjectToolchain(
            project = project,
            parentDisposable = testRootDisposable,
            sdkHome = sdkHome,
            displayName = displayName,
        )
    }

    private class TestDependencyService(
        private val project: Project,
    ) : CjDependencyService {
        override suspend fun resolveGraph(root: CjPackage): Result<ResolvedGraph> {
            val rootModule = root as? CjPackage.LocalModule
                ?: error("Expected local module root, but got ${root::class.simpleName}")
            return Result.success(buildResolvedGraph(rootModule))
        }

        override suspend fun resolveSingle(
            dependency: CjDependency,
            enabledFeatures: Set<String>,
        ): Result<CjPackage> {
            return when (dependency) {
                is CjDependency.Stdlib -> resolveStdlibPackage(dependency)?.let(Result.Companion::success)
                    ?: Result.success(
                        CjPackage.Failed(
                            id = PackageId(dependency.name, CjVersion.ZERO, SourceId.Stdlib),
                            errorMessage = "No SDK configured for project",
                        )
                    )

                else -> Result.failure(IllegalStateException("Unsupported dependency in stdlib sync test: ${dependency::class.simpleName}"))
            }
        }

        override fun clearCache() = Unit

        private fun buildResolvedGraph(rootModule: CjPackage.LocalModule): ResolvedGraph {
            val packages = linkedMapOf<PackageId, CjPackage>(rootModule.id to rootModule)
            val dependencies = mutableListOf<ResolvedDependency>()

            rootModule.dependencies.filterIsInstance<CjDependency.Stdlib>().forEach { dependency ->
                val resolvedStdlib = resolveStdlibPackage(dependency) ?: return@forEach
                packages[resolvedStdlib.id] = resolvedStdlib
                dependencies += ResolvedDependency(
                    declaration = dependency,
                    resolvedTo = resolvedStdlib.id,
                    enabledFeatures = emptySet(),
                    scope = dependency.scope,
                )
            }

            return ResolvedGraph(
                packages = packages,
                dependencies = mapOf(rootModule.id to dependencies),
                root = rootModule.id,
                enabledFeatures = emptyMap(),
            )
        }

        private fun resolveStdlibPackage(dependency: CjDependency.Stdlib): CjPackage.Stdlib? {
            val sdk = project.cjSdk ?: return null
            return CjPackage.Stdlib(
                id = PackageId(
                    name = dependency.name,
                    version = CjVersion(sdk.version?.semver?.parsedVersion),
                    sourceId = SourceId.Stdlib,
                ),
                path = sdk.stdlibPath,
            )
        }
    }

    private class TestCjProject(
        override val name: String,
        override val rootDir: VirtualFile,
        override val intellijProject: Project,
    ) : CjProject {
        lateinit var workspaceValue: CjWorkspace

        override val isWorkspace: Boolean = true
        override val module: CjModule? = null
        override val workspace: CjWorkspace
            get() = workspaceValue
        override val isValid: Boolean = true

        override fun refresh(onComplete: (() -> Unit)?) {
            onComplete?.invoke()
        }

        override fun findModule(name: String): CjModule? = workspace.modules.firstOrNull { it.name == name }
    }

    private class TestCjWorkspace(
        override val name: String,
        override val rootDir: VirtualFile,
        override val project: CjProject,
        override val modules: List<CjModule>,
    ) : CjWorkspace {
        override val configFile: VirtualFile? = null
        override val sourceSets: List<CjSourceSet> = emptyList()

        override fun findModule(name: String): CjModule? = modules.firstOrNull { it.name == name }
    }

    private class TestCjModule(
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
            override val name: String = this@TestCjModule.name
            override val group: String? = null
            override val version: CjVersion = CjVersion("0.0.1")
            override val description: String? = null
            override val authors: List<String> = emptyList()
            override val license: String? = null
            override val repositoryUrl: String? = null
            override val dependencies: List<CjDependency>
                get() = declaredDependencies
            override val localPath: java.nio.file.Path = rootDir.toNioPath()
            override val outputType: org.cangnova.cangjie.project.model.CjOutputType? = null
        }
    }

    private class TestCjSourceSet(
        override val name: String,
        override val sourceRoots: List<VirtualFile>,
    ) : CjSourceSet {
        override val resourceRoots: List<VirtualFile> = emptyList()
        override val outputDirectory: List<VirtualFile> = emptyList()
        override val isTest: Boolean = false
    }
}
