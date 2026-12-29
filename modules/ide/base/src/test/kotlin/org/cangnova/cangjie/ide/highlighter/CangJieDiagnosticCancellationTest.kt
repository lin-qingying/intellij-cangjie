package org.cangnova.cangjie.ide.highlighter

import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.progress.ProcessCanceledException
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.highlighter.visitor.CangJieDiagnosticHighlightVisitor
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import java.util.concurrent.CancellationException
import kotlin.test.assertFails
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 通过真实 Analysis visitor 验证取消原样传播及会话清理，防止公开控制流 API 迁移吞掉平台取消。 */
class CangJieDiagnosticCancellationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testDiagnosticVisitorPropagatesCancellationAndRemainsReusable() {
        val file = myFixture.addFileToProject("cancellation.cj", "package cancellation\nfunc run(): Unit {}")
        val visitor = CangJieDiagnosticHighlightVisitor()
        for (cancellation in listOf(ProcessCanceledException(), CancellationException("test cancellation"), TestControlFlowException())) {
            val suppressedBefore = cancellation.suppressed.size
            val failure = assertFails {
                allowAnalysisOnEdt {
                    visitor.analyze(file, true, HighlightInfoHolder(file), Runnable { throw cancellation })
                }
            }
            assertSame(cancellation, failure, "平台控制流异常必须保持原始身份")
            assertTrue(cancellation.suppressed.size > suppressedBefore, "重新抛出必须保留实际 visitor 的栈位置")
            var executed = false
            assertTrue(allowAnalysisOnEdt {
                visitor.analyze(file, true, HighlightInfoHolder(file), Runnable { executed = true })
            })
            assertTrue(executed, "取消后的 visitor 必须能建立下一轮分析会话")
        }
    }

    private class TestControlFlowException : RuntimeException(), ControlFlowException
}
