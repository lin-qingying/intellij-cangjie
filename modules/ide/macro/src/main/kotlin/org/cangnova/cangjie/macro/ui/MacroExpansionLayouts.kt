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

import com.intellij.util.ui.JBUI
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.LayoutManager2
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.JLabel

/** 依次摆放信息分区；每个分区先按容器宽度定宽，再取该宽度下的首选高度。 */
internal class MacroExpansionSectionLayout : LayoutManager2 {

    override fun addLayoutComponent(component: Component, constraints: Any?) = Unit

    override fun addLayoutComponent(name: String?, component: Component) = Unit

    override fun removeLayoutComponent(component: Component) = Unit

    override fun preferredLayoutSize(target: Container): Dimension = measure(target, targetWidth(target))

    override fun minimumLayoutSize(target: Container): Dimension = measure(target, targetWidth(target))

    override fun maximumLayoutSize(target: Container): Dimension = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)

    override fun getLayoutAlignmentX(target: Container): Float = 0f

    override fun getLayoutAlignmentY(target: Container): Float = 0f

    override fun invalidateLayout(target: Container) = Unit

    /** 按指定内容宽度测量分区总高度（纯测量，不修改任何子项 bounds）。 */
    fun heightForWidth(target: Container, width: Int): Int = measure(target, width).height

    override fun layoutContainer(target: Container) {
        synchronized(target.treeLock) {
            val insets = target.insets
            val width = (target.width - insets.left - insets.right).coerceAtLeast(1)
            val gap = JBUI.scale(MacroExpansionStyle.SECTION_GAP)
            var y = insets.top

            target.components.filter(Component::isVisible).forEachIndexed { index, child ->
                if (index > 0) y += gap
                val height = heightForWidth(child, width)
                child.setBounds(insets.left, y, width, height)
                y += height
            }
        }
    }

    private fun measure(target: Container, width: Int): Dimension {
        synchronized(target.treeLock) {
            val insets = target.insets
            val availableWidth = (width - insets.left - insets.right).coerceAtLeast(1)
            val gap = JBUI.scale(MacroExpansionStyle.SECTION_GAP)
            val visible = target.components.filter(Component::isVisible)
            val height = visible.sumOf { child -> heightForWidth(child, availableWidth) } +
                (visible.size - 1).coerceAtLeast(0) * gap
            return Dimension(width, height + insets.top + insets.bottom)
        }
    }

    /**
     * 测量分区在当前宽度下的高度。
     *
     * 纯测量：不修改子分区的 bounds——`getPreferredSize()` 可能在布局之后被调用，
     * 若测量顺手把子项高度清零，控件会停在 0 高度上，直到下一次完整布局。
     */
    private fun heightForWidth(child: Component, width: Int): Int {
        val container = child as? Container
        val wrapLayout = container?.layout as? MacroExpansionWrapLayout
        if (container != null && wrapLayout != null) {
            return wrapLayout.sizeForWidth(container, width, useMinimumSize = false).height.coerceAtLeast(0)
        }
        return child.preferredSize.height.coerceAtLeast(0)
    }

    private fun targetWidth(target: Container): Int =
        target.width.takeIf { it > 0 } ?: JBUI.scale(DEFAULT_MEASURE_WIDTH)

    private companion object {
        const val DEFAULT_MEASURE_WIDTH: Int =
            MacroExpansionStyle.PREFERRED_WIDTH - MacroExpansionStyle.HORIZONTAL_PADDING * 2
    }
}

/**
 * 按实际容器宽度换行的行布局。
 *
 * [java.awt.FlowLayout] 只报告「所有子项在同一行」的首选高度，无法把窄窗换行后的
 * 真实高度反馈给外部分区布局；此布局器统一负责测量、摆放，并在子项被裁切时把完整
 * 文本暴露给辅助技术 / 悬浮提示。
 */
