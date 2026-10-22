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
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.macro.analysis.MacroSemanticHighlightingRefreshService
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
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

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
        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        val expression = assertNotNull(PsiTreeUtil.findChildOfType(myFixture.file, CjMacroExpression::class.java))
        val declaration = assertNotNull(PsiTreeUtil.findChildOfType(myFixture.file, CjMacroDeclaration::class.java))

        assertSame(declaration, assertNotNull(expression.referenceExpression?.mainReference).resolve())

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
        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        val expression = assertNotNull(PsiTreeUtil.findChildOfType(myFixture.file, CjMacroExpression::class.java))
        val declaration = assertNotNull(PsiTreeUtil.findChildOfType(declarationFile, CjMacroDeclaration::class.java))

        assertSame(declaration, assertNotNull(expression.referenceExpression?.mainReference).resolve())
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
        awaitMacroSnapshotRefresh(consumer)
        val expression = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjMacroExpression::class.java))
        val declaration = assertNotNull(PsiTreeUtil.findChildOfType(sourceMacro, CjMacroDeclaration::class.java))

        assertSame(declaration, assertNotNull(expression.referenceExpression?.mainReference).resolve())

        myFixture.configureFromExistingVirtualFile(consumer.virtualFile)
        assertTrue(
            myFixture.doHighlighting(HighlightSeverity.ERROR)
                .none { it.description == CangJieMacroBundle.message("macro.call.same.package", "Build") },
        )
    }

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
