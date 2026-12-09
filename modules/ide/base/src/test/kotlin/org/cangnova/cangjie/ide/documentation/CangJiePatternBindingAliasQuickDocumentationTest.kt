@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.analysis.api.CaAllowAnalysisOnEdt::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_END
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_START
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.restoreSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPatternBindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.bindingSymbol
import org.cangnova.cangjie.psi.CjBindingPattern
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedPattern
import org.cangnova.cangjie.psi.CjReferenceExpression
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertContains
import kotlin.test.assertEquals as checkAssertEquals
import kotlin.test.assertFalse as checkAssertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame as checkAssertSame
import kotlin.test.assertNotNull as assertDocumentationPresent
import kotlin.test.fail

/**
 * 原名导入及两个别名导入都通过平台光标文档入口指向同一个已声明的 tuple 叶子。
 * 源码来自 cjc 已确认的 analysis-api-cfir/testData/findUsages/globalPatternLeafWithMultipleAliases.cj，
 * 仅增加光标标记和 CDoc；不引入库、宏或新的仓颉语法。
 */
class CangJiePatternBindingAliasQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testOriginalImportHintAndFull() {
        assertDocumentationAt("originalImport")
    }

    fun testOriginalUsageHintAndFull() {
        assertDocumentationAt("originalUse")
    }

    fun testFirstAliasedImportHintAndFull() {
        assertDocumentationAt("firstImport")
    }

    fun testFirstAliasUsageHintAndFull() {
        assertDocumentationAt("firstUse")
    }

    fun testSecondAliasedImportHintAndFull() {
        assertDocumentationAt("secondImport")
    }

    fun testSecondAliasUsageHintAndFull() {
        assertDocumentationAt("secondUse")
    }

    fun testTwoAliasPointersRestoreOriginalDeclaredLeaf() {
        val declaredLeaf = configureSources()
        val consumer = assertIs<CjFile>(myFixture.file)
        allowAnalysisOnEdt {
            val pointers = listOf("firstUse", "secondUse").map { position ->
                val target = caretTarget(position)
                // 同时经过平台文档 pointer 恢复入口，保留原始使用点的跨文件上下文。
                val restoredTarget = assertIs<CangJieDocumentationTarget>(target.createPointer().dereference())
                analyze(consumer) {
                    val symbol = bindingFor(restoredTarget)
                    checkAssertSame(declaredLeaf, symbol.psi, position)
                    checkAssertEquals(declaredLeaf.bindingSymbol, symbol, position)
                    symbol.createPointer()
                }
            }
            analyze(declaredLeaf) {
                val declaredSymbol = assertIs<CaPatternBindingSymbol>(declaredLeaf.bindingSymbol)
                val restored = pointers.map { pointer -> assertIs<CaPatternBindingSymbol>(restoreSymbol(pointer)) }
                for (symbol in restored) {
                    checkAssertSame(declaredLeaf, symbol.psi, "别名 pointer 必须恢复原始叶子，不能恢复 import 或整个 tuple。")
                    checkAssertEquals(declaredSymbol, symbol)
                }
                checkAssertEquals(restored[0], restored[1], "两个别名必须恢复同一个声明。")
            }
        }
    }

    /** HINT/FULL 都消费实际光标 target；期望签名与原始声明类型直接对应。 */
    private fun assertDocumentationAt(position: String) {
        val declaredLeaf = configureSources()
        allowAnalysisOnEdt {
            val target = caretTarget(position)
            val hint = assertDocumentationPresent(target.computeDocumentationHint(), "$position HINT")
            val full = assertDocumentationPresent(computeDocumentationBlocking(target.createPointer())?.html, "$position FULL")
            assertContains(hint.definition(), "let globalLeaf: Int64", message = position)
            checkAssertEquals(hint.definition(), full.definition(), position)
            for (html in listOf(hint, full)) {
                assertContains(html.plainText(), "sample.patternprovider", message = position)
            }
            assertContains(full.plainText(), LEAF_DOC, message = position)
            checkAssertFalse(hint.plainText().contains(LEAF_DOC), "$position HINT 应只显示声明信息。")
            analyze(myFixture.file as CjFile) {
                val symbol = bindingFor(target)
                checkAssertSame(declaredLeaf, symbol.psi, "$position 必须指向原始 globalLeaf 声明。")
                checkAssertEquals(declaredLeaf.bindingSymbol, symbol, position)
            }
        }
    }

    private fun CaSession.bindingFor(target: CangJieDocumentationTarget): CaPatternBindingSymbol {
        val symbol = when (val element = target.element) {
            is CjNamedPattern -> element.bindingSymbol
            is CjReferenceExpression -> element.resolveToSymbol()
            else -> fail("意外的光标文档目标：${element::class.qualifiedName}")
        }
        return assertIs<CaPatternBindingSymbol>(symbol)
    }

    private fun configureSources(): CjBindingPattern {
        configureCangJieByText(CONSUMER.replace(CARET_MARKER, ""))
        val provider = assertIs<CjFile>(myFixture.addFileToProject("provider.cj", PROVIDER))
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        return PsiTreeUtil.findChildrenOfType(provider, CjBindingPattern::class.java).single { it.name == "globalLeaf" }
    }

    /** 在同一 consumer 文件内移动光标，保留 provider PSI 和已创建的 pointer。 */
    private fun caretTarget(position: String): CangJieDocumentationTarget {
        val marker = "<caret_$position>"
        checkAssertEquals(1, Regex(Regex.escape(marker)).findAll(CONSUMER).count(), position)
        val offset = CONSUMER.substringBefore(marker).replace(CARET_MARKER, "").length
        myFixture.editor.caretModel.moveToOffset(offset)
        val targets = IdeDocumentationTargetProvider.getInstance(project)
            .documentationTargets(myFixture.editor, myFixture.file, offset)
        checkAssertEquals(1, targets.size, position)
        return assertIs<CangJieDocumentationTarget>(targets.single())
    }

    private fun String.definition(): String {
        assertContains(this, DEFINITION_START)
        assertContains(this, DEFINITION_END)
        return substringAfter(DEFINITION_START).substringBefore(DEFINITION_END).plainText().trim()
    }

    private fun String.plainText(): String = replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")

    private companion object {
        const val LEAF_DOC = "Shared original tuple binding documentation."
        val CARET_MARKER = Regex("<caret_(\\w+)>")

        val PROVIDER = """
            package sample.patternprovider

            /** Shared original tuple binding documentation. */
            public let (globalLeaf, sibling) = (7, true)

            public func readLeaf(): Int64 {
                return globalLeaf
            }
        """.trimIndent()

        val CONSUMER = """
            package sample.patternconsumer

            import sample.patternprovider.glo<caret_firstImport>balLeaf as firstAlias
            import sample.patternprovider.glo<caret_secondImport>balLeaf as secondAlias
            import sample.patternprovider.glo<caret_originalImport>balLeaf

            func useLeaf(): Int64 {
                return fir<caret_firstUse>stAlias + sec<caret_secondUse>ondAlias + glo<caret_originalUse>balLeaf
            }

            func shadowAlias(): Int64 {
                let firstAlias = 100
                return firstAlias
            }
        """.trimIndent()
    }
}
