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
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.symbols.CaClassifierSymbol
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.codeinsight.highlighting.toHighlightInfoType
import org.cangnova.cangjie.psi.CjBasicType
import org.cangnova.cangjie.psi.CjConstructorCalleeExpression
import org.cangnova.cangjie.psi.CjOptionType
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.CjTypeElement
import org.cangnova.cangjie.psi.CjTypeReference
import org.cangnova.cangjie.psi.CjUserType
import org.cangnova.cangjie.psi.psiUtil.getStrictParentOfType

/** 通过 Analysis API 的 classifier 符号为类型引用着色。 */
internal class CangJieTypeSemanticAnalyzer(
    holder: HighlightInfoHolder,
    session: CaSession,
) : CangJieSemanticAnalyzer(holder, session) {
    override fun visitBasicType(type: CjBasicType) {
        val classification = CangJieSemanticHighlightingRules.classifyBasicType()
        highlightElement(type, classification.kind.toHighlightInfoType())
    }

    override fun visitUserType(type: CjUserType) {
        val typeReference = type.getStrictParentOfType<CjTypeReference>() ?: return
        // `?T` / `??T` 等语法糖会把内层 `CjUserType` 包装在一到多层 `CjOptionType` 内；
        // 剥离 `CjOptionType` 后直接按 `reference` 解析内层符号，避免解析成外层 `std.core.Option`。
        if (typeReference.typeElement?.unwrapOptionTypes() !== type) return
        val reference = type.referenceExpression ?: return
        if (type.isConstructorCalleeName(reference)) return
        val classifier = CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, reference) as? CaClassifierSymbol
            ?: return
        highlightClassifier(reference, classifier)
    }

    private fun CjTypeElement.unwrapOptionTypes(): CjTypeElement {
        var current: CjTypeElement = this
        while (current is CjOptionType) {
            current = current.getInnerType() ?: break
        }
        return current
    }

    private fun highlightClassifier(element: com.intellij.psi.PsiElement, classifier: CaClassifierSymbol) {
        val classification = CangJieSemanticHighlightingRules.classifyClassifier(classifier) ?: return
        highlightElement(element, classification.kind.toHighlightInfoType())
    }

    private fun CjUserType.isConstructorCalleeName(reference: CjSimpleNameExpression): Boolean {
        var ancestor = parent
        while (ancestor != null && ancestor !is CjConstructorCalleeExpression) {
            if (ancestor is org.cangnova.cangjie.psi.CjBlockExpression ||
                ancestor is org.cangnova.cangjie.psi.CjDeclaration ||
                ancestor is org.cangnova.cangjie.psi.CjFile
            ) {
                return false
            }
            ancestor = ancestor.parent
        }
        val constructorCallee = ancestor as? CjConstructorCalleeExpression ?: return false
        return constructorCallee.constructorReferenceExpression == reference
    }
}
