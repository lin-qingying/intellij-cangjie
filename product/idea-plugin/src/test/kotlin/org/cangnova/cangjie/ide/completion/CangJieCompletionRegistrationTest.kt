package org.cangnova.cangjie.ide.completion

import com.intellij.codeInsight.completion.CompletionType
import org.cangnova.cangjie.ide.completion.impl.cfir.CfirCompletionServiceProvider
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 锁定仓颉原生补全在产品插件中的装配与触发。
 *
 * 这条测试必须跑在 `product/idea-plugin`：
 * - contributor 由 shipped 描述符注册；
 * - 补全服务由上游 `impl-cfir` 的项目级服务提供；
 * - 只有产品级 light fixture 才能同时覆盖「描述符注册」与「真实触发」两条链路。
 */
class CangJieCompletionRegistrationTest : CangJieLightCodeInsightFixtureTestCase() {
    /** 产品环境必须能取到上游补全服务，否则原生补全处于未接入状态。 */
    fun testCompletionServiceIsAvailableInProduct() {
        val service = project.getService(CfirCompletionServiceProvider::class.java)
        assertNotNull(service, "产品插件必须加载仓颉补全服务提供者")
        assertNotNull(service!!.service(project), "补全服务必须在项目上下文中可用")
    }

    /** 真实触发基础补全必须产出仓颉语义候选。 */
    fun testCompletionProducesSemanticCandidates() {
        myFixture.configureByText(
            "semanticCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return to<caret>
            }
            """.trimIndent(),
        )

        val elements = myFixture.completeBasic()?.toList().orEmpty()
        val names = elements.map { it.lookupString }
        assertTrue(
            names.contains("limit"),
            "局部补全必须包含可见参数 limit，实际候选 $names",
        )
        assertTrue(
            names.contains("total"),
            "局部补全必须包含已声明局部 total，实际候选 $names",
        )
    }

    /** 手工触发与自动触发应走同一入口：BASIC 与 SMART 的候选来源一致。 */
    fun testSmartCompletionSharesCandidatesWithBasic() {
        myFixture.configureByText(
            "smartCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return to<caret>
            }
            """.trimIndent(),
        )

        val basic = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
        val smart = myFixture.complete(CompletionType.SMART, 1)?.map { it.lookupString }.orEmpty()
        assertTrue(basic.contains("limit"), "BASIC 必须给出参数 limit，实际 $basic")
        assertTrue(smart.contains("limit"), "SMART 必须同样给出参数 limit，实际 $smart")
    }
}
