package org.cangnova.cangjie.ide.documentation

import com.google.common.html.HtmlEscapers
import com.intellij.codeInsight.documentation.DocumentationManagerUtil
import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.lang.documentation.QuickDocHighlightingHelper.appendStyledFragment
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import org.cangnova.cangjie.builtins.PrimitiveType
import org.cangnova.cangjie.codeinsight.highlighting.CangJieHighlightingColors
import org.cangnova.cangjie.documentation.api.DocumentationContent
import org.cangnova.cangjie.documentation.html.DefinitionRenderer
import org.cangnova.cangjie.highlighter.CangJieHighlighter
import org.cangnova.cangjie.rendering.CangJieSemanticKind

/** 在单次仓颉词法扫描中合并编辑器词法 key、Analysis 语义区间与定义头类型超链接。 */
internal object IdeDefinitionRenderer : DefinitionRenderer {
    override fun render(content: DocumentationContent): String {
        val text = content.definition
        if (!DocumentationSettings.isHighlightingOfQuickDocSignaturesEnabled()) {
            return text.htmlEscape()
        }

        val highlighter = CangJieHighlighter()
        val lexer = highlighter.getHighlightingLexer()
        lexer.start(text, 0, text.length, 0)
        val annotations = content.definitionAnnotations
        val colorScheme = EditorColorsManager.getInstance().globalScheme
        var annotationIndex = 0

        return buildString {
            var tokenType = lexer.tokenType
            while (tokenType != null) {
                val currentTokenType = tokenType
                val startOffset = lexer.tokenStart
                val endOffset = lexer.tokenEnd
                while (
                    annotationIndex < annotations.size &&
                    annotations[annotationIndex].endOffset <= startOffset
                ) {
                    annotationIndex++
                }

                val annotation = annotations.getOrNull(annotationIndex)
                    ?.takeIf { it.startOffset < endOffset && startOffset < it.endOffset }
                val key = annotation?.kind?.textAttributesKey()
                    ?: highlighter.getTokenHighlights(currentTokenType).firstOrNull()
                val tokenText = text.substring(startOffset, endOffset)
                val renderedToken = if (key == null) {
                    tokenText.htmlEscape()
                } else {
                    // 平台样式 span 使用 addRaw；所有仓颉 token 先编码，泛型括号不能成为 HTML 标记。
                    buildString {
                        appendStyledFragment(tokenText.htmlEscape(), colorScheme.getAttributes(key))
                    }
                }
                val linkTarget = annotation?.targetFqName
                    ?: tokenText.takeIf {
                        annotation == null &&
                            text != tokenText &&
                            tokenText in PRIMITIVE_TYPE_NAMES
                    }
                if (linkTarget != null) {
                    // 对齐 Kotlin Quick Doc：定义头中的类型引用使用 plain hyperlink，且超链接包在样式 span 内部，
                    // 让高亮样式与测试里基于文本 token 的匹配均保持完整。
                    val linkedText = buildString {
                        DocumentationManagerUtil.createHyperlink(this, linkTarget, tokenText.htmlEscape(), true)
                    }
                    if (key == null) {
                        append(linkedText)
                    } else {
                        appendStyledFragment(linkedText, colorScheme.getAttributes(key))
                    }
                } else {
                    append(renderedToken)
                }
                lexer.advance()
                tokenType = lexer.tokenType
            }
        }.replace("&#32;", " ")
    }

    private fun CangJieSemanticKind.textAttributesKey(): TextAttributesKey = when (this) {
        CangJieSemanticKind.KEYWORD -> CangJieHighlightingColors.KEYWORD
        CangJieSemanticKind.PACKAGE_VARIABLE -> CangJieHighlightingColors.PACKAGE_VARIABLE
        CangJieSemanticKind.CLASS -> CangJieHighlightingColors.CLASS
        CangJieSemanticKind.INTERFACE -> CangJieHighlightingColors.INTERFACE
        CangJieSemanticKind.STRUCT -> CangJieHighlightingColors.STRUCT
        CangJieSemanticKind.ENUM -> CangJieHighlightingColors.ENUM
        CangJieSemanticKind.TYPE_ALIAS -> CangJieHighlightingColors.TYPE_ALIAS
        CangJieSemanticKind.TYPE_PARAMETER -> CangJieHighlightingColors.TYPE_PARAMETER
        CangJieSemanticKind.FUNCTION -> CangJieHighlightingColors.FUNCTION_DECLARATION
        CangJieSemanticKind.PARAMETER -> CangJieHighlightingColors.PARAMETER
        CangJieSemanticKind.PROPERTY -> CangJieHighlightingColors.INSTANCE_PROPERTY
        CangJieSemanticKind.FIELD -> CangJieHighlightingColors.INSTANCE_VARIABLE
        CangJieSemanticKind.LOCAL_VARIABLE -> CangJieHighlightingColors.LOCAL_VARIABLE
        CangJieSemanticKind.PACKAGE -> DefaultLanguageHighlighterColors.IDENTIFIER
        CangJieSemanticKind.OTHER -> CangJieHighlightingColors.BLOCK_COMMENT
    }

    private val PRIMITIVE_TYPE_NAMES: Set<String> =
        PrimitiveType.entries.map { it.typeName.asString() }.toSet()

    private fun String.htmlEscape(): String = HtmlEscapers.htmlEscaper().escape(this)
}
