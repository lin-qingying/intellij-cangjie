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

package org.cangnova.cangjie.macro.references

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjPsiUtil
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.psiUtil.quoteIfNeeded
import org.cangnova.cangjie.references.mainReference

/** 为未导入的可见宏和相近宏名构造调用点 quick fix。 */
internal object MacroCallQuickFixes {

    fun forUnresolvedCall(expression: CjMacroExpression): List<IntentionAction> {
        val file = expression.containingCjFile
        val referenceText = expression.referenceExpression?.text ?: return emptyList()
        if ('.' in referenceText) return emptyList()

        val name = CjMacroReferenceNames.unquote(referenceText)
        if (name.isBlank()) return emptyList()

        val candidates = MacroDeclarationIndex.allVisible(expression.project)
            .filterNot { visible ->
                visible.visibleFqName.parent() == file.packageFqName &&
                    visible.organizationName == file.packageDirective?.organizationName
            }
        val exact = candidates
            .filter { it.visibleFqName.shortName().asString() == name }
            .distinctBy { it.visibleFqName to it.organizationName }

        if (exact.isNotEmpty()) {
            return exact.mapNotNull { visible ->
                val packageName = visible.visibleFqName.parent()
                if (MacroImportEditor.hasEquivalentImport(file, packageName, visible.organizationName, visible.visibleFqName)) {
                    null
                } else {
                    AddMacroPackageImportIntentionAction(
                        expression = expression,
                        macroPackage = packageName,
                        organizationName = visible.organizationName,
                        macroFqName = visible.visibleFqName,
                    )
                }
            }
        }

        val distanceLimit = (name.length / 4).coerceIn(1, MAX_EDIT_DISTANCE)
        return candidates.asSequence()
            .map { visible ->
                visible to editDistance(name.lowercase(), visible.visibleFqName.shortName().asString().lowercase())
            }
            .filter { (visible, distance) ->
                val candidateName = visible.visibleFqName.shortName().asString()
                candidateName != name &&
                    distance in 0..distanceLimit &&
                    kotlin.math.abs(candidateName.length - name.length) <= distanceLimit
            }
            .sortedWith(
                compareBy<Pair<VisibleMacroDeclaration, Int>> { it.second }
                    .thenBy { it.first.visibleFqName.shortName().asString() }
                    .thenBy { it.first.organizationName?.asString().orEmpty() }
                    .thenBy { it.first.visibleFqName.asString() },
            )
            .distinctBy { it.first.visibleFqName to it.first.organizationName }
            .take(MAX_SPELLING_SUGGESTIONS)
            .map { (visible, _) ->
                ChangeMacroNameIntentionAction(expression, name, visible)
            }
            .toList()
    }

    private fun editDistance(left: String, right: String): Int {
        if (left == right) return 0
        if (kotlin.math.abs(left.length - right.length) > MAX_EDIT_DISTANCE) return MAX_EDIT_DISTANCE + 1

        var previous = IntArray(right.length + 1) { it }
        var current = IntArray(right.length + 1)
        for (leftIndex in left.indices) {
            current[0] = leftIndex + 1
            var rowMinimum = current[0]
            for (rightIndex in right.indices) {
                current[rightIndex + 1] = minOf(
                    current[rightIndex] + 1,
                    previous[rightIndex + 1] + 1,
                    previous[rightIndex] + if (left[leftIndex] == right[rightIndex]) 0 else 1,
                )
                rowMinimum = minOf(rowMinimum, current[rightIndex + 1])
            }
            if (rowMinimum > MAX_EDIT_DISTANCE) return MAX_EDIT_DISTANCE + 1
            val swap = previous
            previous = current
            current = swap
        }
        return previous[right.length]
    }

    private const val MAX_EDIT_DISTANCE = 2
    private const val MAX_SPELLING_SUGGESTIONS = 3
}

/** 以未限定宏名为主键，统一处理 PSI 中的反引号标识符。 */
private object CjMacroReferenceNames {
    fun unquote(name: String): String = CjPsiUtil.unquoteIdentifier(name)
}

private class AddMacroPackageImportIntentionAction(
    expression: CjMacroExpression,
    private val macroPackage: FqName,
    private val organizationName: Name?,
    private val macroFqName: FqName,
) : IntentionAction {
    private val expressionPointer = SmartPointerManager.getInstance(expression.project)
        .createSmartPsiElementPointer(expression)
    private val packageLabel = organizationName?.let { "${it.asString()}::${macroPackage.asString()}" }
        ?: macroPackage.asString()

    override fun getText(): String =
        CangJieMacroBundle.message("macro.quickfix.import.package", packageLabel)

    override fun getFamilyName(): String = CangJieMacroBundle.message("macro.quickfix.family")

    override fun startInWriteAction(): Boolean = true

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        val expression = expressionPointer.element ?: return false
        val cjFile = expression.containingFile as? CjFile ?: return false
        return expression.isValid && expression.referenceExpression?.mainReference?.multiResolve(false).orEmpty()
            .none { it.element is org.cangnova.cangjie.psi.CjMacroDeclaration } &&
            !MacroImportEditor.hasEquivalentImport(cjFile, macroPackage, organizationName, macroFqName)
    }

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val expression = expressionPointer.element ?: return
        val cjFile = expression.containingFile as? CjFile ?: return
        MacroImportEditor.addMacroImport(cjFile, macroPackage, organizationName, macroFqName)
    }
}

private class ChangeMacroNameIntentionAction(
    expression: CjMacroExpression,
    private val originalName: String,
    private val visible: VisibleMacroDeclaration,
) : IntentionAction {
    private val expressionPointer = SmartPointerManager.getInstance(expression.project)
        .createSmartPsiElementPointer(expression)
    private val macroName = visible.visibleFqName.shortName().asString()
    private val macroPackage = visible.visibleFqName.parent()
    private val packageLabel = visible.organizationName?.let { "${it.asString()}::${macroPackage.asString()}" }
        ?: macroPackage.asString()

    override fun getText(): String =
        CangJieMacroBundle.message("macro.quickfix.correct.name.and.import", macroName, packageLabel)

    override fun getFamilyName(): String = CangJieMacroBundle.message("macro.quickfix.family")

    override fun startInWriteAction(): Boolean = true

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        val expression = expressionPointer.element ?: return false
        if (!expression.isValid || expression.referenceExpression !is CjSimpleNameExpression ||
            CjMacroReferenceNames.unquote(expression.referenceExpression?.text.orEmpty()) != originalName ||
            expression.referenceExpression?.mainReference?.multiResolve(false).orEmpty()
                .any { it.element is org.cangnova.cangjie.psi.CjMacroDeclaration }
        ) return false

        return MacroDeclarationIndex.allVisible(project).any {
            it.visibleFqName == visible.visibleFqName &&
                it.organizationName == visible.organizationName &&
                it.declaration.isValid
        }
    }

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val expression = expressionPointer.element ?: return
        val cjFile = expression.containingFile as? CjFile ?: return
        val reference = expression.referenceExpression as? CjSimpleNameExpression ?: return
        val identifier = CjPsiFactory(project).createNameIdentifierIfPossible(macroName.quoteIfNeeded()) ?: return
        reference.referencedNameElement.replace(identifier)
        MacroImportEditor.addMacroImport(cjFile, macroPackage, visible.organizationName, visible.visibleFqName)
    }
}
