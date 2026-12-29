@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider

import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.PsiFileFactory
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProviderFactory
import org.cangnova.cangjie.analysis.api.platform.modification.CaModificationTracker
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaDanglingFileModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaDanglingFileResolutionMode
import org.cangnova.cangjie.analysis.api.projectStructure.CaNotUnderContentRootModule
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 这里必须跑在 `product/idea-plugin`，保证测试沙箱加载真实 `plugin.xml`，
 * 从而覆盖 IDE Analysis API project-structure 服务的实际装配链路。
 */
class CaIdeDanglingFileProjectStructureTest : CangJieLightCodeInsightFixtureTestCase() {
    /** 发现外部文件更新模块枚举，但不改变已存在源码模块的导入清单输入。 */
    fun testOutsideFileDiscoveryPreservesSourceModuleInput() {
        val source = addSourceFile()
        val sourceModule = CangJieProjectStructureProvider.getModule(project, source, useSiteModule = null)
        val outside = PsiFileFactory.getInstance(project).createFileFromText(
            "outside-discovery.cj", source.viewProvider.fileType, "package sample.outside\nclass Outside", 0L, true, false,
        ) as CjFile
        assertTrue(outside.isPhysical)
        val tracker = requireNotNull(CaModificationTracker.getInstance(project))
        val input = tracker.getModuleModificationCount(sourceModule)

        val outsideModule = CangJieProjectStructureProvider.getModule(project, outside, useSiteModule = null)
        assertIs<CaNotUnderContentRootModule>(outsideModule)
        assertEquals(input, tracker.getModuleModificationCount(sourceModule))
        val modules = org.cangnova.cangjie.analysis.api.platform.projectStructure.CaModuleProvider
            .getInstance(project).allModules
        assertTrue(outsideModule in modules, "新发现的外部模块必须进入当前模块图。")
    }

    /** 副本已进入项目模块图时，原模块的包声明枚举仍必须只返回真实源码 PSI。 */
    fun testSourceDeclarationProviderExcludesRegisteredCopy() {
        val sourceFile = addSourceFile()
        val sourceModule = CangJieProjectStructureProvider.getModule(project, sourceFile, useSiteModule = null)
        val copy = sourceFile.copy() as CjFile
        val copyModule = CangJieProjectStructureProvider.getModule(project, copy, useSiteModule = null)
        assertIs<CaDanglingFileModule>(copyModule)
        val scope = GlobalSearchScope.allScope(project)
        assertTrue(copy.virtualFile == null || scope.contains(copy.virtualFile!!), "查询范围须允许副本路径。")

        val provider = CangJieDeclarationProviderFactory.getInstance(project)
            .createDeclarationProvider(scope, sourceModule)
        val files = provider.getPackageFiles(sourceFile.packageFqName)
        assertTrue(files.any { it === sourceFile }, "原模块声明枚举必须保留真实源码。")
        assertTrue(files.none { it === copy }, "游离副本不得成为原模块的源码声明输入。")
    }

    fun testNonPhysicalCopyUsesIgnoreSelfResolutionMode() {
        val sourceFile = addSourceFile()
        val sourceModule = CangJieProjectStructureProvider.getModule(project, sourceFile, useSiteModule = null)
        val fakeFile = CjPsiFactory.contextual(sourceFile, markGenerated = true).createFile("copy.cj", sourceFile.text).apply {
            originalFile = sourceFile
        }

        assertTrue(!fakeFile.isPhysical, "dangling copy 必须是非物理 PSI。")
        assertTrue(!fakeFile.viewProvider.isEventSystemEnabled, "dangling copy 必须关闭事件系统。")

        val module = CangJieProjectStructureProvider.getModule(project, fakeFile, useSiteModule = null)
        val danglingModule = assertIs<CaDanglingFileModule>(module)
        assertEquals(CaDanglingFileResolutionMode.IGNORE_SELF, danglingModule.resolutionMode)
        assertEquals(sourceModule, danglingModule.contextModule)
    }

    fun testContextualInMemoryFileUsesElementContextModule() {
        val sourceFile = addSourceFile()
        val contextElement = sourceFile.declarations.single()
        val sourceModule = CangJieProjectStructureProvider.getModule(project, contextElement, useSiteModule = null)
        val fakeFile = CjPsiFactory.contextual(contextElement, markGenerated = true).createFile(
            "contextual.cj",
            """
            package sample.project

            func useHost(): Host {
                return Host()
            }
            """.trimIndent(),
        )

        assertTrue(!fakeFile.isPhysical, "contextual file 必须是非物理 PSI。")

        val module = CangJieProjectStructureProvider.getModule(project, fakeFile, useSiteModule = null)
        val danglingModule = assertIs<CaDanglingFileModule>(module)
        assertEquals(CaDanglingFileResolutionMode.PREFER_SELF, danglingModule.resolutionMode)
        assertEquals(sourceModule, danglingModule.contextModule)
    }

    private fun addSourceFile(): CjFile {
        return configureCangJieByText(
            """
            package sample.project

            class Host
            """.trimIndent(),
        ) as CjFile
    }
}