internal class MacroExpansionWrapLayout(
    private val horizontalGap: Int,
    private val verticalGap: Int,
) : LayoutManager2 {

    private data class Row(val components: List<Component>, val height: Int)

    private data class FullTextTooltipState(
        val originalTooltip: String?,
        val generatedTooltip: String,
    )

    init {
        require(horizontalGap >= 0) { "horizontalGap must be non-negative" }
        require(verticalGap >= 0) { "verticalGap must be non-negative" }
    }

    override fun addLayoutComponent(component: Component, constraints: Any?) = Unit

    override fun addLayoutComponent(name: String?, component: Component) = Unit

    override fun removeLayoutComponent(component: Component) = Unit

    override fun preferredLayoutSize(target: Container): Dimension =
        measure(target, targetWidth(target), useMinimumSize = false)

    override fun minimumLayoutSize(target: Container): Dimension =
        measure(target, targetWidth(target), useMinimumSize = true)

    override fun maximumLayoutSize(target: Container): Dimension = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)

    override fun getLayoutAlignmentX(target: Container): Float = 0f

    override fun getLayoutAlignmentY(target: Container): Float = 0f

    override fun invalidateLayout(target: Container) = Unit

    /** 按指定内容宽度测量行高（不修改任何子项 bounds），供外层分区布局使用。 */
    fun sizeForWidth(target: Container, width: Int, useMinimumSize: Boolean = false): Dimension =
        measure(target, width, useMinimumSize)

    override fun layoutContainer(target: Container) {
        synchronized(target.treeLock) {
            val insets = target.insets
            val availableWidth = (target.width - insets.left - insets.right).coerceAtLeast(1)
            var rowTop = insets.top

            rows(target, availableWidth, useMinimumSize = false).forEach { row ->
                var left = insets.left
                row.components.forEachIndexed { index, component ->
                    val preferred = component.preferredSize
                    val width = preferred.width.coerceAtMost(availableWidth)
                    val height = preferred.height.coerceAtMost(row.height)
                    exposeCompleteTextWhenClipped(component, preferred.width, availableWidth)
                    component.setBounds(
                        left,
                        rowTop + (row.height - height) / 2,
                        width,
                        height,
                    )
                    left += width
                    if (index != row.components.lastIndex) left += horizontalGap
                }
                rowTop += row.height + verticalGap
            }
        }
    }

    private fun measure(target: Container, width: Int, useMinimumSize: Boolean): Dimension {
        synchronized(target.treeLock) {
            val insets = target.insets
            val availableWidth = (width - insets.left - insets.right).coerceAtLeast(1)
            val rows = rows(target, availableWidth, useMinimumSize)
            val height = rows.sumOf { it.height } + (rows.size - 1).coerceAtLeast(0) * verticalGap
            return Dimension(width, height + insets.top + insets.bottom)
        }
    }

    private fun targetWidth(target: Container): Int =
        target.width.takeIf { it > 0 } ?: JBUI.scale(DEFAULT_MEASURE_WIDTH)

    private fun rows(target: Container, availableWidth: Int, useMinimumSize: Boolean): List<Row> {
        val result = mutableListOf<Row>()
        var components = mutableListOf<Component>()
        var rowWidth = 0
        var rowHeight = 0

        fun appendRow() {
            if (components.isNotEmpty()) {
                result += Row(components, rowHeight)
                components = mutableListOf()
                rowWidth = 0
                rowHeight = 0
            }
        }

        target.components.filter(Component::isVisible).forEach { component ->
            val size = sizeOf(component, useMinimumSize)
            val width = size.width.coerceAtMost(availableWidth)
            val requiredWidth = width + if (components.isEmpty()) 0 else horizontalGap
            if (components.isNotEmpty() && rowWidth + requiredWidth > availableWidth) appendRow()

            if (components.isNotEmpty()) rowWidth += horizontalGap
            rowWidth += width
            rowHeight = rowHeight.coerceAtLeast(size.height)
            components += component
        }
        appendRow()
        return result
    }

    private fun sizeOf(component: Component, useMinimumSize: Boolean): Dimension =
        (if (useMinimumSize) component.minimumSize else component.preferredSize).let {
            Dimension(it.width.coerceAtLeast(0), it.height.coerceAtLeast(0))
        }

    /**
     * 被窄视口裁切时，同时保留屏幕阅读器名称和可查看的完整悬浮文本。
     *
     * 生成的 tooltip 通过 client property 记录原始值，重复测量只会得到同一份 HTML，
     * 不会层层嵌套；宽度恢复后还原调用方设置的原始 tooltip。
     */
    private fun exposeCompleteTextWhenClipped(component: Component, preferredWidth: Int, availableWidth: Int) {
        val text = when (component) {
            is JLabel -> component.text
            is AbstractButton -> component.text
            else -> null
        }?.takeIf(String::isNotBlank)
        val swingComponent = component as? JComponent ?: return
        val accessibleName = text ?: (swingComponent as? AbstractButton)?.toolTipText
        if (!accessibleName.isNullOrBlank()) {
            swingComponent.accessibleContext.accessibleName = accessibleName
        }
        if (text == null) return

        val previousState = swingComponent.getClientProperty(FULL_TEXT_TOOLTIP_STATE_KEY) as? FullTextTooltipState
        val currentTooltip = swingComponent.toolTipText
        val originalTooltip = if (previousState != null && currentTooltip == previousState.generatedTooltip) {
            previousState.originalTooltip
        } else {
            currentTooltip
        }

        if (preferredWidth <= availableWidth) {
            if (previousState != null && currentTooltip == previousState.generatedTooltip) {
                swingComponent.toolTipText = previousState.originalTooltip
            }
            swingComponent.putClientProperty(FULL_TEXT_TOOLTIP_STATE_KEY, null)
            return
        }

        val tooltipText = when {
            originalTooltip.isNullOrBlank() -> text
            originalTooltip.contains(text) -> text
            else -> "$originalTooltip\n$text"
        }
        val generatedTooltip = "<html><div style=\"width: 520px\">${tooltipText.toHtmlText()}</div></html>"
        swingComponent.toolTipText = generatedTooltip
        swingComponent.putClientProperty(
            FULL_TEXT_TOOLTIP_STATE_KEY,
            FullTextTooltipState(originalTooltip, generatedTooltip),
        )
    }

    private fun String.toHtmlText(): String = replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\n", "<br>")

    private companion object {
        const val FULL_TEXT_TOOLTIP_STATE_KEY: String = "org.cangnova.cangjie.macro.fullTextTooltipState"
        const val DEFAULT_MEASURE_WIDTH: Int =
            MacroExpansionStyle.PREFERRED_WIDTH - MacroExpansionStyle.HORIZONTAL_PADDING * 2
    }
}
