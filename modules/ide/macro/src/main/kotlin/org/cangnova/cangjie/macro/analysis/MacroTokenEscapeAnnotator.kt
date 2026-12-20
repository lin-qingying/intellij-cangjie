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

import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.psi.PsiElement
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import org.cangnova.cangjie.codeinsight.highlighting.CangJieHighlightingColors
import org.cangnova.cangjie.lexer.CjTokens.ESCAPE_AT
import org.cangnova.cangjie.lexer.CjTokens.ESCAPE_LBRACKET
import org.cangnova.cangjie.lexer.CjTokens.ESCAPE_LPAR
import org.cangnova.cangjie.lexer.CjTokens.ESCAPE_RBRACKET
import org.cangnova.cangjie.lexer.CjTokens.ESCAPE_RPAR
import org.cangnova.cangjie.psi.CjMacroAttr
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjMacroInput

/**
 * 仅为当前 Tokens 输入形态允许的转义添加高亮，普通代码及非法宏转义保持错误/中性显示。
 */
class MacroTokenEscapeAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val tokenType = element.node?.elementType ?: return
        if (tokenType !in ALL_MACRO_ESCAPES) return
        if (org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService.getInstance(element.project).engine ==
            org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine.LSP
        ) {
            return
        }
        if (!isLegalEscapeInMacroInput(element, tokenType)) return

        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(element.textRange)
            .textAttributes(CangJieHighlightingColors.MACRO_ESCAPE)
            .create()
    }

    private fun isLegalEscapeInMacroInput(element: PsiElement, tokenType: IElementType): Boolean {
        var ancestor = element.parent
        while (ancestor != null && ancestor !is CjMacroExpression) {
            when (ancestor) {
                is CjMacroInput -> {
                    val macroExpression = ancestor.parent as? CjMacroExpression ?: return false
                    return !macroExpression.hasDeclarationInput && tokenType in PLAIN_MACRO_ESCAPES
                }
                is CjMacroAttr -> return tokenType in ATTRIBUTE_MACRO_ESCAPES
            }
            ancestor = ancestor.parent
        }
        return false
    }

    private companion object {
        val PLAIN_MACRO_ESCAPES = TokenSet.create(ESCAPE_LPAR, ESCAPE_RPAR, ESCAPE_AT)
        val ATTRIBUTE_MACRO_ESCAPES = TokenSet.create(ESCAPE_LBRACKET, ESCAPE_RBRACKET, ESCAPE_AT)
        val ALL_MACRO_ESCAPES = TokenSet.orSet(PLAIN_MACRO_ESCAPES, ATTRIBUTE_MACRO_ESCAPES)
    }
}
