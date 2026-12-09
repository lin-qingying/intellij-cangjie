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

import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.openapi.application.ReadAction
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertNull
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService

/** 验证 CFIR 使用 PSI 宏结构树，LSP 模式让原生 documentSymbol 结构视图接管。 */
class CjMacroGeneratedStructureViewTest : CangJieLightCodeInsightFixtureTestCase() {
    fun testMacroStructureViewFactoryDecoratesTheLanguageStructureView() {
        val file = myFixture.configureByText(
            "macroStructureView.cj",
            "package sample\nclass Host { func existing() {} }",
        ) as CjFile

        val factory = assertNotNull(LanguageStructureViewBuilder.INSTANCE.forLanguage(file.language))
        assertEquals(
            "org.cangnova.cangjie.macro.analysis.CjMacroGeneratedStructureViewFactory",
            factory.javaClass.name,
        )

        val builder = assertNotNull(factory.getStructureViewBuilder(file)) as TreeBasedStructureViewBuilder
        val model = builder.createStructureViewModel(myFixture.editor)
        val root = model.root as StructureViewTreeElement
        assertSame(file, root.value)

        val childNames = ReadAction.compute<List<String>, RuntimeException> {
            root.children.map { child ->
                (child as StructureViewTreeElement).presentation.presentableText.orEmpty()
            }
        }
        assertEquals(listOf("Host"), childNames)
    }

    fun testLspModeLeavesStructureViewToNativeDocumentSymbols() {
        val file = myFixture.configureByText("nativeDocumentSymbols.cj", "package sample\nclass Host") as CjFile
        val settings = CangJieSemanticEngineService.getInstance(project)
        settings.select(CangJieSemanticEngine.LSP)

        val factory = assertNotNull(LanguageStructureViewBuilder.INSTANCE.forLanguage(file.language))
        assertNull(factory.getStructureViewBuilder(file))
    }
}
