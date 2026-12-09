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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.highlighter


import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.psi.*
import org.cangnova.cangjie.lexer.cdoc.parser.CDocKnownTag
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocLink
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocTag
import org.cangnova.cangjie.codeinsight.highlighting.CangJieHighlightingStructuralRules
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.codeinsight.highlighting.toHighlightInfoType
import com.intellij.codeHighlighting.RainbowHighlighter
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.psi.PsiElement

/**
 * 语法高亮访问器 - 在符号解析之前进行高亮处理
 * Syntax Highlighting Visitor - Handles highlighting before symbol resolution
 *
 * 这个访问器负责在符号解析阶段之前对代码元素进行初步的语法高亮处理。主要功能包括：
 * This visitor is responsible for initial syntax highlighting of code elements before the symbol resolution phase. Main features include:
 *
 * 1. 处理文档链接高亮 (Handles documentation link highlighting)
 * 2. 处理软关键字高亮 (Processes soft keyword highlighting)
 * 3. 处理标签和表达式高亮 (Handles label and expression highlighting)
 * 4. 处理类型参数高亮 (Processes type parameter highlighting)
 * 5. 处理函数声明高亮 (Handles function declaration highlighting)
 *
 * 该访问器作为语法高亮系统的第一道处理环节，主要关注那些不需要符号解析就能确定的语法元素。
 * This visitor serves as the first stage of the syntax highlighting system, focusing on syntactic elements
 * that can be determined without symbol resolution.
 */

class BeforeResolveHighlightingVisitor(holder: HighlightInfoHolder) : AbstractHighlightingVisitor(holder) {
    override fun visitElement(element: PsiElement) {
        val elementType = element.node.elementType
        val attributes = when {
            CangJieSemanticHighlightingRules.isSafeAccessToken(element) ->
                CangJieHighlightInfoTypeSemanticNames.SAFE_ACCESS

            element is CDocLink && !willApplyRainbowHighlight(element) -> CangJieHighlightInfoTypeSemanticNames.CDOC_LINK

            elementType in CjTokens.SOFT_KEYWORDS -> {
                when (elementType) {
//                    in CjTokens.MODIFIER_KEYWORDS -> CangJieHighlightInfoTypeSemanticNames.BUILTIN_ANNOTATION
//                    in CjTokens.BASICTYPES -> CangJieHighlightInfoTypeSemanticNames.BUILTIN_ANNOTATION
                    else -> CangJieHighlightInfoTypeSemanticNames.KEYWORD
                }
            }

            else -> return
        }

        highlightName(element, attributes)
    }

    private fun willApplyRainbowHighlight(element: CDocLink): Boolean {
        if (!RainbowHighlighter.isRainbowEnabledWithInheritance(
                EditorColorsManager.getInstance().globalScheme,
                CangJieLanguage
            )
        ) {
            return false
        }

        return (element.parent as? CDocTag)?.knownTag == CDocKnownTag.PARAM
    }


    override fun visitTypeParameter(parameter: CjTypeParameter) {
        highlightNamedDeclaration(parameter, CangJieHighlightingStructuralRules.highlightInfoTypeForTypeDeclaration(parameter)!!)
        super.visitTypeParameter(parameter)
    }

    override fun visitNamedFunction(function: CjNamedFunction) {
        highlightNamedDeclaration(function, CangJieHighlightingStructuralRules.highlightInfoTypeForFunction(function)!!)
        super.visitNamedFunction(function)
    }

    /** 宏声明名可以在解析前由 PSI 语法形态确定。 */
    override fun visitMacroDeclaration(function: CjMacroDeclaration) {
        val classification = CangJieSemanticHighlightingRules.macroDeclaration()
        function.nameIdentifier?.let { highlightName(it, classification.kind.toHighlightInfoType()) }
        super.visitMacroDeclaration(function)
    }

