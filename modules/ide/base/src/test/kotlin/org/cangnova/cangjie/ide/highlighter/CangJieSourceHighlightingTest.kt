package org.cangnova.cangjie.ide.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiRecursiveElementVisitor
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.messages.CangJieParsingBundle
import org.cangnova.cangjie.highlighter.BeforeResolveHighlightingVisitor
import org.cangnova.cangjie.highlighter.CangJieHighlightInfoTypeSemanticNames
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class CangJieSourceHighlightingTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testSourceDeclarationsUseSharedStructuralHighlightingRules() {
        configureCangJieByText(
            """
            class SourceClass {}
            struct SourceStruct {}
            interface SourceInterface {}
            type SourceAlias = SourceClass

            class Holder {
                prop member: Int64 {
                    get() {
                        return 0
                    }
                }

                func memberFunction(parameter: Int64): Int64 {
                    let localValue = parameter
                    return localValue
                }
            }
            """.trimIndent(),
        )

        val highlights = collectBeforeResolveHighlights()

        assertHighlight(highlights, "SourceClass", CangJieHighlightInfoTypeSemanticNames.CLASS)
        assertHighlight(highlights, "SourceStruct", CangJieHighlightInfoTypeSemanticNames.STRUCT)
        assertHighlight(highlights, "SourceInterface", CangJieHighlightInfoTypeSemanticNames.INTERFACE)
        assertHighlight(highlights, "SourceAlias", CangJieHighlightInfoTypeSemanticNames.TYPE_ALIAS)
        assertHighlight(highlights, "memberFunction", CangJieHighlightInfoTypeSemanticNames.FUNCTION_DECLARATION)
        assertHighlight(highlights, "member", CangJieHighlightInfoTypeSemanticNames.INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION)
        assertHighlight(highlights, "parameter", CangJieHighlightInfoTypeSemanticNames.PARAMETER)
        assertHighlight(highlights, "localValue", CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE)
    }

    fun testMalformedValueParameterDoesNotCrashDiagnosticHighlighting() {
        configureCangJieByText(
            """
            func broken(x) {
                x
            }
            """.trimIndent(),
        )

        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR)
        val message = CangJieParsingBundle.message("parsing.error.parameters.must.have.type.annotation")
        val insertionOffset = myFixture.file.text.indexOf(')')
        val parserErrors = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java)
        assertEquals(1, parserErrors.size)
        assertEquals(message, parserErrors.single().errorDescription)
        // 缺少冒号和类型的恢复点在参数名之后、右括号之前，正文中的 x 不是解析错误位置。
        assertEquals(TextRange(insertionOffset, insertionOffset), parserErrors.single().textRange)
        assertEquals(1, errors.size, "Malformed parameter must retain exactly its parser diagnostic: $errors")
        assertEquals(message, errors.single().description)
        assertEquals(insertionOffset, errors.single().actualStartOffset)
        assertEquals(insertionOffset + 1, errors.single().actualEndOffset)
    }

    private fun collectBeforeResolveHighlights(): List<HighlightInfo> {
        val holder = HighlightInfoHolder(myFixture.file)
        val visitor = BeforeResolveHighlightingVisitor(holder)
        myFixture.file.accept(
            object : PsiRecursiveElementVisitor() {
                override fun visitElement(element: PsiElement) {
                    element.accept(visitor)
                    super.visitElement(element)
                }
            },
        )
        return (0 until holder.size()).map(holder::get)
    }

    private fun assertHighlight(
        highlights: List<HighlightInfo>,
        text: String,
        expectedType: HighlightInfoType,
    ) {
        val matchingHighlights = highlights.filter { highlight ->
            myFixture.file.text.substring(highlight.actualStartOffset, highlight.actualEndOffset) == text
        }
        assertTrue(
            matchingHighlights.any { highlight -> highlight.type == expectedType },
            "Expected `$text` to be highlighted as $expectedType, actual=${matchingHighlights.map { it.type }}",
        )
    }
}
