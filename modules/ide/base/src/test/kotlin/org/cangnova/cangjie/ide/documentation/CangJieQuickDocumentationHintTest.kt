package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class CangJieQuickDocumentationHintTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testEnumConstructorHintDoesNotRenderOrdinal() {
        val hint = configureAndRenderHint(
            """
                package sample.docs

                enum Color {
                    | Red
                    | Green
                }

                func value(): Color { return R<caret>ed }
            """.trimIndent(),
        )

        assertNotNull(hint)
        val output = requireNotNull(hint)
        assertContains(output.plainText(), "Red")
        assertFalse(output.contains("ordinal", ignoreCase = true), output)
    }

    fun testMemberHintRetainsContainerRow() {
        val hint = configureAndRenderHint(
            """
                package sample.docs

                class Container {
                    func count(): Int64 { return 1 }
                }

                func use(value: Container): Int64 {
                    return value.cou<caret>nt()
                }
            """.trimIndent(),
        )

        assertNotNull(hint)
        val output = requireNotNull(hint)
        assertContains(output.plainText(), "func count(): Int64")
        assertContains(output, "sample.docs.Container")
    }

    private fun configureAndRenderHint(text: String): String? {
        configureCangJieByText(text)
        return allowAnalysisOnEdt {
            val target = IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
                .firstOrNull() as? CangJieDocumentationTarget
                ?: return@allowAnalysisOnEdt null
            target.computeDocumentationHint()
        }
    }

    private fun String.plainText(): String = replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")
}
