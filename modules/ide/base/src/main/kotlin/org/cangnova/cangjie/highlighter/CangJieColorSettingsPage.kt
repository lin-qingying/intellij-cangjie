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

import org.cangnova.cangjie.icon.CangJieIcons
import org.cangnova.cangjie.lang.CangJieLanguage
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.openapi.options.colors.RainbowColorSettingsPage
import com.intellij.openapi.util.NlsSafe
import kotlin.reflect.KVisibility
import kotlin.reflect.full.memberProperties

class CangJieColorSettingsPage : ColorSettingsPage, RainbowColorSettingsPage {
    override fun getLanguage() = CangJieLanguage
    override fun getIcon() = CangJieIcons.CANGJIE
    override fun getHighlighter(): SyntaxHighlighter = CangJieHighlighter()

    override fun getDemoText(): String {
        return """<BLOCK_COMMENT>/* 块注释 Block comment */</BLOCK_COMMENT>
<LINE_COMMENT>// 宏声明预览：demo_macros.cj，与下方调用方分属不同文件</LINE_COMMENT>
<KEYWORD>macro</KEYWORD> <KEYWORD>package</KEYWORD> org<DOUBLE_COLON>::</DOUBLE_COLON>demo_macros
<KEYWORD>import</KEYWORD> std<DOT>.</DOT>ast.*
<KEYWORD>public</KEYWORD> <KEYWORD>macro</KEYWORD> <MACRO_DECLARATION>Identity</MACRO_DECLARATION><PARENTHESIS>(</PARENTHESIS><PARAMETER>input</PARAMETER><COLON>:</COLON> <USER_TYPE_REFERENCE>Tokens</USER_TYPE_REFERENCE><PARENTHESIS>)</PARENTHESIS><COLON>:</COLON> <USER_TYPE_REFERENCE>Tokens</USER_TYPE_REFERENCE> {
    <KEYWORD>return</KEYWORD> <PARAMETER>input</PARAMETER>
}
<KEYWORD>public</KEYWORD> <KEYWORD>macro</KEYWORD> <MACRO_DECLARATION>EscapedAt</MACRO_DECLARATION>(<PARAMETER>input</PARAMETER>: <USER_TYPE_REFERENCE>Tokens</USER_TYPE_REFERENCE>): <USER_TYPE_REFERENCE>Tokens</USER_TYPE_REFERENCE> {
    <KEYWORD>return</KEYWORD> <QUOTE_KEYWORD>quote</QUOTE_KEYWORD>(1)
}

// 调用方预览：demo.cj
<KEYWORD>package</KEYWORD> org<DOUBLE_COLON>::</DOUBLE_COLON>demo

<LINE_COMMENT>// 行注释 Line comment</LINE_COMMENT>
<KEYWORD>import</KEYWORD> org<DOUBLE_COLON>::</DOUBLE_COLON>demo_macros.*
<KEYWORD>import</KEYWORD> std.<BRACES>{</BRACES>io.*,<COMMA>,</COMMA> math.*<BRACES>}</BRACES>

@<MACRO_CALL>Identity</MACRO_CALL> <KEYWORD>struct</KEYWORD> <STRUCT>Generated</STRUCT> { }

// 注解调用和命名属性
@<ANNOTATION>Deprecated</ANNOTATION><BRACKETS>[</BRACKETS><ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES>message</ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES><COLON>:</COLON> <STRING>"legacy API"</STRING><BRACKETS>]</BRACKETS>
<KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>legacyApi</FUNCTION_DECLARATION>(): <BASIC_TYPE_REFERENCE>Unit</BASIC_TYPE_REFERENCE> { }

// 接口声明
<KEYWORD>interface</KEYWORD> <INTERFACE>Printable</INTERFACE> {
    <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>print</FUNCTION_DECLARATION>(): <BASIC_TYPE_REFERENCE>Unit</BASIC_TYPE_REFERENCE>
    <PROP_KEYWORD>prop</PROP_KEYWORD> <INSTANCE_PROPERTY>title</INSTANCE_PROPERTY>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>
}
// 枚举定义
<KEYWORD>enum</KEYWORD> <ENUM>Color</ENUM> <BRACES>{</BRACES>
    | <ENUM_CONSTRUCTOR>RED</ENUM_CONSTRUCTOR>
    | <ENUM_CONSTRUCTOR>GREEN</ENUM_CONSTRUCTOR>
    | <ENUM_CONSTRUCTOR>BLUE</ENUM_CONSTRUCTOR>
<BRACES>}</BRACES>
// 结构体声明
<KEYWORD>struct</KEYWORD> <STRUCT>Point</STRUCT> {
    <LET_KEYWORD>let</LET_KEYWORD> <INSTANCE_VARIABLE>x</INSTANCE_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>
    <LET_KEYWORD>let</LET_KEYWORD> <INSTANCE_VARIABLE>y</INSTANCE_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>
    <KEYWORD>init</KEYWORD>(<PARAMETER>x</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>, <PARAMETER>y</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>) {
        <KEYWORD>this</KEYWORD><DOT>.</DOT><INSTANCE_VARIABLE>x</INSTANCE_VARIABLE> = <PARAMETER>x</PARAMETER>
        <KEYWORD>this</KEYWORD><DOT>.</DOT><INSTANCE_VARIABLE>y</INSTANCE_VARIABLE> = <PARAMETER>y</PARAMETER>
    }
}

<DOC_COMMENT>/**
 * CDoc 文档注释
 * <CDOC_TAG>@see</CDOC_TAG> <CDOC_LINK>Printable#print()<EXCLEXCL>!!</EXCLEXCL></CDOC_LINK>
 * <CDOC_TAG>@see</CDOC_TAG> <CDOC_LINK><RESOLVED_TO_ERROR>MissingDocumentationTarget</RESOLVED_TO_ERROR></CDOC_LINK>
 */</DOC_COMMENT>
<KEYWORD>abstract</KEYWORD> <KEYWORD>class</KEYWORD> <ABSTRACT_CLASS>AbstractPrintable</ABSTRACT_CLASS> { }
<KEYWORD>public</KEYWORD> <KEYWORD>class</KEYWORD> <TYPE_DEFINED><CLASS>DemoClass</CLASS></TYPE_DEFINED> <LT_COLON><:</LT_COLON> <USER_TYPE_REFERENCE>Printable</USER_TYPE_REFERENCE> {
    <STATIC_KEYWORD>static</STATIC_KEYWORD> <LET_KEYWORD>let</LET_KEYWORD> <STATIC_VARIABLE>sharedCount</STATIC_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> = <NUMBER>1</NUMBER>
    <LET_KEYWORD>let</LET_KEYWORD> <INSTANCE_VARIABLE>instanceCount</INSTANCE_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> = <NUMBER>0</NUMBER>
    <STATIC_KEYWORD>static</STATIC_KEYWORD> <CONST_KEYWORD>const</CONST_KEYWORD> <STATIC_VARIABLE>PI</STATIC_VARIABLE>: <BASIC_TYPE_REFERENCE>Float64</BASIC_TYPE_REFERENCE> = <NUMBER>3.14159</NUMBER>
    <STATIC_KEYWORD>static</STATIC_KEYWORD> <VAR_KEYWORD>var</VAR_KEYWORD> <STATIC_VARIABLE><MUTABLE_VARIABLE>staticStorage</MUTABLE_VARIABLE></STATIC_VARIABLE>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> = <STRING>""</STRING>
    <VAR_KEYWORD>var</VAR_KEYWORD> <INSTANCE_VARIABLE><MUTABLE_VARIABLE>itemStorage</MUTABLE_VARIABLE></INSTANCE_VARIABLE>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> = <STRING>""</STRING>
    <VAR_KEYWORD>var</VAR_KEYWORD> <INSTANCE_VARIABLE><MUTABLE_VARIABLE>count</MUTABLE_VARIABLE></INSTANCE_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> = <NUMBER>0</NUMBER>
    <LET_KEYWORD>let</LET_KEYWORD> <INSTANCE_VARIABLE>name</INSTANCE_VARIABLE>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>

    <STATIC_KEYWORD>static</STATIC_KEYWORD> <PROP_KEYWORD>prop</PROP_KEYWORD> <STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION><STATIC_PROPERTY>sharedTitle</STATIC_PROPERTY></STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>get</KEYWORD>() { <KEYWORD>return</KEYWORD> <STRING>"factory"</STRING> }
    }
    <STATIC_KEYWORD>static</STATIC_KEYWORD> <MUT_KEYWORD>mut</MUT_KEYWORD> <PROP_KEYWORD>prop</PROP_KEYWORD> <STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION><STATIC_PROPERTY><MUTABLE_PROPERTY>staticWritable</MUTABLE_PROPERTY></STATIC_PROPERTY></STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>get</KEYWORD>() { <KEYWORD>return</KEYWORD> <STATIC_VARIABLE>staticStorage</STATIC_VARIABLE> }
        <KEYWORD>set</KEYWORD>(<PARAMETER>value</PARAMETER>) { <STATIC_VARIABLE>staticStorage</STATIC_VARIABLE> = <PARAMETER>value</PARAMETER> }
    }
    <PROP_KEYWORD>prop</PROP_KEYWORD> <INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION><INSTANCE_PROPERTY>title</INSTANCE_PROPERTY></INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>get</KEYWORD>() { <KEYWORD>return</KEYWORD> <INSTANCE_VARIABLE>name</INSTANCE_VARIABLE> }
    }
    <PROP_KEYWORD>prop</PROP_KEYWORD> <INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION><INSTANCE_PROPERTY>globalTitle</INSTANCE_PROPERTY></INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>get</KEYWORD>() { <KEYWORD>return</KEYWORD> <INSTANCE_VARIABLE>name</INSTANCE_VARIABLE> }
    }
    <MUT_KEYWORD>mut</MUT_KEYWORD> <PROP_KEYWORD>prop</PROP_KEYWORD> <INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION><INSTANCE_PROPERTY><MUTABLE_PROPERTY>items</MUTABLE_PROPERTY></INSTANCE_PROPERTY></INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>get</KEYWORD>() { <KEYWORD>return</KEYWORD> <INSTANCE_VARIABLE><MUTABLE_VARIABLE>itemStorage</MUTABLE_VARIABLE></INSTANCE_VARIABLE> }
        <KEYWORD>set</KEYWORD>(<PARAMETER>value</PARAMETER>) { <INSTANCE_VARIABLE><MUTABLE_VARIABLE>itemStorage</MUTABLE_VARIABLE></INSTANCE_VARIABLE> = <PARAMETER>value</PARAMETER> }
    }

    <KEYWORD>init</KEYWORD>(<PARAMETER>name</PARAMETER>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>) {
        <KEYWORD>this</KEYWORD><DOT>.</DOT><INSTANCE_VARIABLE>name</INSTANCE_VARIABLE> = <PARAMETER>name</PARAMETER>
    }
    <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>print</FUNCTION_DECLARATION>(): <BASIC_TYPE_REFERENCE>Unit</BASIC_TYPE_REFERENCE> { }
    <STATIC_KEYWORD>static</STATIC_KEYWORD> <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>sharedFactory</FUNCTION_DECLARATION>(): <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> { <KEYWORD>return</KEYWORD> <STRING>"factory"</STRING> }
    <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>reset</FUNCTION_DECLARATION>(): <BASIC_TYPE_REFERENCE>Unit</BASIC_TYPE_REFERENCE> { }

    <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>calculate</FUNCTION_DECLARATION>(<PARAMETER>x</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>, <PARAMETER>y</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>): <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> {
        <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>result</LOCAL_VARIABLE> = <PACKAGE_FUNCTION_CALL>max</PACKAGE_FUNCTION_CALL>(<PARAMETER>x</PARAMETER>, <PARAMETER>y</PARAMETER>) <OPERATOR_SIGN>*</OPERATOR_SIGN> <NUMBER>2</NUMBER>
        <VAR_KEYWORD>var</VAR_KEYWORD> <LOCAL_VARIABLE><MUTABLE_VARIABLE>localCount</MUTABLE_VARIABLE></LOCAL_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> = <NUMBER>0</NUMBER>
        <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>localHelper</FUNCTION_DECLARATION>(<PARAMETER>value</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>): <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> { <KEYWORD>return</KEYWORD> <PARAMETER>value</PARAMETER> }
        <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>localResult</LOCAL_VARIABLE> = <FUNCTION_CALL>localHelper</FUNCTION_CALL>(<LOCAL_VARIABLE>result</LOCAL_VARIABLE>)
        <KEYWORD>this</KEYWORD><DOT>.</DOT><INSTANCE_FUNCTION_CALL>reset</INSTANCE_FUNCTION_CALL>()
        <USER_TYPE_REFERENCE>DemoClass</USER_TYPE_REFERENCE><DOT>.</DOT><STATIC_FUNCTION_CALL>sharedFactory</STATIC_FUNCTION_CALL>()
        <KEYWORD>this</KEYWORD><DOT>.</DOT><EXTENSION_FUNCTION_CALL>asText</EXTENSION_FUNCTION_CALL>()
        <CONSTRUCTOR_CALL><CLASS_CONSTRUCTOR_CALL>DemoClass</CLASS_CONSTRUCTOR_CALL></CONSTRUCTOR_CALL>(<NAMED_ARGUMENT>name</NAMED_ARGUMENT>: <STRING>"nested"</STRING>)
        <CONSTRUCTOR_CALL><STRUCT_CONSTRUCTOR_CALL>Point</STRUCT_CONSTRUCTOR_CALL></CONSTRUCTOR_CALL>(<NAMED_ARGUMENT>x</NAMED_ARGUMENT>: <NUMBER>1</NUMBER>, <NAMED_ARGUMENT>y</NAMED_ARGUMENT>: <NUMBER>2</NUMBER>)
        <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>greeting</LOCAL_VARIABLE>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> = <STRING>"Hello<STRING_ESCAPE>\n</STRING_ESCAPE>"</STRING>
        <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>color</LOCAL_VARIABLE>: <USER_TYPE_REFERENCE>Color</USER_TYPE_REFERENCE> = <USER_TYPE_REFERENCE>Color</USER_TYPE_REFERENCE>.<ENUM_CONSTRUCTOR>RED</ENUM_CONSTRUCTOR>
        <KEYWORD>this</KEYWORD><DOT>.</DOT><INSTANCE_VARIABLE><MUTABLE_VARIABLE>count</MUTABLE_VARIABLE></INSTANCE_VARIABLE> = <INSTANCE_VARIABLE><MUTABLE_VARIABLE>count</MUTABLE_VARIABLE></INSTANCE_VARIABLE> + <NUMBER>1</NUMBER>
        <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>operation</LOCAL_VARIABLE> = <FUNCTION_LITERAL_BRACES_AND_ARROW>{</FUNCTION_LITERAL_BRACES_AND_ARROW> <PARAMETER>a1</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>, <PARAMETER>a2</PARAMETER>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> <FUNCTION_LITERAL_BRACES_AND_ARROW><DOUBLE_ARROW>=></DOUBLE_ARROW></FUNCTION_LITERAL_BRACES_AND_ARROW>
            <PACKAGE_FUNCTION_CALL>println</PACKAGE_FUNCTION_CALL>(<PARAMETER>a1</PARAMETER>)
            <PACKAGE_FUNCTION_CALL>println</PACKAGE_FUNCTION_CALL>(<PARAMETER>a2</PARAMETER>)
            <PACKAGE_FUNCTION_CALL>println</PACKAGE_FUNCTION_CALL>(<LOCAL_VARIABLE><MUTABLE_VARIABLE>localCount</MUTABLE_VARIABLE></LOCAL_VARIABLE>)
        <FUNCTION_LITERAL_BRACES_AND_ARROW>}</FUNCTION_LITERAL_BRACES_AND_ARROW>
        <VARIABLE_AS_FUNCTION_CALL>operation</VARIABLE_AS_FUNCTION_CALL>(<NUMBER>1</NUMBER>, <STRING>"sample"</STRING>)
        <KEYWORD>return</KEYWORD> <LOCAL_VARIABLE>result</LOCAL_VARIABLE> + <LOCAL_VARIABLE>localResult</LOCAL_VARIABLE>
    }
}

<KEYWORD>extend</KEYWORD> <USER_TYPE_REFERENCE>DemoClass</USER_TYPE_REFERENCE> {
    <KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>asText</FUNCTION_DECLARATION>(): <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>return</KEYWORD> <KEYWORD>this</KEYWORD>.<INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>title</INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>
    }
    <PROP_KEYWORD>prop</PROP_KEYWORD> <EXTENSION_PROPERTY>displayName</EXTENSION_PROPERTY>: <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE> {
        <KEYWORD>get</KEYWORD>() { <KEYWORD>return</KEYWORD> <KEYWORD>this</KEYWORD>.<INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>title</INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION> }
    }
}

<KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>sampleMax</FUNCTION_DECLARATION>(<PARAMETER>left</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>, <PARAMETER>right</PARAMETER>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>): <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> {
    <KEYWORD>return</KEYWORD> <PARAMETER>left</PARAMETER>
}
<KEYWORD>func</KEYWORD> <FUNCTION_DECLARATION>identity</FUNCTION_DECLARATION>&lt;<TYPE_PARAMETER>T</TYPE_PARAMETER>&gt;(<PARAMETER>value</PARAMETER>: <TYPE_PARAMETER>T</TYPE_PARAMETER>): <TYPE_PARAMETER>T</TYPE_PARAMETER> {
    <KEYWORD>return</KEYWORD> <PARAMETER>value</PARAMETER>
}
<KEYWORD>type</KEYWORD> <TYPE_ALIAS>StringMapper</TYPE_ALIAS> = (<USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>) <ARROW>-></ARROW> <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>
<KEYWORD>type</KEYWORD> <TYPE_ALIAS>MaybeCount</TYPE_ALIAS> = <QUEST>?</QUEST><BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE>
<KEYWORD>type</KEYWORD> <TYPE_ALIAS>String1</TYPE_ALIAS> = <USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>
<VAR_KEYWORD>var</VAR_KEYWORD> <PACKAGE_VARIABLE><MUTABLE_VARIABLE>globalCount</MUTABLE_VARIABLE></PACKAGE_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> = <NUMBER>0</NUMBER>

<KEYWORD>main</KEYWORD>() {
    <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>demo</LOCAL_VARIABLE> = <CLASS_CONSTRUCTOR_CALL>DemoClass</CLASS_CONSTRUCTOR_CALL>(<NAMED_ARGUMENT>name</NAMED_ARGUMENT>: <STRING>"demo"</STRING>)
    <LOCAL_VARIABLE>demo</LOCAL_VARIABLE>.<INSTANCE_FUNCTION_CALL>calculate</INSTANCE_FUNCTION_CALL>(<NAMED_ARGUMENT>x</NAMED_ARGUMENT>: <NUMBER>1</NUMBER>, <NAMED_ARGUMENT>y</NAMED_ARGUMENT>: <NUMBER>2</NUMBER>)
    <USER_TYPE_REFERENCE>DemoClass</USER_TYPE_REFERENCE>.<STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION>sharedTitle</STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION>
    <USER_TYPE_REFERENCE>DemoClass</USER_TYPE_REFERENCE>.<STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION><MUTABLE_PROPERTY>staticWritable</MUTABLE_PROPERTY></STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION> = <STRING>"changed"</STRING>
    <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>escapedAt</LOCAL_VARIABLE> = @<MACRO_CALL>EscapedAt</MACRO_CALL>(<MACRO_ESCAPE>\@</MACRO_ESCAPE>)
    <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>maybeDemo</LOCAL_VARIABLE>: <QUEST>?</QUEST><USER_TYPE_REFERENCE>DemoClass</USER_TYPE_REFERENCE> = <ENUM_CONSTRUCTOR>None</ENUM_CONSTRUCTOR>
    <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>safeTitle</LOCAL_VARIABLE> = <LOCAL_VARIABLE>maybeDemo</LOCAL_VARIABLE><SAFE_ACCESS>?</SAFE_ACCESS>.<INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>title</INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION>
    <PACKAGE_VARIABLE><MUTABLE_VARIABLE>globalCount</MUTABLE_VARIABLE></PACKAGE_VARIABLE> = <PACKAGE_VARIABLE><MUTABLE_VARIABLE>globalCount</MUTABLE_VARIABLE></PACKAGE_VARIABLE> + <NUMBER>1</NUMBER>
    <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>aliasText</LOCAL_VARIABLE>: <USER_TYPE_REFERENCE>String1</USER_TYPE_REFERENCE> = <LOCAL_VARIABLE>demo</LOCAL_VARIABLE>.<EXTENSION_PROPERTY>displayName</EXTENSION_PROPERTY>
    <LET_KEYWORD>let</LET_KEYWORD> <LOCAL_VARIABLE>explicitEnd</LOCAL_VARIABLE>: <BASIC_TYPE_REFERENCE>Int64</BASIC_TYPE_REFERENCE> = <NUMBER>0</NUMBER><SEMICOLON>;</SEMICOLON>
    // 错误字符和解析错误示例
    <BAD_CHARACTER>§</BAD_CHARACTER> unknownFunction()
}"""
    }

// 重写getAdditionalHighlightingTagToDescriptorMap方法，返回一个Map，其中包含CangJieHighlightingColors类中所有公共属性的名称和对应的TextAttributesKey
    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> {
        // 创建一个HashMap，用于存储属性名称和对应的TextAttributesKey
        val map = HashMap<String, TextAttributesKey>()

        // 遍历CangJieHighlightingColors类的所有成员属性
        for (field in CangJieHighlightingColors::class.memberProperties) {

            if (field.visibility == KVisibility.PUBLIC) {
                try {
                    // 将属性名称和对应的TextAttributesKey存入map中
                    map[field.name] = field.getter.call(CangJieHighlightingColors) as TextAttributesKey
                } catch (e: Exception) {
                    // 如果出现异常，断言失败
                    assert(false)
                }
            }
//            // 如果属性是静态的
//            if (Modifier.isStatic(field.modifiers)) {
//                try {
//                    // 将属性名称和对应的TextAttributesKey存入map中
//                    map[field.name] = field.get(null) as TextAttributesKey
//
//                } catch (e: IllegalAccessException) {
//                    // 如果出现异常，断言失败
//                    assert(false)
//                }
//
//            }
        }

        map["USER_TYPE_REFERENCE"] = CangJieHighlightingColors.TYPE_REFERENCE

        return map
    }


