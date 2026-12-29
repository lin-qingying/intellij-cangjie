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
 * The use of this software is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorSettings
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.LineMarkerRendererEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.util.ui.JBUI
import org.cangnova.cangjie.lang.CangJieFileType
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import java.awt.Graphics
import java.awt.Rectangle

/**
 * 预览代码区：一个只读的平台 [EditorEx]。
 *
 * 行号、语法高亮、折叠、搜索与选择全部由平台提供。这里只做两件原型要求的
 * **数据标注**：
 *
 * 1. 左缘逐行贡献色带：每一层宏占一列，同一行被多层生成时可并排显示；
 * 2. 调用点映射行：展开行能映回宏调用时给该行加一层 success 横幅底色。
 *
 * 颜色全部取 [MacroExpansionStyle]，亮暗主题自动跟随。
 */
internal class MacroExpansionPreviewCode(
    private val project: Project,
    private val result: MacroExpansionResult,
) {

    val editor: EditorEx = EditorFactory.getInstance().createEditor(
        EditorFactory.getInstance().createDocument(result.expandedText),
        project,
    ) as EditorEx

    init {
        configureEditor()
    }

    /** 代码区首选高度：按展开行数收紧，但保持在可读区间内。 */
    fun preferredHeight(): Int {
        val lineHeight = editor.lineHeight.takeIf { it > 0 } ?: JBUI.scale(18)
        val contentHeight = editor.document.lineCount * lineHeight + JBUI.scale(8)
        return contentHeight.coerceIn(
            JBUI.scale(MacroExpansionStyle.EDITOR_MIN_HEIGHT),
            JBUI.scale(MacroExpansionStyle.EDITOR_MAX_HEIGHT),
        )
    }

    /** 切换下钻层级：换文本、重画色带与调用点底色。 */
    fun render(view: MacroExpansionDrilldownView, navigator: MacroSourceNavigator?, stale: Boolean) {
        ApplicationManager.getApplication().runWriteAction {
            editor.document.setText(view.text)
        }
        editor.markupModel.removeAllHighlighters()
        paintCallSiteLines(view, navigator, stale)
        paintContributionStripes(view)
        editor.caretModel.moveToOffset(0)
        editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
    }

    /** 从调用点诊断动作打开时，直接定位并标亮展开文本中的生成代码错误。 */
    fun focus(offset: Int?, length: Int?) {
        val start = offset?.takeIf { it in 0 until editor.document.textLength } ?: return
        val end = (start + (length ?: 1).coerceAtLeast(1)).coerceAtMost(editor.document.textLength)
        if (start < end) {
            editor.markupModel.addRangeHighlighter(
                start,
                end,
                HighlighterLayer.SELECTION,
                editor.colorsScheme.getAttributes(EditorColors.SEARCH_RESULT_ATTRIBUTES),
                HighlighterTargetArea.EXACT_RANGE,
            )
        }
        editor.caretModel.moveToOffset(start)
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
    }

    fun dispose() {
        EditorFactory.getInstance().releaseEditor(editor)
    }

    // ------------------------------------------------------------------ 初始化

    private fun configureEditor() {
        val settings: EditorSettings = editor.settings
        settings.isLineNumbersShown = true
        settings.isWhitespacesShown = false
        // 贡献色带画在行标记区，必须保持可见。
        settings.isLineMarkerAreaShown = true
        settings.isIndentGuidesShown = true
        settings.isFoldingOutlineShown = false
        settings.additionalColumnsCount = 3
        settings.additionalLinesCount = 2
        // 预览不是编辑会话：不显示当前行底色，让调用点映射行成为唯一的整行标注。
        settings.isCaretRowShown = false

        editor.isViewer = true
        editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
        editor.highlighter = EditorHighlighterFactory.getInstance()
            .createEditorHighlighter(project, CangJieFileType.INSTANCE)
    }

    // ------------------------------------------------------------------ 标注

    /**
     * 调用点映射行：展开行能通过行锚点映回宏调用时，铺一层 success 横幅底色。
     *
     * 源文件版本已经变化时不再绘制——旧锚点映到的是过期文本，标出来反而误导。
     */
    private fun paintCallSiteLines(view: MacroExpansionDrilldownView, navigator: MacroSourceNavigator?, stale: Boolean) {
        if (stale) return
        val lines = navigator?.expandedLinesMappedToCallSite(result, view.lineAnchors).orEmpty()
        if (lines.isEmpty()) return

        val attributes = TextAttributes().apply {
            backgroundColor = MacroExpansionStyle.callSiteLineBackground
        }
        lines.asSequence()
            .filter { it in 0 until editor.document.lineCount }
            .forEach { line ->
                editor.markupModel.addLineHighlighter(line, HighlighterLayer.SELECTION - 1, attributes)
            }
    }

    /**
     * 左缘逐行贡献色带：同一行可能同时属于多层宏，按层号占不同列。
     *
     * 颜色按层号取模到有限列数，深层嵌套不会把 gutter 挤出可用宽度。
     */
    private fun paintContributionStripes(view: MacroExpansionDrilldownView) {
        if (view.contributions.isEmpty()) return
        val lastOffset = editor.document.textLength
        val lineDepths = HashMap<Int, MutableSet<Int>>()

        view.contributions.forEach { contribution ->
            val startOffset = contribution.textRange.startOffset.coerceIn(0, lastOffset)
            val endOffset = (contribution.textRange.endOffset - 1).coerceIn(0, lastOffset)
            if (endOffset < startOffset) return@forEach
            val accent = MacroExpansionStyle.contributionAccent(contribution.expansionDepth)
            // 文本范围与 gutter 色带共用主题颜色；内层通过独立图层覆盖对应的实际输出范围。
            editor.markupModel.addRangeHighlighter(
                startOffset,
                endOffset + 1,
                HighlighterLayer.FIRST + contribution.expansionDepth,
                TextAttributes().apply {
                    backgroundColor = java.awt.Color(accent.red, accent.green, accent.blue, 24)
                },
                HighlighterTargetArea.EXACT_RANGE,
            )
            val startLine = editor.document.getLineNumber(startOffset)
            val endLine = editor.document.getLineNumber(endOffset)
            for (line in startLine..endLine) {
                lineDepths.getOrPut(line) { linkedSetOf() }.add(contribution.expansionDepth)
            }
        }

        lineDepths.forEach { (line, depths) ->
            if (line !in 0 until editor.document.lineCount) return@forEach
            val highlighter = editor.markupModel.addLineHighlighter(line, HighlighterLayer.FIRST, null)
                ?: return@forEach
            highlighter.lineMarkerRenderer = ContributionStripeRenderer(depths.toList())
        }
    }
}

/** 单行左缘色带：每个贡献层级占一列，最多 [MacroExpansionStyle.STRIPE_COLUMNS] 列。 */
private class ContributionStripeRenderer(
    private val depths: List<Int>,
) : LineMarkerRendererEx {

    override fun getPosition(): LineMarkerRendererEx.Position = LineMarkerRendererEx.Position.LEFT

    override fun paint(editor: Editor, graphics: Graphics, rectangle: Rectangle) {
        val stripeWidth = JBUI.scale(MacroExpansionStyle.STRIPE_WIDTH)
        val height = if (rectangle.height > 0) rectangle.height else editor.lineHeight
        depths.asSequence()
            .distinct()
            .sorted()
            .take(MacroExpansionStyle.STRIPE_COLUMNS)
            .forEach { depth ->
                graphics.color = MacroExpansionStyle.contributionAccent(depth)
                val x = rectangle.x + Math.floorMod(depth, MacroExpansionStyle.STRIPE_COLUMNS) * stripeWidth
                graphics.fillRect(x, rectangle.y, stripeWidth, height)
            }
    }
}
