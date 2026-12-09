package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertContains
import kotlin.test.assertNotNull

/**
 * enum pattern 的 constructor 引用必须同时支持索引导航与 Quick Documentation。
 *
 * 使用源码 enum，避免测试环境未加载 stdlib `.cjo` 时把库缺失误判为文档缺失。
 */
class CangJieEnumQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    fun testEnumPatternSomeQuickDoc() {
        val html = configureAndRender(
            """
            package sample.docs

            enum OptionLike {
                | None
                | Some(Int64)
            }

            func f(x: OptionLike): Int64 {
                match (x) {
                    case None => 0
                    case Som<caret>e(v) => v
                }
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "Some")
    }

    fun testEnumPatternNoneQuickDoc() {
        val html = configureAndRender(
            """
            package sample.docs

            enum OptionLike {
                | None
                | Some(Int64)
            }

            func f(x: OptionLike): Int64 {
                match (x) {
                    case Non<caret>e => 0
                    case Some(v) => v
                }
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "None")
    }

    fun testEnumValueQuickDoc() {
        val html = configureAndRender(
            """
            package sample.docs

            enum Color {
                | Red
                | Green
            }

            func f(): Color {
                return R<caret>ed
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "Red")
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
}
