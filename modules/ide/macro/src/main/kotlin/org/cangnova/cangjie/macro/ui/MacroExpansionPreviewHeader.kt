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

import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.JPanel
import javax.swing.JViewport
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable

/**
 * 宏展开预览的信息区。
 *
 * 信息区只负责「按顺序堆叠分区行」：元信息、贡献图例、下钻目标、路径面包屑。
 * 每个分区行由 [MacroExpansionWrapLayout] 按当前宽度换行；整个信息区放在
 * 无边框滚动视口里，窄窗或超长宏名撑高时由平台滚动条接管，代码区始终保留
 * 最小可读高度。
 *
 * 这里没有自绘胶囊或卡片：分区标题用弱化前景色的 `JBLabel`，值与操作使用
 * `JBLabel` / `JButton` / `ActionLink` 等平台控件，配色全部走主题。
 */
internal class MacroExpansionPreviewHeader : JPanel(BorderLayout()) {

    private val sections = SectionColumnPanel()
    private val scrollPane = JBScrollPane(
        sections,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
    )

    init {
        isOpaque = false
        border = JBUI.Borders.empty()
        scrollPane.apply {
            isOpaque = false
            border = JBUI.Borders.empty()
            viewport.isOpaque = false
            viewport.scrollMode = JViewport.BLIT_SCROLL_MODE
        }
        add(scrollPane, BorderLayout.CENTER)
    }

    /** 信息区首选高度跟随内容，但不超过 [MacroExpansionStyle.HEADER_MAX_HEIGHT]。 */
    override fun getPreferredSize(): Dimension {
        val width = availableWidth()
        return Dimension(width, preferredHeightForWidth(width))
    }

    /**
     * 在给定宽度下测量信息区高度。
     *
     * 用显式宽度而不是滚动视口的当前宽度：窗口刚被缩放时子项宽度还是上一轮的，
     * 父容器在布局中询问首选高度会得到错误结果；这里直接按目标宽度计算。
     */
    fun preferredHeightForWidth(width: Int): Int {
        val contentWidth = (width - insets.left - insets.right).coerceAtLeast(1)
        val contentHeight = (sections.layout as MacroExpansionSectionLayout)
            .heightForWidth(sections, contentWidth)
        return contentHeight.coerceAtMost(JBUI.scale(MacroExpansionStyle.HEADER_MAX_HEIGHT))
    }

    private fun availableWidth(): Int =
        (parent?.width ?: width).takeIf { it > 0 }
            ?: JBUI.scale(MacroExpansionStyle.PREFERRED_WIDTH - MacroExpansionStyle.HORIZONTAL_PADDING * 2)

    /** 按产品顺序替换信息分区，并让布局从新内容重新测量。 */
    fun setSections(newSections: List<javax.swing.JComponent>) {
        sections.removeAll()
        newSections.forEach { section ->
            section.isOpaque = false
            section.alignmentX = Component.LEFT_ALIGNMENT
            sections.add(section)
        }
        sections.revalidate()
        sections.repaint()
        revalidate()
    }

    /** 创建按当前行宽换行的分区行；操作栏可传入更紧的水平间距。 */
    companion object {
        fun wrappingRow(
            horizontalGap: Int = MacroExpansionStyle.ITEM_GAP,
            verticalGap: Int = MacroExpansionStyle.ROW_GAP,
        ): JPanel = JPanel(
            MacroExpansionWrapLayout(
                JBUI.scale(horizontalGap),
                JBUI.scale(verticalGap),
            )
        ).apply { isOpaque = false }
    }

    /** 分区容器：按视口宽度测量每个分区的实际行高。 */
    private class SectionColumnPanel : JPanel(MacroExpansionSectionLayout()), Scrollable {
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
            JBUI.scale(16)

        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
            visibleRect.height.coerceAtLeast(JBUI.scale(16))

        override fun getScrollableTracksViewportWidth(): Boolean = true

        override fun getScrollableTracksViewportHeight(): Boolean = false
    }
}
