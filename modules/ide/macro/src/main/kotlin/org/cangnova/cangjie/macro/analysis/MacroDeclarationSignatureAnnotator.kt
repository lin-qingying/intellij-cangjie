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
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjParameter
import org.cangnova.cangjie.psi.psiUtil.nextLeaf

/** 校验宏声明所在包、对外可见性以及编译器支持的 Tokens 函数签名。 */
class MacroDeclarationSignatureAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val declaration = element as? CjMacroDeclaration ?: return
        if (org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService.getInstance(declaration.project).engine ==
            org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine.LSP
        ) {
            return
        }
        val nameIdentifier = declaration.nameIdentifier ?: return
        val name = declaration.name ?: return
        val packageDirective = (declaration.containingFile as? CjFile)?.packageDirective

        if (packageDirective?.isMacroPackage != true) {
            report(
                holder,
                nameIdentifier,
                "macro.declaration.package.required",
                name,
            )
        }

        if (!declaration.hasModifier(CjTokens.PUBLIC_KEYWORD)) {
            declaration.node.findChildByType(CjTokens.MACRO_KEYWORD)?.psi?.let { macroKeyword ->
                report(
                    holder,
                    macroKeyword,
                    "macro.declaration.public.required",
                    name,
                )
            }
        }

        val parameters = declaration.valueParameters
        val parameterList = declaration.valueParameterList
        val parameterCountIsSupported = parameters.size in SUPPORTED_PARAMETER_COUNTS
        val parameterListIsSyntacticallyBroken = parameterList?.let {
            PsiTreeUtil.findChildOfType(it, PsiErrorElement::class.java) != null
        } ?: true
        val reportParameterCount = !parameterCountIsSupported &&
            !parameterListIsSyntacticallyBroken &&
            parameterList?.rightParenthesis != null
        if (reportParameterCount) {
            val countAnchor = when (parameters.size) {
                0 -> parameterList?.rightParenthesis?.nextLeaf(::isSignificantLeaf)
                else -> parameters.firstOrNull()?.let(::macroParameterBegin)
            }
            if (countAnchor != null) {
                report(
                    holder,
                    TextRange(countAnchor.textRange.startOffset, countAnchor.textRange.startOffset + 1),
                    if (parameters.isEmpty()) {
                        "macro.declaration.parameter.empty"
                    } else {
                        "macro.declaration.parameter.too.many"
                    },
                    name,
                )
            }
        }

        if (!reportParameterCount) {
            for (parameter in parameters) {
                val parameterName = parameter.name ?: continue
                val parameterType = parameter.typeReference
                if (parameterType != null && parameterType.text != TOKENS_TYPE) {
                    report(
                        holder,
                        parameterType,
                        "macro.declaration.parameter.type",
                        parameterName,
                        name,
                    )
                }
                if (parameter.isNamed) {
                    val namedMarker = parameter.node.findChildByType(CjTokens.EXCL)?.psi ?: continue
                    report(
                        holder,
                        namedMarker,
                        "macro.declaration.parameter.named",
                        name,
                    )
                }
            }
        }

        val returnType = declaration.typeReference
        if (returnType != null && returnType.text != TOKENS_TYPE) {
            report(
                holder,
                returnType,
                "macro.declaration.return.type",
                name,
            )
        }
    }

    /** 映射 cjc FuncParam.begin：先取最早修饰符，否则取参数名之后的首个语法 token。 */
    private fun macroParameterBegin(parameter: CjParameter): PsiElement? {
        val modifierList = parameter.modifierList
        if (modifierList != null) {
            return firstSignificantLeaf(modifierList)
        }
        return parameter.nameIdentifier?.nextLeaf(::isSignificantLeaf)
    }

    private fun firstSignificantLeaf(element: PsiElement): PsiElement? {
        var leaf = element
        while (leaf.firstChild != null) leaf = leaf.firstChild
        return if (isSignificantLeaf(leaf)) leaf else leaf.nextLeaf(::isSignificantLeaf)
    }

    private fun isSignificantLeaf(element: PsiElement): Boolean = element !is PsiWhiteSpace && element !is PsiComment

    private fun report(
        holder: AnnotationHolder,
        range: PsiElement,
        messageKey: String,
        vararg parameters: Any,
    ) {
        holder.newAnnotation(
            HighlightSeverity.ERROR,
            CangJieMacroBundle.message(messageKey, *parameters),
        ).range(range.textRange).create()
    }

    private fun report(
        holder: AnnotationHolder,
        range: TextRange,
        messageKey: String,
        vararg parameters: Any,
    ) {
        holder.newAnnotation(
            HighlightSeverity.ERROR,
            CangJieMacroBundle.message(messageKey, *parameters),
        ).range(range).create()
    }

    private companion object {
        const val TOKENS_TYPE = "Tokens"
        val SUPPORTED_PARAMETER_COUNTS = 1..2
    }
}