    override fun getAttributeDescriptors(): Array<AttributesDescriptor> {
        infix fun String.to(key: TextAttributesKey) = AttributesDescriptor(this, key)

        return arrayOf(
            // 关键字和声明修饰符
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword") to CangJieHighlightingColors.KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.let") to CangJieHighlightingColors.LET_KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.quote") to CangJieHighlightingColors.QUOTE_KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.const") to CangJieHighlightingColors.CONST_KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.var") to CangJieHighlightingColors.VAR_KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.mut") to CangJieHighlightingColors.MUT_KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.prop") to CangJieHighlightingColors.PROP_KEYWORD,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.builtin.keyword.static") to CangJieHighlightingColors.STATIC_KEYWORD,

            // 运算符、Lambda 定界符和标点
            CangJieHighlightingBundle.message("highlighter.descriptor.text.operator.sign") to CangJieHighlightingColors.OPERATOR_SIGN,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.arrow") to CangJieHighlightingColors.ARROW,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.double.arrow") to CangJieHighlightingColors.DOUBLE_ARROW,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.closure.braces") to CangJieHighlightingColors.FUNCTION_LITERAL_BRACES_AND_ARROW,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.colon") to CangJieHighlightingColors.COLON,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.double.colon") to CangJieHighlightingColors.DOUBLE_COLON,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.lt.colon") to CangJieHighlightingColors.LT_COLON,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.safe.access") to CangJieHighlightingColors.SAFE_ACCESS,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.quest") to CangJieHighlightingColors.QUEST,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.parenthesis") to CangJieHighlightingColors.PARENTHESIS,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.braces") to CangJieHighlightingColors.BRACES,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.brackets") to CangJieHighlightingColors.BRACKETS,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.comma") to CangJieHighlightingColors.COMMA,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.semicolon") to CangJieHighlightingColors.SEMICOLON,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.dot") to CangJieHighlightingColors.DOT,

            // 注释和文档
            CangJieHighlightingBundle.message("highlighter.descriptor.text.line.comment") to CangJieHighlightingColors.LINE_COMMENT,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.block.comment") to CangJieHighlightingColors.BLOCK_COMMENT,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.cdoc.comment") to CangJieHighlightingColors.DOC_COMMENT,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.cdoc.tag") to CangJieHighlightingColors.CDOC_TAG,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.cdoc.value") to CangJieHighlightingColors.CDOC_LINK,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.exclexcl") to CangJieHighlightingColors.EXCLEXCL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.resolved.to.error") to CangJieHighlightingColors.RESOLVED_TO_ERROR,

            // 字面量和字符串
            CangJieHighlightingBundle.message("highlighter.descriptor.text.literal.number") to CangJieHighlightingColors.NUMBER,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.literal.string") to CangJieHighlightingColors.STRING,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.string.escape") to CangJieHighlightingColors.STRING_ESCAPE,

            // 类型声明和类型引用
            CangJieHighlightingBundle.message("highlighter.descriptor.text.abstract.class") to CangJieHighlightingColors.ABSTRACT_CLASS,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.enum") to CangJieHighlightingColors.ENUM,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.enumEntry") to CangJieHighlightingColors.ENUM_CONSTRUCTOR,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.typeAlias") to CangJieHighlightingColors.TYPE_ALIAS,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.class") to CangJieHighlightingColors.CLASS,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.interface") to CangJieHighlightingColors.INTERFACE,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.struct") to CangJieHighlightingColors.STRUCT,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.typeDefined") to CangJieHighlightingColors.TYPE_DEFINED,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.type.parameter") to CangJieHighlightingColors.TYPE_PARAMETER,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.user.type.reference") to CangJieHighlightingColors.TYPE_REFERENCE,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.basic.type.reference") to CangJieHighlightingColors.BASIC_TYPE_REFERENCE,

            // 函数声明和调用
            CangJieHighlightingBundle.message("highlighter.descriptor.text.func") to CangJieHighlightingColors.FUNCTION_DECLARATION,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.func.call") to CangJieHighlightingColors.FUNCTION_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.instance.func.call") to CangJieHighlightingColors.INSTANCE_FUNCTION_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.static.func.call") to CangJieHighlightingColors.STATIC_FUNCTION_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.package.func.call") to CangJieHighlightingColors.PACKAGE_FUNCTION_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.extension.func.call") to CangJieHighlightingColors.EXTENSION_FUNCTION_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.constructor.call") to CangJieHighlightingColors.CONSTRUCTOR_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.class.constructor.call") to CangJieHighlightingColors.CLASS_CONSTRUCTOR_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.struct.constructor.call") to CangJieHighlightingColors.STRUCT_CONSTRUCTOR_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.variable.as.function.call") to CangJieHighlightingColors.VARIABLE_AS_FUNCTION_CALL,

            // 变量、字段和属性
            CangJieHighlightingBundle.message("highlighter.descriptor.text.local.variable") to CangJieHighlightingColors.LOCAL_VARIABLE,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.var") to CangJieHighlightingColors.MUTABLE_VARIABLE,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.extension.property") to CangJieHighlightingColors.EXTENSION_PROPERTY,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.instance.property") to CangJieHighlightingColors.INSTANCE_PROPERTY,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.instance.property.custom.property.declaration") to CangJieHighlightingColors.INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.property") to CangJieHighlightingColors.STATIC_PROPERTY,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.static.property.custom.property.declaration") to CangJieHighlightingColors.STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.mutable.property") to CangJieHighlightingColors.MUTABLE_PROPERTY,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.instance.variable") to CangJieHighlightingColors.INSTANCE_VARIABLE,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.static.variable") to CangJieHighlightingColors.STATIC_VARIABLE,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.package.variable") to CangJieHighlightingColors.PACKAGE_VARIABLE,

            // 形参和命名实参
            CangJieHighlightingBundle.message("highlighter.descriptor.text.parameter") to CangJieHighlightingColors.PARAMETER,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.func.named.argument") to CangJieHighlightingColors.NAMED_ARGUMENT,

            // 注解
            CangJieHighlightingBundle.message("highlighter.descriptor.text.annotation") to CangJieHighlightingColors.ANNOTATION,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.annotation.attribute.name") to CangJieHighlightingColors.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES,

            // 宏声明、调用和 Tokens 转义
            CangJieHighlightingBundle.message("highlighter.descriptor.text.macro.declaration") to CangJieHighlightingColors.MACRO_DECLARATION,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.macro.call") to CangJieHighlightingColors.MACRO_CALL,
            CangJieHighlightingBundle.message("highlighter.descriptor.text.macro.escape") to CangJieHighlightingColors.MACRO_ESCAPE,

            // 导航与编辑器诊断
            CangJieHighlightingBundle.message("highlighter.descriptor.text.bad.character") to CangJieHighlightingColors.BAD_CHARACTER,
        )
    }

    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY
    override fun getDisplayName(): String {
        @NlsSafe
        val name = CangJieLanguage.NAME
        return name
    }

    override fun isRainbowType(type: TextAttributesKey): Boolean {
        return type == CangJieHighlightingColors.LOCAL_VARIABLE ||
                type == CangJieHighlightingColors.PARAMETER
    }
}
