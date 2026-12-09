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
import org.cangnova.cangjie.analysis.api.resolution.CaCall
import org.cangnova.cangjie.analysis.api.symbols.CaConstructorSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaFunctionSymbol
import org.cangnova.cangjie.analysis.api.resolution.successfulCallOrNull
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.codeinsight.highlighting.toHighlightInfoType
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjBinaryExpression
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjConstructorCalleeExpression
import org.cangnova.cangjie.psi.CjAnnotation
import org.cangnova.cangjie.psi.CjExpression
import org.cangnova.cangjie.psi.CjLambdaExpression
import org.cangnova.cangjie.psi.CjQualifiedExpression
import org.cangnova.cangjie.psi.CjSuperTypeCallEntry
import org.cangnova.cangjie.psi.CjUserType

/** 按成功调用结果区分函数、构造器、扩展函数和函数值调用。 */
internal class CangJieFunctionCallSemanticAnalyzer(
    holder: HighlightInfoHolder,
    session: CaSession,
) : CangJieSemanticAnalyzer(holder, session) {
    override fun visitCallExpression(expression: CjCallExpression) {
        val callee = expression.calleeExpression ?: return
        if (callee is CjLambdaExpression || callee is CjCallExpression || callee is CjConstructorCalleeExpression) return
        val nameElement = callee.callNameElement() ?: return
        highlightSuccessfulCall(expression, nameElement)
    }

    override fun visitElement(element: PsiElement) {
        val expression = element as? CjConstructorCalleeExpression ?: return
        if (expression.parent is CjSuperTypeCallEntry || expression.parent is CjAnnotation) return
        val symbol = CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, expression) as? CaConstructorSymbol
            ?: return
        val name = expression.constructorReferenceExpression ?: return
        highlightClassification(name, CangJieSemanticHighlightingRules.classifyConstructor(session, symbol))
    }

    override fun visitBinaryExpression(expression: CjBinaryExpression) {
        val operationReference = expression.operationReference
        if (operationReference.operationSignTokenType == CjTokens.EQ) return
        val function = CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, expression) as? CaFunctionSymbol
            ?: return
        val classification = CangJieSemanticHighlightingRules.classifyFunction(function) ?: return
        highlightClassification(operationReference, classification)
    }

    override fun visitSuperTypeCallEntry(entry: CjSuperTypeCallEntry) {
        val typeElement = entry.calleeExpression.typeReference?.typeElement as? CjUserType
        val reference = typeElement?.referenceExpression
        val constructor = CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, entry) as? CaConstructorSymbol
            ?: return
        if (reference != null) {
            highlightClassification(reference, CangJieSemanticHighlightingRules.classifyConstructor(session, constructor))
        }
    }

    private fun highlightSuccessfulCall(callExpression: CjElement, target: PsiElement) {
        val call = with(session) {
            callExpression.resolveToCall()?.successfulCallOrNull<CaCall>()
        } ?: return

        val classification = CangJieSemanticHighlightingRules.classifyCall(session, call) ?: return
        highlightClassification(target, classification)
    }

    private fun highlightClassification(
        target: PsiElement,
        classification: org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlighting,
    ) {
        highlightElement(target, classification.kind.toHighlightInfoType())
        classification.additionalKinds.forEach { kind ->
            highlightElement(target, kind.toHighlightInfoType())
        }
    }

    private fun CjExpression.callNameElement(): PsiElement? = when (this) {
        is CjConstructorCalleeExpression -> constructorReferenceExpression
        is CjQualifiedExpression -> selectorExpression?.callNameElement()
        is CjCallExpression -> calleeExpression?.callNameElement()
        else -> this
    }
}
