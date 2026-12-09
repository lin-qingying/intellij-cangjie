package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertContains
import kotlin.test.assertNotNull

/**
 * 泛型类型/构造器与 extend 成员的 Quick Doc 回归。
 *
 * 泛型声明的隐式 `Any` 上界曾被渲染成 `where T <: Any`，导致 `std/core/Any`
 * 在库声明上解析失败、整份文档为空；extend 成员则验证引用目标与声明目标两条路径。
 */
class CangJieGenericQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    fun testGenericTypeQuickDoc() {
        val html = configureAndRender(
            """
            package sample.docs

            class Holder<T> {
                public init(value: T) {}
            }

            func make(h: Hol<caret>der<Int64>): Int64 {
                return 1
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "Holder")
    }

    fun testGenericConstructorQuickDoc() {
        val html = configureAndRender(
            """
            package sample.docs

            class Holder<T> {
                public init(value: T) {}
            }

            func make(): Holder<Int64> {
                return Hol<caret>der<Int64>(1)
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "init")
    }

    fun testExtendMethodQuickDoc() {
        val html = configureAndRender(
            """
            package sample.docs

            class Box {
                var value: Int64 = 0
            }

            extend Box {
                public func plusOne(): Int64 {
                    return value + 1
                }
            }

            func use(b: Box): Int64 {
                return b.pl<caret>usOne()
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "plusOne")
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
