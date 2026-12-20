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
import org.cangnova.cangjie.macro.references.isDefinedInSameMacroPackage
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.references.mainReference

/** 按编译器规则禁止宏定义包同时包含对该宏的调用，并保留调用到定义的导航。 */
class MacroPackageConstraintAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val expression = element as? CjMacroExpression ?: return
        if (org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService.getInstance(expression.project).engine ==
            org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine.LSP
        ) {
            return
        }
        if (expression.hasDeclarationInput || DumbService.isDumb(expression.project)) return

        val declarations = expression.referenceExpression?.mainReference?.multiResolve(false)
            .orEmpty()
            .mapNotNull { it.element as? CjMacroDeclaration }
            .distinct()
            .filter { it.isDefinedInSameMacroPackage(expression.containingCjFile) }
        if (declarations.isEmpty()) return

        val macroName = declarations.first().name ?: expression.shortName?.asString().orEmpty()
        val range = expression.referenceExpression?.textRange ?: expression.textRange
        holder.newAnnotation(
            HighlightSeverity.ERROR,
            CangJieMacroBundle.message("macro.call.same.package", macroName),
        ).range(range).create()
    }
}
