@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerProtocol
import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.lang.LanguageDocumentation
import com.intellij.lang.documentation.DocumentationProvider
import com.intellij.lang.documentation.DocumentationProviderEx
import com.intellij.lang.documentation.ExternalDocumentationProvider
import com.intellij.model.Pointer
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.progress.blockingContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.DocumentationData
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.platform.backend.documentation.ResolvedTarget
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import org.cangnova.cangjie.idea.references.CDocReference
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocName
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.references.CangJiePsiReferenceProviderContributor
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.nio.file.Files

/** 直接执行产品链接处理器，锁住其它语言目标的现代 provider 和 legacy 文档分发合同。 */
class CangJieDocumentationLinkDispatchTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testForeignLinkUsesItsModernDocumentationTarget() {
        val foreign = myFixture.addFileToProject("foreign/modern.txt", "modern foreign target")
        val modern = object : DocumentationTarget {
            override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)
            override fun computePresentation(): TargetPresentation = TargetPresentation.builder("modern foreign target").presentation()
            override fun computeDocumentation(): DocumentationResult = DocumentationResult.documentation("modern documentation")
        }
        var calls = 0
        PsiDocumentationTargetProvider.EP_NAME.point.registerExtension(object : PsiDocumentationTargetProvider {
            override fun documentationTarget(element: PsiElement, originalElement: PsiElement?): DocumentationTarget? {
                if (element !== foreign) return null
                assertSame(foreign, originalElement)
                calls++
                return modern
            }
        }, LoadingOrder.FIRST, testRootDisposable)
        val origin = sourceWithForeignLink(foreign)
        val result = assertIs<ResolvedTarget>(CangJieDocumentationLinkHandler().resolveLink(
            CangJieDocumentationTarget(origin, origin), DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL + "ForeignTarget",
        ))
        assertSame(modern, result.target)
        assertSame(modern, assertNotNull(result.target.createPointer().dereference()))
        assertEquals("modern documentation", assertIs<DocumentationData>(result.target.computeDocumentation()).html)
        assertEquals(1, calls)
    }

    fun testForeignLinkKeepsLegacyDocumentationAndPointer() {
        val foreignFile = myFixture.addFileToProject("foreign/legacy.txt", "legacy foreign target")
        val foreign = assertNotNull(foreignFile.firstChild)
        var calls = 0
        val legacy = object : DocumentationProvider {
            override fun generateDoc(element: PsiElement, originalElement: PsiElement?): String? {
                if (element !== foreign) return null
                assertSame(foreign, originalElement)
                calls++
                return "legacy documentation marker"
            }
        }
        LanguageDocumentation.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, legacy)
        try {
            val origin = sourceWithForeignLink(foreign)
            val result = assertIs<ResolvedTarget>(CangJieDocumentationLinkHandler().resolveLink(
                CangJieDocumentationTarget(origin, origin), DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL + "ForeignTarget",
            ))
            val restored = assertNotNull(result.target.createPointer().dereference())
            val documentation = runBlocking {
                blockingContext { assertIs<DocumentationData>(restored.computeDocumentation()) }
            }
            assertTrue(documentation.html.contains("legacy documentation marker"), documentation.html)
            assertEquals(1, calls)
            assertEquals("legacy foreign target", foreign.text)
        } finally {
            LanguageDocumentation.INSTANCE.removeExplicitExtension(PlainTextLanguage.INSTANCE, legacy)
        }
    }

    fun testForeignLegacyLinkRetainsImagesAndDefinitionDetails() {
        val foreign = assertNotNull(myFixture.addFileToProject("foreign/images.txt", "image target").firstChild)
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
        val provider = object : DocumentationProviderEx() {
            override fun getDocumentationParts(element: PsiElement, originalElement: PsiElement?): DocumentationProvider.DocumentationParts? =
                if (element === foreign) DocumentationProvider.DocumentationParts("<img src='legacy-image'>legacy image", "legacy details") else null

            override fun getLocalImageForElement(element: PsiElement, imageSpec: String): java.awt.Image? =
                if (element === foreign && imageSpec == "legacy-image") image else null
        }
        LanguageDocumentation.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, provider)
        try {
            val result = resolvedForeignLink(foreign)
            val data = assertIs<DocumentationData>(kotlin.test.assertNotNull(result.createPointer().dereference()).computeDocumentation())
            assertEquals("legacy details", data.content.definitionDetails)
            assertSame(image, assertNotNull(data.content.imageResolver).resolveImage("legacy-image"))
        } finally {
            LanguageDocumentation.INSTANCE.removeExplicitExtension(PlainTextLanguage.INSTANCE, provider)
        }
    }

    fun testForeignLegacyExternalDocumentationUsesPlatformAsyncPipeline() {
        val foreign = assertNotNull(myFixture.addFileToProject("foreign/external.txt", "external target").firstChild)
        val url = "https://example.invalid/cangjie-legacy-documentation"
        var fetchedUrls: List<String>? = null
        val provider = object : DocumentationProviderEx(), ExternalDocumentationProvider {
            override fun getUrlFor(element: PsiElement, originalElement: PsiElement?): List<String>? =
                if (element === foreign) listOf(url) else null

            override fun fetchExternalDocumentation(project: Project, element: PsiElement, docUrls: List<String>, onHover: Boolean): String {
                assertSame(foreign, element)
                fetchedUrls = docUrls
                return "external documentation marker"
            }

            override fun hasDocumentationFor(element: PsiElement, originalElement: PsiElement?): Boolean = element === foreign
            override fun canPromptToConfigureDocumentation(element: PsiElement): Boolean = false
            override fun promptToConfigureDocumentation(element: PsiElement) { error("已有外部文档无需配置") }
        }
        LanguageDocumentation.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, provider)
        try {
            val pointer = resolvedForeignLink(foreign).createPointer()
            val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { computeDocumentationBlocking(pointer) })
            val data = assertNotNull(PlatformTestUtil.waitForFuture(future, TimeUnit.SECONDS.toMillis(30)))
            assertTrue(data.html.contains("external documentation marker"))
            assertEquals(listOf(url), fetchedUrls)
        } finally {
            LanguageDocumentation.INSTANCE.removeExplicitExtension(PlainTextLanguage.INSTANCE, provider)
        }
    }

    fun testForeignFileLinkRetainsPhysicalFileInformation() {
        val path = Files.createTempFile("cangjie-legacy-file-info", ".txt")
        try {
            Files.writeString(path, "physical file documentation")
            val file = kotlin.test.assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
            val foreign = kotlin.test.assertNotNull(PsiManager.getInstance(project).findFile(file))
            val target = kotlin.test.assertNotNull(resolvedForeignLink(foreign).createPointer().dereference())
            val data = assertIs<DocumentationData>(target.computeDocumentation())
            assertTrue(data.html.contains(file.presentableUrl))
            for (key in listOf("size", "creation.datetime", "modification.datetime", "type")) {
                assertTrue(data.html.contains(CodeInsightBundle.message("documentation.file.$key.label")))
            }
            assertTrue(data.html.contains(project.name))
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun resolvedForeignLink(foreign: PsiElement): DocumentationTarget {
        val origin = sourceWithForeignLink(foreign)
        return assertIs<ResolvedTarget>(CangJieDocumentationLinkHandler().resolveLink(
            CangJieDocumentationTarget(origin, origin), DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL + "ForeignTarget",
        )).target
    }

    /** 使用正式项目引用扩展点发布真实 foreign PSI；处理器仍通过实际 CDoc fragment 解析链接。 */
    private fun sourceWithForeignLink(foreign: PsiElement): CjNamedFunction {
        // Light fixture复用项目和生产绑定缓存，扩展读取本轮目标，不能捕获上一测试已删除的PSI。
        project.putUserData(FOREIGN_TARGET, foreign)
        Disposer.register(testRootDisposable) { project.putUserData(FOREIGN_TARGET, null) }
        project.extensionArea.getExtensionPoint<CangJiePsiReferenceProviderContributor<CDocName>>(
            "org.cangnova.cangjie.psiReferenceProvider",
        ).registerExtension(object : CangJiePsiReferenceProviderContributor<CDocName> {
            override val elementClass: Class<out CDocName> = CDocName::class.java
            override val referenceProvider = CangJiePsiReferenceProviderContributor.ReferenceProvider<CDocName> { name ->
                if (name.getNameText() != "ForeignTarget") emptyList() else listOf(object : CDocReference(name) {
                    override fun resolveTargetElements(): Collection<PsiElement> =
                        listOfNotNull(element.project.getUserData(FOREIGN_TARGET))
                })
            }
        }, LoadingOrder.FIRST, testRootDisposable)
        val file = configureCangJieByText("package documentation.dispatch\nfunc owner(): Int64 { return 1 }") as CjFile
        return file.declarations.filterIsInstance<CjNamedFunction>().single()
    }

    private companion object {
        val FOREIGN_TARGET: Key<PsiElement> = Key.create("CangJieDocumentationLinkDispatchTest.foreignTarget")
    }
}
