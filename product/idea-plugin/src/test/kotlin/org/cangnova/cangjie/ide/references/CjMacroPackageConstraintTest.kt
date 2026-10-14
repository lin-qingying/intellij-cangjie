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
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.references.mainReference
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind

/** 验证宏定义包约束，并确保重导出包不会被误认为宏的原始定义包。 */
class CjMacroPackageConstraintTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroCannotBeCalledFromItsDefiningPackage() {
        val source = """
            macro package macro_pkg
            public macro Build(input: Tokens): Tokens { return input }

            func useMacro() { @<caret>Build(42) }
        """.trimIndent()
        myFixture.configureByText("sameMacroPackage.cj", source)
        val expression = assertNotNull(PsiTreeUtil.findChildOfType(myFixture.file, CjMacroExpression::class.java))
        val declaration = assertNotNull(PsiTreeUtil.findChildOfType(myFixture.file, CjMacroDeclaration::class.java))

        assertSame(declaration, assertNotNull(expression.mainReference).resolve())

        val diagnostic = CangJieMacroBundle.message("macro.call.same.package", "Build")
        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR).mapNotNull { it.description }
        assertEquals(1, errors.count { it == diagnostic })

        val compilePackageAction = CangJieMacroBundle.message("macro.quickfix.compile.package", "macro_pkg")
        assertFalse(myFixture.availableIntentions.any { it.text == compilePackageAction })
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroCannotBeCalledFromRegularPackageWithSameIdentity() {
        val declarationFile = myFixture.addFileToProject(
            "macroPackage.cj",
            "macro package macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        myFixture.configureByText(
            "sameNamedPackage.cj",
            "package macro_pkg\nfunc useMacro() { @<caret>Build(42) }",
        )
        val expression = assertNotNull(PsiTreeUtil.findChildOfType(myFixture.file, CjMacroExpression::class.java))
        val declaration = assertNotNull(PsiTreeUtil.findChildOfType(declarationFile, CjMacroDeclaration::class.java))

        assertSame(declaration, assertNotNull(expression.mainReference).resolve())
        assertTrue(
            myFixture.doHighlighting(HighlightSeverity.ERROR)
                .any { it.description == CangJieMacroBundle.message("macro.call.same.package", "Build") },
        )
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroCallFromFacadePackageResolvesToOriginalDefinition() {
        val sourceMacro = myFixture.addFileToProject(
            "sourceMacro.cj",
            "macro package source_macro\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        myFixture.addFileToProject(
            "macroFacade.cj",
            "macro package facade_macro\npublic import source_macro.*",
        )
        val consumer = myFixture.addFileToProject(
            "facadeUse.cj",
            "macro package facade_macro\npublic import source_macro.*\nfunc useMacro() { @Build(42) }",
        ) as CjFile
        val expression = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjMacroExpression::class.java))
        val declaration = assertNotNull(PsiTreeUtil.findChildOfType(sourceMacro, CjMacroDeclaration::class.java))

        assertSame(declaration, assertNotNull(expression.mainReference).resolve())

        myFixture.configureFromExistingVirtualFile(consumer.virtualFile)
        assertTrue(
            myFixture.doHighlighting(HighlightSeverity.ERROR)
                .none { it.description == CangJieMacroBundle.message("macro.call.same.package", "Build") },
        )
    }
}
