package org.cangnova.cangjie.highlighter

import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.lang.documentation.QuickDocHighlightingHelper.appendStyledCodeFragment
import com.intellij.lang.documentation.QuickDocHighlightingHelper.appendStyledFragment
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import org.cangnova.cangjie.highlighter.CangJieIdeDescriptorRendererHighlightingManager.Companion.eraseTypeParameter
import org.cangnova.cangjie.lang.CangJieLanguage

/** IDE Quick Doc 定义头与 HINT 使用的语法高亮适配器。 */
object CDocRenderer {
    private data class TextAttributesAdapter(val attributes: TextAttributes) :
        CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes

    /** 为 IDE 定义头提供主题感知的文本与代码片段高亮。 */
    fun createHighlightingManager(
        project: Project,
    ): CangJieIdeDescriptorRendererHighlightingManager<CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes> {
        if (!DocumentationSettings.isHighlightingOfQuickDocSignaturesEnabled()) {
            return CangJieIdeDescriptorRendererHighlightingManager.NO_HIGHLIGHTING
        }
        return object : CangJieIdeDescriptorRendererHighlightingManager<TextAttributesAdapter> {
            override fun StringBuilder.appendHighlighted(
                value: String,
                attributes: TextAttributesAdapter,
            ) {
                appendStyledFragment(value, attributes.attributes)
            }

            override fun StringBuilder.appendCodeSnippetHighlightedByLexer(codeSnippet: String) {
                appendStyledCodeFragment(project, CangJieLanguage, codeSnippet)
            }

            private fun resolveKey(key: TextAttributesKey): TextAttributesAdapter =
                TextAttributesAdapter(EditorColorsManager.getInstance().globalScheme.getAttributes(key))

            override val asError get() = resolveKey(CangJieHighlightingColors.RESOLVED_TO_ERROR)
            override val asInfo get() = resolveKey(CangJieHighlightingColors.BLOCK_COMMENT)
            override val asDot get() = resolveKey(CangJieHighlightingColors.DOT)
            override val asComma get() = resolveKey(CangJieHighlightingColors.COMMA)
            override val asColon get() = resolveKey(CangJieHighlightingColors.COLON)
            override val asParentheses get() = resolveKey(CangJieHighlightingColors.PARENTHESIS)
            override val asArrow get() = resolveKey(CangJieHighlightingColors.ARROW)
            override val asDoubleArrow: TextAttributesAdapter
                get() = resolveKey(CangJieHighlightingColors.DOUBLE_ARROW)
            override val asBrackets get() = resolveKey(CangJieHighlightingColors.BRACKETS)
            override val asBraces get() = resolveKey(CangJieHighlightingColors.BRACES)
            override val asOperationSign get() = resolveKey(CangJieHighlightingColors.OPERATOR_SIGN)
            override val asNonOptionalAssertion get() = resolveKey(CangJieHighlightingColors.EXCLEXCL)
            override val asOptionalMarker get() = resolveKey(CangJieHighlightingColors.QUEST)
            override val asKeyword get() = resolveKey(CangJieHighlightingColors.KEYWORD)
            override val asLet get() = resolveKey(CangJieHighlightingColors.LET_KEYWORD)
            override val asVar get() = resolveKey(CangJieHighlightingColors.VAR_KEYWORD)
            override val asAnnotationName get() = resolveKey(CangJieHighlightingColors.ANNOTATION)
            override val asAnnotationAttributeName get() =
                resolveKey(CangJieHighlightingColors.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES)
            override val asClassName get() = resolveKey(CangJieHighlightingColors.CLASS)
            override val asPackageName get() = resolveKey(DefaultLanguageHighlighterColors.IDENTIFIER)
            override val asStructName get() = resolveKey(CangJieHighlightingColors.CLASS)
            override val asEnumName: TextAttributesAdapter
                get() = resolveKey(CangJieHighlightingColors.CLASS)
            override val asInterfaceName: TextAttributesAdapter
                get() = resolveKey(CangJieHighlightingColors.CLASS)
            override val asInstanceProperty get() = resolveKey(CangJieHighlightingColors.INSTANCE_PROPERTY)
            override val asInstanceVariable: TextAttributesAdapter
                get() = resolveKey(CangJieHighlightingColors.INSTANCE_VARIABLE)
            override val asTypeAlias get() = resolveKey(CangJieHighlightingColors.TYPE_ALIAS)
            override val asParameter get() = resolveKey(CangJieHighlightingColors.PARAMETER)
            override val asTypeParameterName get() = resolveKey(CangJieHighlightingColors.TYPE_PARAMETER)
            override val asLocalVarOrLet get() = resolveKey(CangJieHighlightingColors.LOCAL_VARIABLE)
            override val asFunDeclaration get() = resolveKey(CangJieHighlightingColors.FUNCTION_DECLARATION)
            override val asFunCall get() = resolveKey(CangJieHighlightingColors.FUNCTION_CALL)
        }.eraseTypeParameter()
    }

    /** 把字符串应用给 IDE 高亮管理器。 */
    fun StringBuilder.appendHighlighted(
        value: String,
        project: Project,
        attributesBuilder: CangJieIdeDescriptorRendererHighlightingManager<CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes>.() ->
            CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes,
    ) {
        with(createHighlightingManager(project)) {
            this@appendHighlighted.appendHighlighted(value, attributesBuilder())
        }
    }

    /** 渲染一段带仓颉语法颜色的字符串。 */
    fun highlight(
        value: String,
        project: Project,
        attributesBuilder: CangJieIdeDescriptorRendererHighlightingManager<CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes>.() ->
            CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes,
    ): String = buildString { appendHighlighted(value, project, attributesBuilder) }
}
