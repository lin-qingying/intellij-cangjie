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
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.openapi.util.TextRange
import org.cangnova.cangjie.cfir.builder.macro.MacroExpressionHeadScanner
import org.cangnova.cangjie.macro.references.resolveMacroDeclarations
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjFunction
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjQualifiedExpression
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.CjStringTemplateExpression
import org.cangnova.cangjie.idea.references.CjReference
import org.cangnova.cangjie.references.mainReference

/**
 * 为宏调用展示由宏定义显式声明的嵌套上下文约束与消息接收关系。
 *
 * 仓颉编译器在宏执行期间检查 `assertParentContext`，因此这里仅展示可静态确认的
 * 字符串实参，不把条件分支或尚未执行的约束误报为编译错误。
 */
class MacroContextAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val expression = element as? CjMacroExpression ?: return
        if (org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService.getInstance(expression.project).engine ==
            org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine.LSP
        ) {
            return
        }
        if (DumbService.isDumb(expression.project)) return

        val expectedArity = if (expression.attr == null) PLAIN_MACRO_ARITY else ATTRIBUTE_MACRO_ARITY
        val declarations = expression.referenceExpression?.mainReference
            ?.multiResolve(false)
            ?.mapNotNull { it.element as? CjMacroDeclaration }
            ?.filter { it.valueParameters.size == expectedArity }
            ?.distinct()
            .orEmpty()
        val contract = declarations
            .map(::contextContract)
            .distinct()
            .singleOrNull()
            ?: return

        val range = expression.referenceExpression?.textRange ?: expression.textRange
        annotateContract(contract, range, holder)

        // parser 将嵌套宏保留为 Tokens；按共享 lexer 采集调用头，继续走正式宏名字解析。
        for (payload in listOfNotNull(expression.input?.quoteTokens, expression.attr?.quoteTokens)) {
            for (head in MacroExpressionHeadScanner.scanPayload(payload.text, payload.textRange.startOffset)) {
                val expectedNestedArity = if (head.attrRange == null) PLAIN_MACRO_ARITY else ATTRIBUTE_MACRO_ARITY
                val nestedContract = resolveMacroDeclarations(expression.containingCjFile, head.rawName)
                    .filter { it.valueParameters.size == expectedNestedArity }
                    .map(::contextContract).distinct().singleOrNull() ?: continue
                annotateContract(nestedContract, TextRange(head.nameRange.startOffset, head.nameRange.endOffset), holder)
            }
        }
    }

    private fun annotateContract(contract: MacroContextContract, range: TextRange, holder: AnnotationHolder) {
        contract.parentMacroNames.sorted().forEach { parentName ->
            holder.newAnnotation(
                HighlightSeverity.INFORMATION,
                CangJieMacroBundle.message("macro.context.parent.check", parentName),
            ).range(range).create()
        }
        contract.childMacroNames.sorted().forEach { childName ->
            holder.newAnnotation(
                HighlightSeverity.INFORMATION,
                CangJieMacroBundle.message("macro.context.child.messages", childName),
            ).range(range).create()
        }
    }

    private fun contextContract(declaration: CjMacroDeclaration): MacroContextContract {
        val body = declaration.bodyExpression ?: return MacroContextContract.EMPTY
        val calls = PsiTreeUtil.findChildrenOfType(body, CjCallExpression::class.java)
        return MacroContextContract(
            parentMacroNames = calls
                .asSequence()
                .filter { it.resolvedFunctionName() == ASSERT_PARENT_CONTEXT }
                .mapNotNull(::literalStringArgument)
                .toSet(),
            childMacroNames = calls
                .asSequence()
                .filter { it.resolvedFunctionName() == GET_CHILD_MESSAGES }
                .mapNotNull(::literalStringArgument)
                .toSet(),
        )
    }

    private fun CjCallExpression.resolvedFunctionName(): String? {
        val callee = when (val expression = calleeExpression) {
            is CjSimpleNameExpression -> expression
            is CjQualifiedExpression -> expression.selectorExpression as? CjSimpleNameExpression
            else -> null
        } ?: return null
        val reference = callee.references.filterIsInstance<CjReference>().singleOrNull() ?: return null
        return reference.multiResolve(false)
        ?.mapNotNull { (it.element as? CjFunction)?.fqName?.asString() }
        ?.distinct()
        ?.singleOrNull()
    }

    private fun literalStringArgument(call: CjCallExpression): String? {
        val argument = call.valueArguments.firstOrNull()?.getArgumentExpression() as? CjStringTemplateExpression
            ?: return null
        if (argument.hasInterpolation() || argument.isRawString || argument.isMultiLine) return null
        return argument.stringContent.takeIf(String::isNotEmpty)
    }

    private data class MacroContextContract(
        val parentMacroNames: Set<String>,
        val childMacroNames: Set<String>,
    ) {
        companion object {
            val EMPTY = MacroContextContract(emptySet(), emptySet())
        }
    }

    private companion object {
        const val PLAIN_MACRO_ARITY = 1
        const val ATTRIBUTE_MACRO_ARITY = 2
        const val ASSERT_PARENT_CONTEXT = "std.ast.assertParentContext"
        const val GET_CHILD_MESSAGES = "std.ast.getChildMessages"
    }
}
