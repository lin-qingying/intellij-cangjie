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
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.highlighter.analyzers.CangJieSemanticAnalyzer
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.psi.CjFile

/**
 * K2 风格的分析后高亮 visitor 基类。
 *
 * Analysis session 只在当前文件的 visit 遍历期间存活；具体 analyzer 不递归，
 * 由 IntelliJ 对 HighlightVisitor 的逐元素回调驱动。
 */
internal abstract class CangJieAbstractSemanticHighlightingVisitor : HighlightVisitor {
    private var analyzer: CangJieSemanticAnalyzer? = null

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
                analyzer = createSemanticAnalyzer(holder, this)
                action.run()
            } finally {
                analyzer = null
            }
        }

        return true
    }

    protected abstract fun createSemanticAnalyzer(
        holder: HighlightInfoHolder,
        session: CaSession,
    ): CangJieSemanticAnalyzer

    override fun visit(element: PsiElement) {
        val currentAnalyzer = analyzer ?: error("Analyzer for ${this::class.simpleName} is not initialized")
        element.accept(currentAnalyzer)
    }

    abstract override fun clone(): CangJieAbstractSemanticHighlightingVisitor
}
