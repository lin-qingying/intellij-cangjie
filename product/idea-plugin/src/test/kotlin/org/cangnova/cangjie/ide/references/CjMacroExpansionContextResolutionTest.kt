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

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiManager
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.UIUtil
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionSource
import org.cangnova.cangjie.macro.ui.MacroExpansionPanel
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.elementContext
import org.cangnova.cangjie.references.mainReference
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.awt.Component
import java.awt.Container
import javax.swing.JButton
import kotlin.test.assertNotNull
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** 生成预览文件必须继承调用点模块，使其中的仓颉引用能解析回项目源码。 */
class CjMacroExpansionContextResolutionTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testOpenedExpansionEditorResolvesProjectDeclarations() {
        val source = myFixture.addFileToProject(
            "source.cj",
            "func projectFunction() {}\nfunc macroCallSite() { @Build(42) }",
        ) as CjFile
        val declaration = assertNotNull(PsiTreeUtil.findChildrenOfType(source, CjNamedFunction::class.java)
            .singleOrNull { it.name == "projectFunction" })
        val macroCall = assertNotNull(PsiTreeUtil.findChildrenOfType(source, CjMacroExpression::class.java)
            .singleOrNull { it.text == "@Build(42)" })
        val result = MacroExpansionResult(
            filePath = source.virtualFile.path,
            startOffset = macroCall.textRange.startOffset,
            endOffset = macroCall.textRange.endOffset,
            expandedText = "func generatedFunction() { projectFunction() }",
            macroName = "Build",
            source = MacroExpansionSource.Cache(),
        )
        val panel = MacroExpansionPanel(project, result, sourceContext = macroCall)
        var openedFile: com.intellij.openapi.vfs.VirtualFile? = null

        try {
            UIUtil.invokeAndWaitIfNeeded {
                val openButton = assertNotNull(findOpenEditorButton(panel))
                assertSame(CangJieMacroBundle.message("macro.expansion.panel.open.editor"), openButton.text)
                assertNotNull(findButton(panel, "macro.expansion.panel.snapshot.save"))
                assertNotNull(findButton(panel, "macro.expansion.panel.snapshot.compare"))
                assertNotNull(findContributionLegend(panel, "Build", 1))
                openButton.doClick()
                openedFile = FileEditorManager.getInstance(project).openFiles
                    .singleOrNull { it.name == "Build.expanded.cj" }
            }
            val expansionFile = assertNotNull(openedFile)
            val (resolvedTargets, referencesInExpansion) = project.runReadActionInSmartMode {
                val generatedFile = assertNotNull(PsiManager.getInstance(project).findFile(expansionFile) as? CjFile)
                assertSame(macroCall, generatedFile.elementContext)
                val call = assertNotNull(PsiTreeUtil.findChildOfType(generatedFile, CjCallExpression::class.java))
                val reference = assertNotNull(call.calleeExpression as? CjSimpleNameExpression).mainReference
                val targets = reference.multiResolve(false).mapNotNull { it.element as? CjNamedFunction }
                val usages = ReferencesSearch.search(declaration, LocalSearchScope(generatedFile), false).findAll()
                targets to usages
            }
            assertSame(declaration, resolvedTargets.single())
            assertEquals(1, referencesInExpansion.size)
        } finally {
            openedFile?.let { FileEditorManager.getInstance(project).closeFile(it) }
            panel.dispose()
        }
    }

    private fun findOpenEditorButton(component: Component): JButton? {
        if (component is JButton && component.text == CangJieMacroBundle.message("macro.expansion.panel.open.editor")) {
            return component
        }
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::findOpenEditorButton)
    }

    private fun findButton(component: Component, bundleKey: String): JButton? {
        if (component is JButton && component.text == CangJieMacroBundle.message(bundleKey)) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child -> findButton(child, bundleKey) }
    }

    private fun findContributionLegend(component: Component, macroName: String, layer: Int): JBLabel? {
        val expected = CangJieMacroBundle.message("macro.expansion.panel.contribution", macroName, layer)
        if (component is JBLabel && component.text == expected) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child ->
            findContributionLegend(child, macroName, layer)
        }
    }
}
