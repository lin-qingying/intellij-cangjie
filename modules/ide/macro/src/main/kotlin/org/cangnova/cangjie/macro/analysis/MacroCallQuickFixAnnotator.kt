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
import org.cangnova.cangjie.macro.references.isDefinedInSameMacroPackage
import org.cangnova.cangjie.macro.references.CompileMacroPackageIntentionAction
import org.cangnova.cangjie.macro.references.MacroCallQuickFixes
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.references.mainReference

/**
 * 为宏引用错误及未编译宏包接入对应 quick fix。
 *
 * 本 annotator 不重复生成 unresolved 诊断：引用服务负责诊断，静默 annotation 只把宏专属
 * 修复挂到调用名上。索引不可用时等待 smart mode，避免把不完整候选展示为可执行修复。
 */
class MacroCallQuickFixAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val expression = element as? CjMacroExpression ?: return
        if (expression.hasDeclarationInput || DumbService.isDumb(expression.project)) return

        val reference = expression.referenceExpression?.mainReference ?: return
        val declarations = reference.multiResolve(false)
            .mapNotNull { it.element as? CjMacroDeclaration }
            .distinct()
        val fixes = if (declarations.isEmpty()) {
            MacroCallQuickFixes.forUnresolvedCall(expression)
        } else {
            declarations.mapNotNull { declaration ->
                if (declaration.isDefinedInSameMacroPackage(expression.containingCjFile)) {
                    null
                } else {
                    CompileMacroPackageIntentionAction.createIfNeeded(expression, declaration)
                }
            }
        }
        if (fixes.isEmpty()) return

        val range = expression.referenceExpression?.textRange ?: expression.textRange
        val annotation = holder.newSilentAnnotation(HighlightSeverity.INFORMATION).range(range)
        fixes.forEach { annotation.newFix(it).registerFix() }
        annotation.create()
    }
}
