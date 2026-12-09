package org.cangnova.cangjie.test

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.lang.CangJieFileType
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 真实 stdlib `.cjo` 上的 Quick Doc / 高亮回归。
 *
 * 覆盖三类用户可见症状：
 * 1. `Array<Byte>` 这类泛型 typ/构造器 Quick Doc 为空（隐式 `Any` 上界渲染失败）；
 * 2. `copyTo` / `size` 这类 extend 成员 Quick Doc 为空（库声明 symbol recovery 失败）；
 * 3. `.cjo` 反编译视图全部失去高亮/文档（FileType 仍是 binary）。
 */
class CangJieStdlibQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    private lateinit var libraryName: String

    override fun setUp() {
        super.setUp()
        libraryName = "stdlib-quickdoc-${getTestName(true)}"
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
        val module = requireNotNull(ModuleManager.getInstance(project).modules.firstOrNull())
        val root = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sdk.stdlibPath))
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, root)
    }

    override fun tearDown() {
        try {
            ModuleManager.getInstance(project).modules.firstOrNull()?.let { module ->
                CangJieConfigLibraryUtil.removeLibrary(module, libraryName)
            }
        } finally {
            super.tearDown()
        }
    }

    fun testArrayTypeQuickDoc() {
        val html = configureAndRender(
            """
            func f(): Arr<caret>ay<Byte> {
                let a = Array<Byte>(4, repeat: 0)
                return a
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "Array")
    }

    fun testArrayConstructorQuickDoc() {
        val html = configureAndRender(
            """
            func f(): Array<Byte> {
                let a = Arr<caret>ay<Byte>(4, repeat: 0)
                return a
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "init")
    }

    fun testArrayExtendFunctionQuickDoc() {
        val html = configureAndRender(
            """
            func f(salt1: Array<Byte>, salt2: Array<Byte>): Array<Byte> {
                let salt = Array<Byte>(salt1.size + salt2.size, repeat: 0)
                salt1.cop<caret>yTo(salt, 0, 0, salt1.size)
                return salt
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "copyTo")
    }

    fun testArrayExtendPropertyQuickDoc() {
        val html = configureAndRender(
            """
            func f(salt1: Array<Byte>): Int64 {
                return salt1.si<caret>ze
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "size")
    }

    fun testDecompiledViewKeepsHighlighting() {
        myFixture.openFileInEditor(stdlibCjo())
        val file = myFixture.file
        assertEquals(CangJieFileType.INSTANCE, file.fileType)
        assertTrue(file is CjFile && file.isCompiled)

        val highlights = myFixture.doHighlighting()
        assertTrue(highlights.isNotEmpty(), "反编译视图不应丢失高亮")
    }

    fun testDecompiledDeclarationQuickDoc() {
        myFixture.openFileInEditor(stdlibCjo())
        val declaration = PsiTreeUtil.findChildrenOfType(myFixture.file, CjNamedFunction::class.java)
            .firstOrNull { it.name == "copyTo" }
        assertNotNull(declaration, "std.core.cjo 应包含 copyTo 声明")

        val offset = assertNotNull(declaration.nameIdentifier).textRange.startOffset
        val html = allowAnalysisOnEdt {
            val target = IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, myFixture.file, offset)
                .firstOrNull()
                ?: return@allowAnalysisOnEdt null
            computeDocumentationBlocking(target.createPointer())?.html
        }

        assertNotNull(html)
        assertContains(html!!, "copyTo")
    }

    private fun configureAndRender(text: String): String? {
        configureCangJieByText(text)
        return allowAnalysisOnEdt {
            val target = IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
                .firstOrNull()
                ?: return@allowAnalysisOnEdt null
            computeDocumentationBlocking(target.createPointer())?.html
        }
    }

    private fun stdlibCjo() = requireNotNull(
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
            requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk()).stdlibPath
                .resolve("std")
                .resolve("std.core.cjo"),
        ),
    ) { "找不到 std.core.cjo" }
}
