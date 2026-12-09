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
import org.cangnova.cangjie.analysis.macro.expansion.MacroInvocationSemanticKind
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionService
import org.cangnova.cangjie.psi.CjAnnotation
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjValueArgument
import org.cangnova.cangjie.psi.CjValueArgumentName
import org.cangnova.cangjie.psi.psiUtil.getStrictParentOfType

/** 为唯一解析成功的注解调用、注解实参和宏调用名称着色。 */
internal class CangJieAnnotationAndMacroSemanticAnalyzer(
    holder: HighlightInfoHolder,
    session: CaSession,
) : CangJieSemanticAnalyzer(holder, session) {
    override fun visitElement(element: PsiElement) {
        when (element) {
            is CjAnnotation -> {
                val classification = CangJieSemanticHighlightingRules.classifyAnnotationCall(session, element)
                val name = element.calleeExpression?.constructorReferenceExpression
                if (classification != null && name != null) {
                    highlightElement(name, classification.kind.toHighlightInfoType())
                }
            }

            is CjValueArgument -> {
                val argumentName = element.getArgumentName() as? CjValueArgumentName ?: return
                val classification = if (argumentName.getStrictParentOfType<CjAnnotation>() != null) {
                    CangJieSemanticHighlightingRules.classifyAnnotationAttributeName(session, argumentName) ?: return
                } else {
                    CangJieSemanticHighlightingRules.namedArgument()
                }
                highlightElement(argumentName.referenceExpression, classification.kind.toHighlightInfoType())
            }
        }

        super.visitElement(element)
    }

    override fun visitMacroExpression(expression: CjMacroExpression) {
        val name = expression.referenceExpression?.referencedNameElement
        when (MacroSemanticExpansionService.getInstance(expression.project).invocationKind(expression)) {
            MacroInvocationSemanticKind.MACRO -> {
                if (name != null) {
                    highlightElement(name, CangJieSemanticHighlightingRules.macroCall().kind.toHighlightInfoType())
                }
            }

            MacroInvocationSemanticKind.BUILTIN_ANNOTATION -> {
                val classification = CangJieSemanticHighlightingRules.annotationCall()
                if (name != null) highlightElement(name, classification.kind.toHighlightInfoType())
                CangJieSemanticHighlightingRules.builtinMacroAnnotationAttributeNameElements(expression)
                    .forEach { attributeName ->
                        highlightElement(
                            attributeName,
                            CangJieSemanticHighlightingRules.annotationAttributeName().kind.toHighlightInfoType(),
                        )
                    }
            }

            MacroInvocationSemanticKind.ANNOTATION_CANDIDATE -> {
                val annotation = CangJieSemanticHighlightingRules.classifyMacroAnnotationCall(session, expression)
                if (annotation != null && name != null) {
                    highlightElement(name, annotation.kind.toHighlightInfoType())
                    CangJieSemanticHighlightingRules.macroAnnotationAttributeNameElements(session, expression)
                        .forEach { attributeName ->
                            highlightElement(
                                attributeName,
                                CangJieSemanticHighlightingRules.annotationAttributeName().kind.toHighlightInfoType(),
                            )
                        }
                }
            }

            null -> Unit
        }

        super.visitMacroExpression(expression)
    }
}
