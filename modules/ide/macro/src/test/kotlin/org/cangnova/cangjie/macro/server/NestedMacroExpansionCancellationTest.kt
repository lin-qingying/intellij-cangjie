package org.cangnova.cangjie.macro.server

import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlin.test.assertFailsWith

/** 真实平台取消在最后一次提取之后也必须阻断产品发布。 */
class NestedMacroExpansionCancellationTest : BasePlatformTestCase() {
    fun testFinalExtractionCancellationCannotPublishAnExpansion() {
        val indicator = EmptyProgressIndicator()
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { _, _, _ -> indicator.cancel(); emptyList() },
            expandCalls = { _, _, _ -> error("Canceled extraction must not issue a macro request") },
        )
        ProgressManager.getInstance().runProcess({
            assertFailsWith<ProcessCanceledException> {
                resolver.resolve("42", emptyList(), emptyList(), depth = 1, timeoutMs = 1000)
            }
        }, indicator)
    }
}
