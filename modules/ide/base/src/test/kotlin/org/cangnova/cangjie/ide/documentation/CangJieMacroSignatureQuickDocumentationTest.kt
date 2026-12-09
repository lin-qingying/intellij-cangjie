@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.analysis.api.CaAllowAnalysisOnEdt::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.symbols.CaMacroSymbol
import org.cangnova.cangjie.analysis.api.types.CaUsualClassType
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import kotlin.test.assertContains
import kotlin.test.assertEquals as checkEquals
import kotlin.test.assertFalse as checkFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull as checkNotNull
import kotlin.test.assertSame as checkSame

/** HINT 与 FULL 各自冷启动，首次请求来自平台光标 target，使用实际 SDK 的 std.ast.Tokens。 */
class CangJieMacroSignatureQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE
    private lateinit var libraryName: String

    override fun setUp() {
        super.setUp()
        libraryName = "macro-signature-doc-${getTestName(true)}"
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
        val module = ModuleManager.getInstance(project).modules.single()
        val root = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sdk.stdlibPath))
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, root)
    }

    override fun tearDown() {
        try {
            ModuleManager.getInstance(project).modules.singleOrNull()?.let { module ->
                CangJieConfigLibraryUtil.removeLibrary(module, libraryName)
            }
        } finally {
            super.tearDown()
        }
    }

    fun testColdSingleParameterHint() = assertColdDocumentation(full = false, attributed = false, defaultReturn = false)
    fun testColdSingleParameterFull() = assertColdDocumentation(full = true, attributed = false, defaultReturn = false)
    fun testColdAttributedHint() = assertColdDocumentation(full = false, attributed = true, defaultReturn = false)
    fun testColdAttributedFull() = assertColdDocumentation(full = true, attributed = true, defaultReturn = false)
    fun testColdDefaultReturnHint() = assertColdDocumentation(full = false, attributed = false, defaultReturn = true)
    fun testColdDefaultReturnFull() = assertColdDocumentation(full = true, attributed = false, defaultReturn = true)

    private fun assertColdDocumentation(full: Boolean, attributed: Boolean, defaultReturn: Boolean) {
        val parameters = if (attributed) "attributes: Tokens, input: Tokens" else "input: Tokens"
        val returnAnnotation = if (defaultReturn) "" else ": Tokens"
        configureCangJieByText("""
            macro package sample.macros.quickdoc
            import std.ast.*
            /** Macro signature documentation. */
            public macro Ident<caret>ity($parameters)$returnAnnotation {
                return input
            }
        """.trimIndent())
        allowAnalysisOnEdt {
            val targets = IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
            checkEquals(1, targets.size)
            val target = assertIs<CangJieDocumentationTarget>(targets.single())
            // 首次有语义查询的动作必须是文档请求；FULL 不先调用 HINT、参数类型或 diagnostics。
            val html = checkNotNull(if (full) computeDocumentationBlocking(target.createPointer())?.html else target.computeDocumentationHint())
            val text = html.plainText()
            assertContains(text, "Identity")
            assertContains(text, "input: Tokens")
            if (attributed) assertContains(text, "attributes: Tokens")
            if (full) assertContains(text, "Macro signature documentation.")
            else checkFalse(text.contains("Macro signature documentation."))
            analyze(myFixture.file as CjFile) {
                val psi = assertIs<CjMacroDeclaration>(target.element)
                val symbol = assertIs<CaMacroSymbol>(psi.symbol)
                checkSame(psi, symbol.psi)
                symbol.valueParameters.forEach { parameter ->
                    checkEquals("std.ast.Tokens", assertIs<CaUsualClassType>(parameter.returnType).classId.asSingleFqName().asString())
                }
            }
        }
    }

    private fun String.plainText(): String = replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")
}
