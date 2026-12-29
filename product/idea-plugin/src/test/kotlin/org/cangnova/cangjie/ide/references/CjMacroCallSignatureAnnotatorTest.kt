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
import com.intellij.psi.util.PsiTreeUtil
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.cangnova.cangjie.codeinsight.highlighting.CangJieHighlightingColors
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroInput
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.ProjectDescriptorKind

/** 宏调用的 [] 形态必须与已解析声明的一参/二参 Tokens 签名一致。 */
class CjMacroCallSignatureAnnotatorTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testAttributeTokenShapeMatchesResolvedMacroArity() {
        myFixture.addFileToProject(
            "macroPackage.cj",
            """
            macro package macro_pkg
            public macro Plain(input: Tokens): Tokens { return input }
            public macro Attributed(attributes: Tokens, input: Tokens): Tokens { return input }
            """.trimIndent(),
        )
        myFixture.configureByText(
            "consumer.cj",
            """
            package consumer
            import macro_pkg.*

            func useMacros() {
                let plainOk = @Plain(42)
                let plainUnexpectedAttribute = @Plain[attrs](42)
                let attributedOk = @Attributed[attrs](42)
                let attributedMissingAttribute = @Attributed(42)
            }
            """.trimIndent(),
        )

        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        val signatureErrors = myFixture.doHighlighting(HighlightSeverity.ERROR)
            .mapNotNull { it.description }
            .filter { it.contains("declares one Tokens parameter") || it.contains("declares two Tokens parameters") }

        assertEquals(2, signatureErrors.size)
        assertTrue(signatureErrors.any { it.contains("Plain") && it.contains("declares one Tokens parameter") })
        assertTrue(signatureErrors.any { it.contains("Attributed") && it.contains("declares two Tokens parameters") })
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroEscapeHighlightingIsScopedToLegalTokenInputs() {
        val source = """
            func useMacros() {
                let plain = @Plain(\()
                let attributed = @Attributed[\@]()
                let invalidAttributeEscape = @Attributed[\(]()
                let ordinaryCode = \(value)
            }

            @Plain func declarationInput() {
                let invalid = \(value)
            }
        """.trimIndent()
        myFixture.configureByText("macroEscapes.cj", source)
        assertTrue(
            PsiTreeUtil.findChildrenOfType(myFixture.file, CjMacroExpression::class.java)
                .any { it.hasDeclarationInput },
        )

        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        // 平台语法样式使用 SYMBOL_TYPE；severity 过滤和 forced-only 查询都会丢掉有效样式。
        val highlights = myFixture.doHighlighting()
        val plainEscapeOffset = source.indexOf("\\(")
        val attributedEscapeOffset = source.indexOf("\\@")
        val invalidEscapeOffset = source.indexOf("\\(", plainEscapeOffset + 1)
        val ordinaryEscapeOffset = source.indexOf("\\(", invalidEscapeOffset + 1)
        val declarationInputEscapeOffset = source.lastIndexOf("\\(")
        val macroEscapeKey = CangJieHighlightingColors.MACRO_ESCAPE
        val plainEscapeElement = assertNotNull(myFixture.file.findElementAt(plainEscapeOffset))
        val plainMacroInput = assertNotNull(
            PsiTreeUtil.getParentOfType(plainEscapeElement, CjMacroInput::class.java),
        )
        val plainMacro = assertNotNull(
            PsiTreeUtil.getParentOfType(plainEscapeElement, CjMacroExpression::class.java),
        )
        val declarationEscapeElement = assertNotNull(myFixture.file.findElementAt(declarationInputEscapeOffset))
        val declarationMacroInput = assertNotNull(
            PsiTreeUtil.getParentOfType(declarationEscapeElement, CjMacroInput::class.java),
        )
        val declarationMacro = assertNotNull(
            PsiTreeUtil.getParentOfType(declarationEscapeElement, CjMacroExpression::class.java),
        )

        assertTrue(!plainMacro.hasDeclarationInput)
        assertTrue(plainMacro.input === plainMacroInput)
        assertTrue(declarationMacro.hasDeclarationInput)
        assertTrue(declarationMacro.input === declarationMacroInput)
        assertTrue(
            highlights.any {
                it.startOffset == plainEscapeOffset &&
                    (it.forcedTextAttributesKey ?: it.type.getAttributesKey()) == macroEscapeKey &&
                    it.severity == com.intellij.codeInsight.daemon.impl.HighlightInfoType.SYMBOL_TYPE_SEVERITY
            },
            "No macro escape highlight at $plainEscapeOffset; nearby=" + highlights
                .filter { it.startOffset <= plainEscapeOffset + 2 && it.endOffset >= plainEscapeOffset - 2 }
                .joinToString { "${it.startOffset}-${it.endOffset}:${it.forcedTextAttributesKey}/${it.severity}" } +
                "; tokens=" + org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
                    .macroEscapeTokenElements(plainMacro).map { "${it.textRange}:${it.text}" },
        )
        assertTrue(highlights.any {
            it.startOffset == attributedEscapeOffset &&
                (it.forcedTextAttributesKey ?: it.type.getAttributesKey()) == macroEscapeKey &&
                it.severity == com.intellij.codeInsight.daemon.impl.HighlightInfoType.SYMBOL_TYPE_SEVERITY
        })
        assertFalse(highlights.any {
            it.startOffset == invalidEscapeOffset && (it.forcedTextAttributesKey ?: it.type.getAttributesKey()) == macroEscapeKey
        })
        assertFalse(highlights.any {
            it.startOffset == ordinaryEscapeOffset && (it.forcedTextAttributesKey ?: it.type.getAttributesKey()) == macroEscapeKey
        })
        assertFalse(
            highlights.any {
                it.startOffset == declarationInputEscapeOffset &&
                    (it.forcedTextAttributesKey ?: it.type.getAttributesKey()) == macroEscapeKey
            },
        )
    }
}