    /** Lambda 左括号与 `=>` 具有独立于普通括号/箭头的可编辑样式。 */
    override fun visitLambdaExpression(expression: CjLambdaExpression) {
        val attributes = CangJieHighlightInfoTypeSemanticNames.FUNCTION_LITERAL_BRACES_AND_ARROW
        val literal = expression.functionLiteral
        highlightName(literal.lBrace, attributes)
        literal.rBrace?.let { highlightName(it, attributes) }
        literal.node.findChildByType(CjTokens.DOUBLE_ARROW)?.psi?.let { highlightName(it, attributes) }
        super.visitLambdaExpression(expression)
    }

    /** Tokens 转义只在宏输入的 PSI token 容器中启用专属样式。 */
    override fun visitMacroExpression(expression: CjMacroExpression) {
        CangJieSemanticHighlightingRules.macroEscapeTokenElements(expression).forEach { token ->
            highlightName(token, CangJieHighlightInfoTypeSemanticNames.MACRO_ESCAPE)
        }
        super.visitMacroExpression(expression)
    }

    override fun visitEnum(cenum: CjEnum) {
        highlightNamedDeclaration(cenum, CangJieHighlightInfoTypeSemanticNames.ENUM)
        super.visitEnum(cenum)
    }

    override fun visitEnumConstructor(enumEntry: CjEnumConstructor) {
 
        enumEntry.nameIdentifier?.let { highlightName(it, CangJieHighlightInfoTypeSemanticNames.ENUM_CONSTRUCTOR) }

        super.visitEnumConstructor(enumEntry)
    }

    override fun visitVariable(variable: CjVariable<*>) {
        highlightVariableDeclarationWithMutability(variable)
        super.visitVariable(variable)
    }

    override fun visitPatternVariable(variable: CjPatternVariable) {
        highlightVariableDeclarationWithMutability(variable)
        super.visitPatternVariable(variable)
    }

    override fun visitFieldVariable(field: CjFieldVariable) {
        highlightVariableDeclarationWithMutability(field)
        super.visitFieldVariable(field)
    }

    override fun visitProperty(property: CjProperty) {
        val attributes = CangJieHighlightingStructuralRules.highlightInfoTypeForPropertyDeclaration(property)
        if (attributes != null) {
            highlightNamedDeclaration(property, attributes)
            if (property.isVar) {
                highlightNamedDeclaration(property, CangJieHighlightInfoTypeSemanticNames.MUTABLE_PROPERTY)
            }
        }
        super.visitProperty(property)
    }

    override fun visitParameter(parameter: CjParameter) {
        highlightNamedDeclaration(parameter, CangJieHighlightingStructuralRules.highlightInfoTypeForParameterDeclaration(parameter))
        if (parameter.letOrVarKeyword != null && parameter.isMutable) {
            highlightNamedDeclaration(parameter, CangJieHighlightInfoTypeSemanticNames.MUTABLE_PROPERTY)
        }
        super.visitParameter(parameter)
    }

    override fun visitTypeAlias(typeAlias: CjTypeAlias) {
        highlightNamedDeclaration(typeAlias, CangJieHighlightingStructuralRules.highlightInfoTypeForTypeDeclaration(typeAlias)!!)

        super.visitTypeAlias(typeAlias)
    }

    override fun visitClass(cclass: CjClass) {
        highlightNamedDeclaration(cclass, CangJieHighlightingStructuralRules.highlightInfoTypeForClass(cclass))
        super.visitClass(cclass)
    }

    override fun visitStruct(cstruct: CjStruct) {
        highlightNamedDeclaration(cstruct, CangJieHighlightingStructuralRules.highlightInfoTypeForClass(cstruct))
        super.visitStruct(cstruct)
    }

    override fun visitInterface(cinterface: CjInterface) {
        highlightNamedDeclaration(cinterface, CangJieHighlightingStructuralRules.highlightInfoTypeForClass(cinterface))
        super.visitInterface(cinterface)
    }

    private fun highlightVariableDeclarationWithMutability(variable: CjVariable<*>) {
        highlightVariableDeclaration(variable, CangJieHighlightingStructuralRules.highlightInfoTypeForVariableDeclaration(variable))
        if (variable.isVar) {
            highlightVariableDeclaration(variable, CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE)
        }
    }
}
