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

package org.cangnova.cangjie.highlighter.visitor

import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.highlighter.analyzers.CangJieAnnotationAndMacroSemanticAnalyzer
import org.cangnova.cangjie.highlighter.analyzers.CangJieFunctionCallSemanticAnalyzer
import org.cangnova.cangjie.highlighter.analyzers.CangJieSemanticAnalyzer
import org.cangnova.cangjie.highlighter.analyzers.CangJieTypeSemanticAnalyzer
import org.cangnova.cangjie.highlighter.analyzers.CangJieVariableReferenceSemanticAnalyzer
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.psi.CjFile

/**
 * 合并后的 K2 风格语义高亮 visitor。
 *
 * 在单次 `analyze(cjFile)` 会话内同时驱动类型、变量引用、函数调用与注解/宏 4 个语义分析器，
 * 避免 `GeneralHighlightingPass` 为同一文件开启 4 层嵌套 `analyze` 会话与 4 次 visitor 分派。
 */
internal class CangJieSemanticHighlightingVisitor : HighlightVisitor {
    private var analyzers: Array<CangJieSemanticAnalyzer>? = null

    override fun suitableForFile(file: PsiFile): Boolean {
        if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return false
        if (file !is CjFile || file.isCompiled) return false
        return HighlightingLevelManager.getInstance(file.project).shouldHighlight(file)
    }

    override fun analyze(
        file: PsiFile,
        updateWholeFile: Boolean,
        holder: HighlightInfoHolder,
        action: Runnable,
    ): Boolean {
        if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return true
        val cjFile = file as? CjFile ?: return true

        analyze(cjFile) {
            try {
                analyzers = arrayOf(
                    CangJieTypeSemanticAnalyzer(holder, this),
                    CangJieVariableReferenceSemanticAnalyzer(holder, this),
                    CangJieFunctionCallSemanticAnalyzer(holder, this),
                    CangJieAnnotationAndMacroSemanticAnalyzer(holder, this),
                )
                action.run()
            } finally {
                analyzers = null
            }
        }

        return true
    }

    override fun visit(element: PsiElement) {
        ProgressManager.checkCanceled()
        val currentAnalyzers = analyzers ?: error("Analyzers for ${this::class.simpleName} are not initialized")
        for (analyzer in currentAnalyzers) {
            element.accept(analyzer)
        }
    }

    override fun clone(): CangJieSemanticHighlightingVisitor = CangJieSemanticHighlightingVisitor()
}
