/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.cangnova.cangjie.ide.references

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.macro.psi.MacroPsiExpansionService
import org.cangnova.cangjie.macro.service.DiagnosticLevel
import org.cangnova.cangjie.macro.service.MacroDiagnostic
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionSource
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 同一宏的多处调用产生相同诊断时，只显示一条聚合标注并给出调用数。 */
class CjMacroDiagnosticAggregationTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testSameMacroDiagnosticIsReportedOnceForAllCallSites() {
        val previousValue = Registry.get("cangjie.macro.expansion.analysis.enabled").asBoolean()
        Registry.get("cangjie.macro.expansion.analysis.enabled").setValue(true)
        try {
            myFixture.configureByText(
                "macroDiagnostics.cj",
                "func useMacros() { @Build(1); @Build(2) }",
            )
            val file = myFixture.file
            val calls = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                .sortedBy { it.textRange.startOffset }
            assertEquals(2, calls.size)
            val diagnostic = MacroDiagnostic(DiagnosticLevel.ERROR, "same generated error")
            MacroPsiExpansionService.getInstance(project).cacheExpansionResults(
                file.virtualFile.path,
                calls.map { call ->
                    MacroExpansionResult(
                        filePath = file.virtualFile.path,
                        startOffset = call.textRange.startOffset,
                        endOffset = call.textRange.endOffset,
                        expandedText = "",
                        macroName = "Build",
                        diagnostics = listOf(diagnostic),
                        source = MacroExpansionSource.Cache(),
                    )
                },
            )

            awaitMacroSnapshotRefresh(myFixture.file as CjFile)
            val aggregated = myFixture.doHighlighting(HighlightSeverity.ERROR)
                .filter { it.description?.contains("same generated error") == true }

            assertEquals(1, aggregated.size)
            assertTrue(assertNotNull(aggregated.single().description).contains("2"))
            assertTrue(assertNotNull(aggregated.single().toolTip).contains("macroDiagnostics.cj:1"))
        } finally {
            Registry.get("cangjie.macro.expansion.analysis.enabled").setValue(previousValue)
        }
    }
}
