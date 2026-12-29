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

import kotlin.test.assertContains
import kotlin.test.assertFalse
import org.cangnova.cangjie.macro.service.MacroCompilationService
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind

/** 验证宏引用 quick fix 经 K2 registrar 进入真实产品 quick-fix 通道（P2 双轨收敛后链路）。 */
class CjMacroCallQuickFixTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMissingImportQuickFixAddsTheOwningMacroPackage() {
        addMacroPackage()
        myFixture.configureByText(
            "consumer.cj",
            "package consumer\nfunc useMacro() { @<caret>Build(42) }",
        )
        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        myFixture.doHighlighting()

        val action = myFixture.findSingleIntention(
            CangJieMacroBundle.message("macro.quickfix.import.package", "macro_pkg"),
        )
        myFixture.launchAction(action)

        assertContains(myFixture.file.text, "import macro_pkg.Build")
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMisspelledMacroQuickFixCorrectsTheNameAndImportsItsPackage() {
        addMacroPackage()
        myFixture.configureByText(
            "consumer.cj",
            "package consumer\nfunc useMacro() { @Buid<caret>(42) }",
        )
        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        myFixture.doHighlighting()

        val action = myFixture.findSingleIntention(
            CangJieMacroBundle.message("macro.quickfix.correct.name.and.import", "Build", "macro_pkg"),
        )
        myFixture.launchAction(action)

        assertContains(myFixture.file.text, "@Build(42)")
        assertContains(myFixture.file.text, "import macro_pkg.Build")
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testUncompiledMacroQuickFixIsAvailableForResolvedCall() {
        val macroPackageFile = addMacroPackage()
        myFixture.configureByText(
            "consumer.cj",
            "package consumer\nimport macro_pkg.*\nfunc useMacro() { @<caret>Build(42) }",
        )
        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        myFixture.doHighlighting()

        val compileService = MacroCompilationService.getInstance(project)
        val shouldOfferCompileFix = compileService.isAvailable() &&
            compileService.needsRecompilation(macroPackageFile.virtualFile)
        val compileFixText = CangJieMacroBundle.message("macro.quickfix.compile.package", "macro_pkg")
        if (shouldOfferCompileFix) {
            myFixture.findSingleIntention(compileFixText)
        } else {
            assertFalse(myFixture.availableIntentions.any { it.text == compileFixText })
        }
    }

    private fun addMacroPackage() =
        myFixture.addFileToProject(
            "macroPackage.cj",
            "macro package macro_pkg\nimport std.ast.*\npublic macro Build(input: Tokens): Tokens { return input }",
        )
}
