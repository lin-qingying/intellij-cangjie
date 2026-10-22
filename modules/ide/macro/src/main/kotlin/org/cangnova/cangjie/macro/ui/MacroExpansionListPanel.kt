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

import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants

/**
 * 文件中全部宏展开结果的列表视图。
 *
 * 每一项复用 [MacroExpansionPreviewCode] 的只读编辑器与贡献色带，标题行使用
 * 平台标签展示宏名，并在源文件变化后显示过期提示。整体只做纵向堆叠，
 * 具体样式全部来自平台控件。
 */
class MacroExpansionListPanel(
    private val project: Project,
    private val results: List<MacroExpansionResult>,
) : JPanel(BorderLayout()) {

    private val codeViews = mutableListOf<MacroExpansionPreviewCode>()
    private val staleIndicators = mutableListOf<MacroExpansionStaleIndicator>()

    init {
        isOpaque = false
        val content = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }

        results.forEachIndexed { index, result ->
            content.add(createItemPanel(index, result))
            content.add(Box.createVerticalStrut(JBUI.scale(10)))
        }

        val scrollPane = JBScrollPane(content).apply {
            border = JBUI.Borders.empty()
            isOpaque = false
            viewport.isOpaque = false
        }
        add(scrollPane, BorderLayout.CENTER)

        preferredSize = Dimension(JBUI.scale(700), JBUI.scale(500))
        border = JBUI.Borders.empty(
            MacroExpansionStyle.VERTICAL_PADDING,
            MacroExpansionStyle.HORIZONTAL_PADDING,
        )
    }

    private fun createItemPanel(index: Int, result: MacroExpansionResult): JPanel {
        val panel = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
        }

        val title = if (result.macroName != null) {
            "@${result.macroName}"
        } else {
            CangJieMacroBundle.message(
                "macro.expansion.list.item.title",
                index + 1,
                result.startOffset,
                result.endOffset,
            )
        }
        val titleLabel = JBLabel(
            title,
            MacroExpansionStyle.macroIcon,
            SwingConstants.LEADING,
        ).apply {
            iconTextGap = JBUI.scale(MacroExpansionStyle.ICON_TEXT_GAP)
            toolTipText = title
        }

        val staleIndicator = MacroExpansionStaleIndicator(
            project,
            result.filePath,
            result.sourceDocumentModificationStamp,
        )
        staleIndicators += staleIndicator

        val header = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(titleLabel, BorderLayout.WEST)
            add(staleIndicator.label, BorderLayout.EAST)
        }
        panel.add(header, BorderLayout.NORTH)

        val codeView = MacroExpansionPreviewCode(project, result)
        codeView.render(MacroExpansionDrilldownView.from(result), navigator = null, stale = staleIndicator.isStale)
        codeView.editor.component.preferredSize = Dimension(
            JBUI.scale(650),
            minOf(JBUI.scale(320), codeView.preferredHeight()),
        )
        codeViews += codeView
        panel.add(codeView.editor.component, BorderLayout.CENTER)

        return panel
    }

    /** 首选可聚焦组件。 */
    fun getPreferredFocusableComponent(): JComponent = this

    /** 释放资源。 */
    fun dispose() {
        codeViews.forEach(MacroExpansionPreviewCode::dispose)
        codeViews.clear()
        staleIndicators.forEach(MacroExpansionStaleIndicator::dispose)
        staleIndicators.clear()
    }
}
