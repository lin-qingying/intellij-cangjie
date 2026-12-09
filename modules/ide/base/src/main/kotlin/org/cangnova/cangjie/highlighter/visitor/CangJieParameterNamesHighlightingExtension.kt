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

import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.codeinsight.highlighting.toHighlightInfoType
import org.cangnova.cangjie.highlighter.AbstractHighlightingVisitor
import org.cangnova.cangjie.highlighter.BeforeResolveHighlightingExtension
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjValueArgument
import org.cangnova.cangjie.psi.CjValueArgumentName
import org.cangnova.cangjie.psi.CjAnnotation
import org.cangnova.cangjie.psi.psiUtil.getStrictParentOfType

/** 在解析前按参数名语法着色仓颉命名实参标签。 */
internal class CangJieParameterNamesHighlightingExtension : BeforeResolveHighlightingExtension {
    override fun createVisitor(holder: HighlightInfoHolder): AbstractHighlightingVisitor =
        CangJieParameterNamesSyntaxVisitor(holder)
}

/** 在常规 daemon highlighting 中为纯语法命名实参提供同一高亮，避免依赖编辑器 pass 调度。 */
internal class CangJieParameterNamesHighlightingVisitor : HighlightVisitor {
    private var syntaxVisitor: CangJieParameterNamesSyntaxVisitor? = null

    override fun suitableForFile(file: PsiFile): Boolean {
        if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return false
        if (file !is CjFile || file.isCompiled) return false
        return HighlightingLevelManager.getInstance(file.project).shouldHighlight(file)
    }

    override fun analyze(file: PsiFile, updateWholeFile: Boolean, holder: HighlightInfoHolder, action: Runnable): Boolean {
        if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return true
        if (file !is CjFile) return true
        try {
            syntaxVisitor = CangJieParameterNamesSyntaxVisitor(holder)
            action.run()
        } finally {
            syntaxVisitor = null
        }
        return true
    }

    override fun visit(element: PsiElement) {
        val currentVisitor = checkNotNull(syntaxVisitor) {
            "Parameter-name highlighter must be initialized by analyze() before traversal."
        }
        element.accept(currentVisitor)
    }

    override fun clone(): HighlightVisitor = CangJieParameterNamesHighlightingVisitor()
}

private class CangJieParameterNamesSyntaxVisitor(holder: HighlightInfoHolder) : AbstractHighlightingVisitor(holder) {
    override fun visitElement(element: PsiElement) {
        val argument = element as? CjValueArgument ?: return
        val argumentName = argument.getArgumentName() as? CjValueArgumentName ?: return
        if (argument.getStrictParentOfType<CjAnnotation>() != null) return
        val classification = CangJieSemanticHighlightingRules.namedArgument()
        highlightName(argumentName.referenceExpression, classification.kind.toHighlightInfoType())
    }
}
