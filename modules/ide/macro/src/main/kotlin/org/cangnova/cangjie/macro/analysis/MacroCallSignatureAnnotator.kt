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

package org.cangnova.cangjie.macro.analysis

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.references.mainReference

/**
 * 检查宏调用使用的 Tokens 参数形态是否与可解析宏声明的签名一致。
 *
 * 仓颉宏的单个 Tokens 参数对应 @Macro(...)；两个 Tokens 参数对应
 * @Macro[attributes](...)。这里只消费 PSI 引用解析结果，不自行搜索或推断宏声明。
 */
class MacroCallSignatureAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val expression = element as? CjMacroExpression ?: return
        if (org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService.getInstance(expression.project).engine ==
            org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine.LSP
        ) {
            return
        }
        if (DumbService.isDumb(expression.project)) return

        val declarations = expression.referenceExpression?.mainReference
            ?.multiResolve(false)
            ?.mapNotNull { it.element as? CjMacroDeclaration }
            ?.distinct()
            .orEmpty()
        val arity = declarations.map { it.valueParameters.size }.distinct().singleOrNull() ?: return
        if (arity !in SUPPORTED_TOKENS_ARITIES) return

        val hasAttributeTokens = expression.attr != null
        if (hasAttributeTokens == (arity == ATTRIBUTE_MACRO_ARITY)) return

        val messageKey = if (arity == ATTRIBUTE_MACRO_ARITY) {
            "macro.call.signature.attribute.required"
        } else {
            "macro.call.signature.attribute.unexpected"
        }
        val range = expression.referenceExpression?.textRange ?: expression.textRange
        holder.newAnnotation(
            HighlightSeverity.ERROR,
            CangJieMacroBundle.message(messageKey, expression.shortName?.asString().orEmpty()),
        ).range(range).create()
    }

    private companion object {
        const val ATTRIBUTE_MACRO_ARITY = 2
        val SUPPORTED_TOKENS_ARITIES = 1..ATTRIBUTE_MACRO_ARITY
    }
}
