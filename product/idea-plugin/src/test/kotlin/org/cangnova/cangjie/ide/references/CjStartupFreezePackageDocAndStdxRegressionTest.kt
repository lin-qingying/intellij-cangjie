@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
)

package org.cangnova.cangjie.ide.references

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.util.ui.UIUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.platform.analysisMessageBus
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEventListener
import org.cangnova.cangjie.analysis.api.platform.packages.CangJiePackageProviderFactory
import org.cangnova.cangjie.documentation.api.DeclarationsSection
import org.cangnova.cangjie.documentation.api.DocumentationLinkKind
import org.cangnova.cangjie.documentation.api.SubpackagesSection
import org.cangnova.cangjie.documentation.resolve.DefaultDocumentationService
import org.cangnova.cangjie.documentation.resolve.DocumentationMode
import org.cangnova.cangjie.documentation.resolve.DocumentationResolution
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider.CaIdeProjectStructureState
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CangJiePsiFacade
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 回归锁：
 * 1. `CangJiePsiFacade.findPackage` / `isValid` 与 `CaIdePackageProviderFactory` 复用项目级共享缓存，
 *    且包快速文档为声明列表与子包列表产出结构化 [DocumentationLinkKind]（不触发逐项 `CjBlockCodeFragment` 解析）；
 * 2. 退出 dumb mode 必须发布 [KotlinGlobalModuleStateModificationEvent]，确保 `CaLibrarySourceModule`（如 `stdx`）
 *    在冷启动预索引窗口产生的残缺会话能被彻底失效并恢复解析。
 */
class CjStartupFreezePackageDocAndStdxRegressionTest : AbstractCangJieAnalysisStructureTest() {

