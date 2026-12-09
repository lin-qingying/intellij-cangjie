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

package org.cangnova.cangjie.lsp

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.platform.lsp.api.customization.LspSemanticTokensSupport
import org.cangnova.cangjie.highlighter.CangJieHighlightingColors

internal class CangJieSemanticTokensSupport : LspSemanticTokensSupport() {
    override val tokenTypes: List<String> = listOf(
        "namespace",
        "type",
        "class",
        "enum",
        "interface",
        "struct",
        "typeParameter",
        "parameter",
        "variable",
        "property",
        "enumMember",
        "event",
        "function",
        "method",
        "macro",
        "keyword",
        "modifier",
        "comment",
        "string",
        "number",
        "regexp",
        "operator",
        "decorator",
        "label",
    )

    override val tokenModifiers: List<String> = listOf(
        "declaration",
        "definition",
        "readonly",
        "static",
        "constructor",
        "deprecated",
        "abstract",
        "async",
        "modification",
        "documentation",
        "defaultLibrary",
        "extension",
        "field",
        "functionValue",
        "basicType",
        "package",
        "mutable",
        "customProperty",
        "typeAlias",
        "annotationAttribute",
        "safeAccess",
        "macroEscape",
    )

/**
     * 使用仓颉语义 token 类型和 IntelliJ 配色键生成高亮映射。
     * 
     * LSP服务器返回的语义标记类型映射:
     * - "comment" -> 注释 (块注释、行注释、文档注释)
     * - "keyword" -> 关键字 (let, var, const, func, class 等)
     * - "string" -> 字符串字面量
     * - "number" -> 数字字面量
     * - "operator" -> 运算符 (+, -, *, / 等)
     * - "type" -> 类型别名定义
     * - "class" -> 以下情况都会返回 class:
     *   - 类型引用 (使用其他类型时)
     *   - 类定义
     *   - 接口定义
     *   - 结构体定义
     *   - 枚举定义
     * - "enum" -> 枚举定义
     * - "interface" -> 接口定义
     * - "struct" -> 结构体定义
     * - "member"/"function" -> 函数/方法声明和调用
     * - "parameter" -> 函数参数
     * - "typeParameter" -> 类型参数
     * - "property" -> 属性定义
     * - "variable" -> 变量定义和使用
     */
    override fun getTextAttributesKey(
        tokenType: String,
        tokenModifiers: List<String>,
    ): TextAttributesKey? = when (tokenType) {
        "namespace" -> CangJieHighlightingColors.PACKAGE_VARIABLE
        "event" -> if ("static" in tokenModifiers) {
            CangJieHighlightingColors.PROPERTY
        } else {
            CangJieHighlightingColors.INSTANCE_PROPERTY
        }
        "modifier" -> CangJieHighlightingColors.KEYWORD
        "regexp" -> CangJieHighlightingColors.STRING
        "label" -> CangJieHighlightingColors.LOCAL_VARIABLE
        "comment" -> CangJieHighlightingColors.BLOCK_COMMENT
        "keyword" -> CangJieHighlightingColors.KEYWORD
        "string" -> CangJieHighlightingColors.STRING
        "number" -> CangJieHighlightingColors.NUMBER
        "operator" -> if ("safeAccess" in tokenModifiers) {
            CangJieHighlightingColors.SAFE_ACCESS
        } else {
            CangJieHighlightingColors.OPERATOR_SIGN
        }
        "decorator" -> CangJieHighlightingColors.ANNOTATION
        "type" -> when {
            "basicType" in tokenModifiers -> CangJieHighlightingColors.BASIC_TYPE_REFERENCE
            "declaration" in tokenModifiers || "typeAlias" in tokenModifiers -> CangJieHighlightingColors.TYPE_ALIAS
            else -> CangJieHighlightingColors.TYPE_REFERENCE
        }
        "class" -> when {
            "constructor" in tokenModifiers -> CangJieHighlightingColors.CLASS_CONSTRUCTOR_CALL
            "abstract" in tokenModifiers -> CangJieHighlightingColors.ABSTRACT_CLASS
            else -> CangJieHighlightingColors.CLASS
        }
        "struct" -> if ("constructor" in tokenModifiers) {
            CangJieHighlightingColors.STRUCT_CONSTRUCTOR_CALL
        } else {
            CangJieHighlightingColors.STRUCT
        }
        "enum" -> CangJieHighlightingColors.ENUM
        "interface" -> CangJieHighlightingColors.INTERFACE
        "typeParameter" -> CangJieHighlightingColors.TYPE_PARAMETER
        "parameter" -> when {
            "annotationAttribute" in tokenModifiers -> CangJieHighlightingColors.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES
            "functionValue" in tokenModifiers -> CangJieHighlightingColors.VARIABLE_AS_FUNCTION_CALL
            else -> CangJieHighlightingColors.PARAMETER
        }
        "property" -> when {
            "functionValue" in tokenModifiers -> CangJieHighlightingColors.VARIABLE_AS_FUNCTION_CALL
            "extension" in tokenModifiers -> CangJieHighlightingColors.EXTENSION_PROPERTY
            "customProperty" in tokenModifiers && "static" in tokenModifiers ->
                CangJieHighlightingColors.STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION
            "customProperty" in tokenModifiers -> CangJieHighlightingColors.INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION
            "static" in tokenModifiers -> CangJieHighlightingColors.PROPERTY
            "mutable" in tokenModifiers -> CangJieHighlightingColors.MUTABLE_PROPERTY
            else -> CangJieHighlightingColors.INSTANCE_PROPERTY
        }

        "variable" -> when {
            "functionValue" in tokenModifiers -> CangJieHighlightingColors.VARIABLE_AS_FUNCTION_CALL
            "field" in tokenModifiers && "static" in tokenModifiers -> CangJieHighlightingColors.STATIC_VARIABLE
            "field" in tokenModifiers -> CangJieHighlightingColors.INSTANCE_VARIABLE
            "package" in tokenModifiers -> CangJieHighlightingColors.PACKAGE_VARIABLE
            "readonly" in tokenModifiers -> CangJieHighlightingColors.LOCAL_VARIABLE
            else -> CangJieHighlightingColors.MUTABLE_VARIABLE
        }

        "enumMember" -> CangJieHighlightingColors.ENUM_CONSTRUCTOR
        "function", "method" -> when {
            "functionValue" in tokenModifiers -> CangJieHighlightingColors.VARIABLE_AS_FUNCTION_CALL
            "extension" in tokenModifiers -> CangJieHighlightingColors.EXTENSION_FUNCTION_CALL
            "package" in tokenModifiers -> CangJieHighlightingColors.PACKAGE_FUNCTION_CALL
            "declaration" in tokenModifiers -> CangJieHighlightingColors.FUNCTION_DECLARATION
            "static" in tokenModifiers -> CangJieHighlightingColors.STATIC_FUNCTION_CALL
            tokenType == "method" -> CangJieHighlightingColors.INSTANCE_FUNCTION_CALL
            else -> CangJieHighlightingColors.FUNCTION_CALL
        }

        "macro" -> when {
            "macroEscape" in tokenModifiers -> CangJieHighlightingColors.MACRO_ESCAPE
            "declaration" in tokenModifiers -> CangJieHighlightingColors.MACRO_DECLARATION
            else -> CangJieHighlightingColors.MACRO_CALL
        }

        else -> super.getTextAttributesKey(tokenType, tokenModifiers)
    }


}
