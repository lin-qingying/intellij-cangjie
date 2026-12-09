@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.documentation.resolve.DefaultDocumentationService
import org.cangnova.cangjie.documentation.resolve.DocumentationMode
import org.cangnova.cangjie.documentation.resolve.DocumentationRequest
import org.cangnova.cangjie.documentation.resolve.DocumentationResolution
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNameReferenceExpression
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import com.intellij.psi.util.PsiTreeUtil
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 用真实二进制标准库验证跨文件 extend 成员的 Quick Doc 恢复。 */
class CangJieBinaryExtensionQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    private var stdlibLibraryName: String? = null

    override fun getProjectDescriptor(): LightProjectDescriptor = TEST_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        val libraryName = "stdlib-${getTestName(true)}"
        stdlibLibraryName = libraryName

        val module = requireNotNull(ModuleManager.getInstance(project).modules.firstOrNull())
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
        val stdlibRoot = requireNotNull(
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sdk.stdlibPath),
        )
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, stdlibRoot)
    }

    override fun tearDown() {
        try {
            val libraryName = stdlibLibraryName
            if (libraryName != null) {
                ModuleManager.getInstance(project).modules.firstOrNull()?.let { module ->
                    CangJieConfigLibraryUtil.removeLibrary(module, libraryName)
                }
            }
        } finally {
            super.tearDown()
        }
    }

    fun testBinaryExtendMemberReferenceHasQuickDocumentation() {
        val useSiteFile = configureCangJieByText(
            """
                package sample.consumer

                import std.binary.*

                public func readLittleEndian(bytes: Array<UInt8>): UInt64 {
                    return UInt64.readLittleEndian(bytes)
                }
            """.trimIndent(),
        ) as CjFile
        val reference = PsiTreeUtil.findChildrenOfType(useSiteFile, CjNameReferenceExpression::class.java)
            .single { element -> element.referencedName == "readLittleEndian" }

        val resolution = allowAnalysisOnEdt {
            analyze(useSiteFile) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = reference,
                            origin = reference,
                            useSiteFile = useSiteFile,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
        assertTrue("readLittleEndian" in content.definition)
        val target = CangJieDocumentationTarget(reference, reference)
        val html = allowAnalysisOnEdt {
            computeDocumentationBlocking(target.createPointer())?.html
        }
        assertNotNull(html)
        assertTrue("readLittleEndian" in html)
    }

    private companion object {
        val TEST_PROJECT_DESCRIPTOR = CangJieStdlibLightProjectDescriptor(
            "std.cjo",
            "std/std.core.cjo",
            "std/std.ast.cjo",
            "std/std.collection.cjo",
            "std/std.objectpool.cjo",
            "std/std.binary.cjo",
        )
    }
}
