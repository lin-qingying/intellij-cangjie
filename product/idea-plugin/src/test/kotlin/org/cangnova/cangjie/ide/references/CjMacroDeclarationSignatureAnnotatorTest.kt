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
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 校验宏包、可见性和宏函数 Tokens 签名，并接受编译器默认的 Tokens 返回类型。 */
class CjMacroDeclarationSignatureAnnotatorTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroDeclarationsFollowCompilerPackageAndSignatureRules() {
        myFixture.configureByText(
            "macroSignatures.cj",
            """
            macro package invalid_macros
            public macro One(input: Tokens) { return input }
            public macro Two(attributes: Tokens, input: Tokens): Tokens { return input }
            macro MissingPublic(input: Tokens): Tokens { return input }
            public macro NoParameters(): Tokens { }
            public macro ThreeParameters(one: Tokens, two: Tokens, three: Tokens): Tokens { return one }
            public macro WrongParameter(input: String): Tokens { return input }
            public macro WrongReturn(input: Tokens): Int64 { return 1 }
            public macro Named(input!: Tokens): Tokens { return input }
            """.trimIndent(),
        )

        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR)
            .mapNotNull { it.description }

        val publicError = CangJieMacroBundle.message("macro.declaration.public.required", "MissingPublic")
        val countError = CangJieMacroBundle.message("macro.declaration.parameter.count", "NoParameters")
        val threeParameterError = CangJieMacroBundle.message("macro.declaration.parameter.count", "ThreeParameters")
        val typeError = CangJieMacroBundle.message("macro.declaration.parameter.type", "input", "WrongParameter")
        val returnError = CangJieMacroBundle.message("macro.declaration.return.type", "WrongReturn")
        val namedError = CangJieMacroBundle.message("macro.declaration.parameter.named", "Named")
        val expected = listOf(publicError, countError, threeParameterError, typeError, returnError, namedError)

        assertEquals(expected.size, expected.distinct().size)
        assertTrue(expected.all(errors::contains), "Missing declaration diagnostics: ${expected - errors.toSet()}")
        assertTrue(errors.none { it.contains("macro One") || it.contains("macro Two") })
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroDeclarationMustBeInMacroPackage() {
        myFixture.configureByText(
            "ordinaryPackage.cj",
            """
            package ordinary_package
            public macro NotMacroPackage(input: Tokens): Tokens { return input }
            """.trimIndent(),
        )
        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR)
            .mapNotNull { it.description }
        val packageError = CangJieMacroBundle.message("macro.declaration.package.required", "NotMacroPackage")
        assertTrue(errors.contains(packageError), "Missing macro package diagnostic: $packageError")
    }
}
