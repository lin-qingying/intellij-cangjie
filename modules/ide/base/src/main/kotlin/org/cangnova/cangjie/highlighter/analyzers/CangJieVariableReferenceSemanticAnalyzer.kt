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

package org.cangnova.cangjie.highlighter.analyzers

import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.codeinsight.highlighting.toHighlightInfoType
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjNameBasicReferenceExpression
import org.cangnova.cangjie.psi.CjNameReferenceExpression
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.CjUserType
import org.cangnova.cangjie.psi.CjValueArgument
import org.cangnova.cangjie.psi.CjValueArgumentName

/** 按引用解析到的 Analysis API 符号为值、属性和枚举构造器使用点着色。 */
internal class CangJieVariableReferenceSemanticAnalyzer(
    holder: HighlightInfoHolder,
    session: CaSession,
) : CangJieSemanticAnalyzer(holder, session) {
    override fun visitSimpleNameExpression(expression: CjSimpleNameExpression) {
        val isNamedArgumentLabel = expression.parent is CjValueArgumentName || expression.isNamedArgumentLabel()
        if (isNamedArgumentLabel) return
        if (expression.parent is CjUserType) return
        if (isDeclarationName(expression)) return
        if (expression !is CjNameReferenceExpression && expression !is CjNameBasicReferenceExpression) return
        val symbol = CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, expression) ?: return
        if (expression.isCallCallee() && !CangJieSemanticHighlightingRules.isValueReferenceSymbol(symbol)) return
        val classification = CangJieSemanticHighlightingRules.classifyReference(symbol) ?: return
        highlightElement(expression, classification.kind.toHighlightInfoType())
        classification.additionalKinds.forEach { kind ->
            highlightElement(expression, kind.toHighlightInfoType())
        }
    }

    private fun isDeclarationName(element: CjSimpleNameExpression): Boolean =
        (element.parent as? org.cangnova.cangjie.psi.CjNamedDeclaration)?.nameIdentifier == element

    private fun CjSimpleNameExpression.isNamedArgumentLabel(): Boolean {
        var ancestor: PsiElement? = parent
        while (ancestor != null && ancestor !is CjValueArgument) {
            ancestor = ancestor.parent
        }
        val argument = ancestor as? CjValueArgument ?: return false
        return (argument.getArgumentName() as? CjValueArgumentName)?.referenceExpression == this
    }

    private fun CjSimpleNameExpression.isCallCallee(): Boolean {
        var ancestor: PsiElement? = parent
        while (ancestor != null) {
            if (ancestor is CjCallExpression &&
                (ancestor.valueArgumentList != null || ancestor.lambdaArguments.isNotEmpty()) &&
                isWithin(ancestor.calleeExpression)
            ) {
                return true
            }
            ancestor = ancestor.parent
        }
        return false
    }

    private fun PsiElement.isWithin(root: PsiElement?): Boolean {
        var current: PsiElement? = this
        while (current != null) {
            if (current === root) return true
            current = current.parent
        }
        return false
    }
}
