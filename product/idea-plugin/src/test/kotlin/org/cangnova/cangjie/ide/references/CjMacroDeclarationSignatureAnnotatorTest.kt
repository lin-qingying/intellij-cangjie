@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
)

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
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.analysis.MacroSemanticHighlightingRefreshService
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.messages.CangJieParsingBundle
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/** 对照 cjc 的宏声明诊断规则，校验语法 PSI、诊断数量和每项主范围。 */
class CjMacroDeclarationSignatureAnnotatorTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testInvalidMacroDeclarationsKeepPsiAndMatchCompilerDiagnosticRanges() {
        val source = """
            package untitled89.manual_cases
            import std.ast.*
            public macro MissingMacroPackage(input: Tokens): Tokens { return input }
            macro MissingPublic(input: Tokens): Tokens { return input }
            public macro WrongParameterType(input: Int64): Tokens { return quote(input) }
            public macro WrongReturnType(input: Tokens): Int64 { return 42 }
        """.trimIndent()
        val file = myFixture.configureByText("macroDeclarationParity.cj", source) as CjFile
        val declarations = PsiTreeUtil.findChildrenOfType(file, CjMacroDeclaration::class.java)
        assertEquals(4, declarations.size, "Signature errors must not turn well-formed macro declarations into parser errors.")
        awaitMacroSnapshotRefresh(file)

        val expected = listOf(
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.package.required", "MissingMacroPackage"),
                source,
                "public macro MissingMacroPackage(input: Tokens): Tokens { return input }",
                "MissingMacroPackage",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.public.required", "MissingPublic"),
                source,
                "macro MissingPublic(input: Tokens): Tokens { return input }",
                "macro",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.package.required", "MissingPublic"),
                source,
                "macro MissingPublic(input: Tokens): Tokens { return input }",
                "MissingPublic",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.package.required", "WrongParameterType"),
                source,
                "public macro WrongParameterType(input: Int64): Tokens { return quote(input) }",
                "WrongParameterType",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.parameter.type", "input", "WrongParameterType"),
                source,
                "public macro WrongParameterType(input: Int64): Tokens { return quote(input) }",
                "Int64",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.package.required", "WrongReturnType"),
                source,
                "public macro WrongReturnType(input: Tokens): Int64 { return 42 }",
                "WrongReturnType",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.return.type", "WrongReturnType"),
                source,
                "public macro WrongReturnType(input: Tokens): Int64 { return 42 }",
                "Int64",
            ),
        )

        assertEquals(expected, macroErrors())
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroSignatureDiagnosticsMatchCompilerTokenAnchors() {
        val source = """
            macro package invalid_macros
            import std.ast.*
            public macro One(input: Tokens) { return input }
            public macro Two(attributes: Tokens, input: Tokens): Tokens { return input }
            macro MissingPublic(input: Tokens): Tokens { return input }
            public macro NoParameters(): Tokens { return quote(42) }
            public macro ThreeParameters(one!: String, two: Tokens, three: Tokens): Tokens { return one }
            public macro WrongParameter(input: String): Tokens { return input }
            public macro WrongReturn(input: Tokens): Int64 { return 1 }
            public macro Named(input!: Tokens): Tokens { return input }
        """.trimIndent()
        val file = myFixture.configureByText("macroSignatures.cj", source) as CjFile
        awaitMacroSnapshotRefresh(file)

        val expected = listOf(
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.public.required", "MissingPublic"),
                source,
                "macro MissingPublic(input: Tokens): Tokens { return input }",
                "macro",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.parameter.empty", "NoParameters"),
                source,
                "public macro NoParameters(): Tokens { return quote(42) }",
                ":",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.parameter.too.many", "ThreeParameters"),
                source,
                "public macro ThreeParameters(one!: String, two: Tokens, three: Tokens): Tokens { return one }",
                "one!",
                highlightLength = 1,
            ),
            // cjc 1.1.3 同时保留两项命名/非命名参数顺序错误；原测试不能只比较六个宏签名错误。
            parserRecoveryDiagnostic(source, "two"),
            parserRecoveryDiagnostic(source, "three"),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.parameter.type", "input", "WrongParameter"),
                source,
                "public macro WrongParameter(input: String): Tokens { return input }",
                "String",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.return.type", "WrongReturn"),
                source,
                "public macro WrongReturn(input: Tokens): Int64 { return 1 }",
                "Int64",
            ),
            diagnostic(
                CangJieMacroBundle.message("macro.declaration.parameter.named", "Named"),
                source,
                "public macro Named(input!: Tokens): Tokens { return input }",
                "!",
            ),
        )

        assertEquals(expected, macroErrors())
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testEmptyMacroParameterDiagnosticUsesImplicitBodyLookahead() {
        val source = """
            macro package macro_pkg
            import std.ast.*
            public macro NoParameters() { return quote(42) }
        """.trimIndent()
        val file = myFixture.configureByText("implicitMacroReturn.cj", source) as CjFile
        awaitMacroSnapshotRefresh(file)

        assertEquals(
            listOf(
                diagnostic(
                    CangJieMacroBundle.message("macro.declaration.parameter.empty", "NoParameters"),
                    source,
                    "public macro NoParameters() { return quote(42) }",
                    "{",
                ),
            ),
            macroErrors(),
        )
    }

    private data class MacroDiagnostic(val description: String, val range: TextRange)

    private fun diagnostic(description: String, source: String, line: String, token: String, highlightLength: Int = token.length): MacroDiagnostic {
        val lineOffset = source.indexOf(line)
        assertTrue(lineOffset >= 0, "Fixture line not found: $line")
        val tokenInLineOffset = line.indexOf(token)
        assertTrue(tokenInLineOffset >= 0, "Token '$token' not found on fixture line: $line")
        val tokenOffset = lineOffset + tokenInLineOffset
        return MacroDiagnostic(description, TextRange(tokenOffset, tokenOffset + highlightLength))
    }

    /** Native PSI 的参数顺序诊断以完整参数后的恢复游标表示；它与宏声明检查独立保留。 */
    private fun parserRecoveryDiagnostic(source: String, parameterName: String): MacroDiagnostic {
        val parameterText = "$parameterName: Tokens"
        val cursor = source.indexOf(parameterText) + parameterText.length
        return MacroDiagnostic(
            CangJieParsingBundle.message("parsing.error.parameter.unnamed.after.named"),
            TextRange(cursor, cursor + 1),
        )
    }

    private fun macroErrors(): List<MacroDiagnostic> = myFixture.doHighlighting(HighlightSeverity.ERROR)
        .mapNotNull { info -> info.description?.let { MacroDiagnostic(it, TextRange(info.startOffset, info.endOffset)) } }
        .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }, { it.description }))

    private fun awaitMacroSnapshotRefresh(file: CjFile) {
        val sessionFuture = ApplicationManager.getApplication().executeOnPooledThread(
            Callable {
                project.runReadActionInSmartMode {
                    val module = CaModuleProvider.getModule(project, file, useSiteModule = null) as CaSourceModule
                    LLCfirSessionCache.getInstance(project).getSession(module) as LLCfirResolvableModuleSession
                }
            },
        )
        val session = PlatformTestUtil.waitForFuture(sessionFuture, TimeUnit.SECONDS.toMillis(30))
        val refreshCompletion = MacroSemanticHighlightingRefreshService.getInstance(project)
            .refreshCompletion(session)
        PlatformTestUtil.waitForFuture(refreshCompletion, TimeUnit.SECONDS.toMillis(30))
    }
}
