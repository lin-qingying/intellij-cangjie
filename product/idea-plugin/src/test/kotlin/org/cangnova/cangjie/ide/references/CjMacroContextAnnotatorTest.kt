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
import kotlin.test.assertEquals
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind

class CjMacroContextAnnotatorTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroContextApisProduceResolvedCallSiteHints() {
        myFixture.addFileToProject(
            "contextMacros.cj",
            """
            macro package context_macros
            import std.ast.*

            public macro Outer(input: Tokens): Tokens {
                let messages = getChildMessages("Inner")
                return input
            }

            public macro Inner(input: Tokens): Tokens {
                assertParentContext("Outer")
                return input
            }

            public macro DynamicContext(input: Tokens): Tokens {
                let expectedParent = "Outer"
                assertParentContext(expectedParent)
                return input
            }
            """.trimIndent(),
        )
        myFixture.configureByText(
            "macroContextUse.cj",
            """
            import context_macros.*

            func useContextMacros() {
                let missingParent = @Inner(1)
                let nestedChild = @Outer(@Inner(1))
                let messageReceiver = @Outer(2)
                let dynamicConstraint = @DynamicContext(3)
            }
            """.trimIndent(),
        )

        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        val descriptions = myFixture.doHighlighting(HighlightSeverity.INFORMATION)
            .mapNotNull { it.description }
        val parentHint = CangJieMacroBundle.message("macro.context.parent.check", "Outer")
        val childHint = CangJieMacroBundle.message("macro.context.child.messages", "Inner")

        assertEquals(2, descriptions.count { it == parentHint }, descriptions.joinToString())
        assertEquals(2, descriptions.count { it == childHint }, descriptions.joinToString())
    }
}
