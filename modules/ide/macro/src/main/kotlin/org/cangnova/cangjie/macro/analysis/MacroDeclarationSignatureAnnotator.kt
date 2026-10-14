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
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration

/** 校验宏声明所在包、对外可见性以及编译器支持的 Tokens 函数签名。 */
class MacroDeclarationSignatureAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val declaration = element as? CjMacroDeclaration ?: return
        val name = declaration.name ?: "<unnamed>"
        val packageDirective = (declaration.containingFile as? CjFile)?.packageDirective

        if (packageDirective?.isMacroPackage != true) {
            report(
                holder,
                declaration.nameIdentifier ?: declaration,
                "macro.declaration.package.required",
                name,
            )
        }

        if (!declaration.hasModifier(CjTokens.PUBLIC_KEYWORD)) {
            report(
                holder,
                declaration.nameIdentifier ?: declaration,
                "macro.declaration.public.required",
                name,
            )
        }

        val parameters = declaration.valueParameters
        if (parameters.size !in SUPPORTED_PARAMETER_COUNTS) {
            report(
                holder,
                declaration.valueParameterList ?: declaration,
                "macro.declaration.parameter.count",
                name,
            )
        }

        for (parameter in parameters) {
            if (parameter.typeReference?.text != TOKENS_TYPE) {
                report(
                    holder,
                    parameter.typeReference ?: parameter,
                    "macro.declaration.parameter.type",
                    parameter.name ?: "?",
                    name,
                )
            }
            if (parameter.isNamed) {
                report(
                    holder,
                    parameter.nameIdentifier ?: parameter,
                    "macro.declaration.parameter.named",
                    name,
                )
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

    private companion object {
        const val TOKENS_TYPE = "Tokens"
        val SUPPORTED_PARAMETER_COUNTS = 1..2
    }
}