    fun testPackageProviderCachingAndStructuredPackageDocLinks() {
        val appModule = createModuleInTmpDir("package-doc-caching-app") {
            listOf(
                FileWithText(
                    "demo/pkg/model.cj",
                    """
                    package demo.pkg

                    public class Widget {}
                    public func makeWidget(): Widget { Widget() }
                    """.trimIndent(),
                ),
                FileWithText(
                    "demo/pkg/sub/helper.cj",
                    """
                    package demo.pkg.sub

                    public class Helper {}
                    """.trimIndent(),
                ),
                FileWithText(
                    "app/main.cj",
                    """
                    package app

                    import demo.pkg.*

                    main() {}
                    """.trimIndent(),
                ),
            )
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val sourceRoot = assertNotNull(ModuleRootManager.getInstance(appModule).sourceRoots.firstOrNull())
        val mainVf = assertNotNull(sourceRoot.findFileByRelativePath("app/main.cj"))
        val mainFile = assertNotNull(PsiManager.getInstance(project).findFile(mainVf) as? CjFile)

        val scope = GlobalSearchScope.allScope(project)
        val packageProviderFactory = CangJiePackageProviderFactory.getInstance(project)
        val provider1 = packageProviderFactory.createPackageProvider(scope)
        val provider2 = packageProviderFactory.createPackageProvider(scope)
        assertSame(provider1, provider2, "无结构/内容修改时同 scope 应复用缓存的 CangJiePackageProvider")
        assertTrue(provider1.doesPackageExist(FqName("demo.pkg")))
        assertTrue(provider1.doesPackageExist(FqName("demo.pkg.sub")))

        val psiPackage = CangJiePsiFacade.getInstance(project).findPackage("demo.pkg")
        assertNotNull(psiPackage)
        repeat(10) {
            assertTrue(psiPackage.isValid, "重复调用 PlatformPackage.isValid() 应保持有效且命中轻量包存在判定")
        }

        val resolution = allowAnalysisOnEdt {
            analyze(mainFile) {
                with(this) {
                    DefaultDocumentationService.resolvePackageWithSession(psiPackage, DocumentationMode.FULL)
                }
            }
        }
        val resolved = resolution as? DocumentationResolution.Resolved
        assertNotNull(resolved, "包快速文档应成功解析，实际返回: $resolution")
        val body = resolved.content.body
        assertNotNull(body)

        val declSection = body.sections.filterIsInstance<DeclarationsSection>().singleOrNull()
        assertNotNull(declSection)
        assertTrue(declSection.entries.isNotEmpty())
        assertTrue(
            declSection.entries.all { it.link?.kind == DocumentationLinkKind.PACKAGE_DECLARATION },
            "包声明清单链接必须标记为 PACKAGE_DECLARATION",
        )

        val subpkgSection = body.sections.filterIsInstance<SubpackagesSection>().singleOrNull()
        assertNotNull(subpkgSection)
        assertEquals(listOf("sub"), subpkgSection.entries.map { it.label })
        assertTrue(
            subpkgSection.entries.all { it.link?.kind == DocumentationLinkKind.PACKAGE },
            "子包清单链接必须标记为 PACKAGE",
        )
    }

    fun testExitDumbModePublishesGlobalModuleModificationEventAndRecoversSourceLibrary() {
        val libRoot = Files.createTempDirectory("cangjie-stdx-exit-dumb-mode-test")
        try {
            val stdxFile = libRoot.resolve("src/stdx/crypto/digest.cj")
            stdxFile.parent.createDirectories()
            stdxFile.writeText(
                """
                package stdx.crypto

                public class Sha256 {}
                """.trimIndent(),
            )
            val libVDir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(libRoot.resolve("src"))
            assertNotNull(libVDir)

            val appModule = createModuleInTmpDir("stdx-exit-dumb-mode-app") {
                listOf(
                    FileWithText(
                        "app/main.cj",
                        """
                        package app

                        import stdx.crypto.Sha256

                        func useHash(h: Sha256): Unit {}
                        """.trimIndent(),
                    ),
                )
            }
            val libraryTable = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
            val library = ApplicationManager.getApplication().runWriteAction<com.intellij.openapi.roots.libraries.Library> {
                val created = libraryTable.createLibrary("stdx-1.1.0")
                created.modifiableModel.apply {
                    addRoot(libVDir, OrderRootType.SOURCES)
                    commit()
                }
                created
            }
            ModuleRootModificationUtil.addDependency(appModule, library)
            IndexingTestUtil.waitUntilIndexesAreReady(project)

            // 确保 CaIdeProjectStructureState 已初始化并订阅了 DumbService.DUMB_MODE
            val state = project.getService(CaIdeProjectStructureState::class.java)
            assertNotNull(state.snapshot)

            val receivedEvents = CopyOnWriteArrayList<KotlinModificationEvent>()
            val connection = project.analysisMessageBus.connect(testRootDisposable)
            connection.subscribe(
                KotlinModificationEvent.TOPIC,
                KotlinModificationEventListener { event -> receivedEvents.add(event) },
            )

            // 模拟索引完成退出 dumb mode：必须发布 KotlinGlobalModuleStateModificationEvent（覆盖 CaLibrarySourceModule）
            project.messageBus.syncPublisher(DumbService.DUMB_MODE).exitDumbMode()
            UIUtil.dispatchAllInvocationEvents()

            assertTrue(
                receivedEvents.any { it === KotlinGlobalModuleStateModificationEvent },
                "exitDumbMode 必须发布 KotlinGlobalModuleStateModificationEvent 以失效 CaLibrarySourceModule 缓存，实际收到: $receivedEvents",
            )

            // 进一步验证退出 dumb mode 失效后，来自纯源码库 stdx 的类型仍可完整解析
            val sourceRoot = assertNotNull(ModuleRootManager.getInstance(appModule).sourceRoots.firstOrNull())
            val mainVf = assertNotNull(sourceRoot.findFileByRelativePath("app/main.cj"))
            val mainFile = assertNotNull(PsiManager.getInstance(project).findFile(mainVf) as? CjFile)
            val resolvedSha256 = allowAnalysisOnEdt {
                analyze(mainFile) {
                    getClassLikeSymbol(org.cangnova.cangjie.name.ClassId.topLevel(FqName("stdx.crypto.Sha256")))
                }
            }
            assertNotNull(resolvedSha256, "exitDumbMode 全局模块失效后应能正常解析纯源码库 stdx.crypto.Sha256")
        } finally {
            libRoot.toFile().deleteRecursively()
        }
    }
}
