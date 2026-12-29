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
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.codeinsight.highlighting.toHighlightInfoType
import org.cangnova.cangjie.highlighter.AbstractHighlightingVisitor
import org.cangnova.cangjie.highlighter.BeforeResolveHighlightingExtension
import org.cangnova.cangjie.psi.CjValueArgument
import org.cangnova.cangjie.psi.CjValueArgumentName
import org.cangnova.cangjie.psi.CjAnnotation
import org.cangnova.cangjie.psi.psiUtil.getStrictParentOfType

/** 在解析前按参数名语法着色仓颉命名实参标签。 */
internal class CangJieParameterNamesHighlightingExtension : BeforeResolveHighlightingExtension {
    override fun createVisitor(holder: HighlightInfoHolder): AbstractHighlightingVisitor =
        CangJieParameterNamesSyntaxVisitor(holder)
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
