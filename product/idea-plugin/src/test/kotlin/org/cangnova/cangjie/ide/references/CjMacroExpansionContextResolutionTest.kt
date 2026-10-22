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
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.cangnova.cangjie.macro.engine.EngineProtocol
import org.cangnova.cangjie.macro.engine.MacroExpansionEngine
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
import kotlin.test.assertTrue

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
                val popupSize = panel.preferredSize
                // 与 MacroExpansionStyle.PREFERRED_WIDTH 对齐；测试模块无法访问 internal 常量。
                assertEquals(JBUI.scale(1000), popupSize.width, "展开预览弹窗应使用稳定的可读宽度。")
                assertTrue(popupSize.height <= JBUI.scale(720), "长展开结果不能让弹窗超过高度上限。")

                MacroExpansionPanelLayoutAssertions.assertResponsiveLayout(panel)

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

    fun testExpansionHeaderRemainsContainedForLongNamesWhenResized() {
        val longMacroName = "VeryLongMacroName".repeat(12)
        val longSourceName = "LongSourceFileName" + "WithManySegments".repeat(8)
        val longEngineName = "Macro&<ExpansionEngine>" + "MacroExpansionEngine".repeat(10)
        val sourceFile = myFixture.addFileToProject("$longSourceName.cj", "func host() {}") as CjFile
        val engine = object : MacroExpansionEngine {
            override val id: String = "layout-test-engine"
            override val displayName: String = longEngineName
            override val description: String = "Layout test engine"
            override val executableName: String = "layout-test-engine"
            override val protocol: EngineProtocol = EngineProtocol.FILE
        }
        val panel = MacroExpansionPanel(
            project,
            MacroExpansionResult(
                filePath = sourceFile.virtualFile.path,
                startOffset = 0,
                endOffset = 0,
                expandedText = "func generatedFunction() {}",
                macroName = longMacroName,
                source = MacroExpansionSource.Cache(engine),
            ),
            sourceContext = sourceFile,
        )

        try {
            UIUtil.invokeAndWaitIfNeeded {
                val macroLabel = assertNotNull(findMacroLabel(panel, longMacroName))
                assertEquals(longMacroName, macroLabel.toolTipText)
                val sourceLabel = assertNotNull(findLabelContaining(panel, longEngineName))
                val callSiteLabel = assertNotNull(findLabelContaining(panel, longSourceName))
                MacroExpansionPanelLayoutAssertions.assertResponsiveLayout(panel)
                assertEquals(sourceLabel.text, sourceLabel.accessibleContext.accessibleName)
                val escapedSourceLabel = sourceLabel.text
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                assertTrue(sourceLabel.toolTipText.contains(escapedSourceLabel))
                assertTrue(sourceLabel.toolTipText.contains("Macro&amp;&lt;ExpansionEngine&gt;"))
                assertEquals(1, Regex("<html>").findAll(sourceLabel.toolTipText).count())
                assertEquals(callSiteLabel.text, callSiteLabel.accessibleContext.accessibleName)
                assertTrue(callSiteLabel.toolTipText.contains(callSiteLabel.text))
                assertTrue(macroLabel.toolTipText.contains(longMacroName))
            }
        } finally {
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

    private fun findMacroLabel(component: Component, macroName: String): JBLabel? {
        if (component is JBLabel && component.toolTipText == macroName) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child -> findMacroLabel(child, macroName) }
    }

    private fun findLabelContaining(component: Component, text: String): JBLabel? {
        if (component is JBLabel && component.text.contains(text)) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child -> findLabelContaining(child, text) }
    }
}
