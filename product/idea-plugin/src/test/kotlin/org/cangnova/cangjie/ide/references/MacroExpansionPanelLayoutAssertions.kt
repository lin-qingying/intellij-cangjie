package org.cangnova.cangjie.ide.references

import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import org.cangnova.cangjie.macro.ui.MacroExpansionPanel
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Swing 几何回归断言：不依赖 popup 显示器、DPI 截图或主题像素。 */
internal object MacroExpansionPanelLayoutAssertions {
    fun layoutAtPreferredSize(panel: MacroExpansionPanel) {
        panel.setSize(panel.preferredSize)
        panel.revalidate()
        layoutRecursively(panel)
    }

    fun assertResponsiveLayout(panel: MacroExpansionPanel, requireVerticalScroll: Boolean = false) {
        val preferredSize = panel.preferredSize
        val originalSize = panel.size
        val minimumHeight = panel.minimumSize.height
        val layout = panel.layout as BorderLayout
        val header = assertNotNull(layout.getLayoutComponent(BorderLayout.NORTH))
        val editor = assertNotNull(layout.getLayoutComponent(BorderLayout.CENTER))
        val scrollPane = assertNotNull(findScrollPane(header))
        val headerContent = assertNotNull(scrollPane.viewport.view as? JComponent)
        val originalScrollValue = scrollPane.verticalScrollBar.value
        // 1000 与 MacroExpansionStyle.PREFERRED_WIDTH 对齐；测试模块无法访问 internal 常量。
        val testSizes = listOf(
            1000 to preferredSize.height.coerceAtLeast(minimumHeight),
            360 to preferredSize.height.coerceAtLeast(minimumHeight),
            320 to preferredSize.height.coerceAtLeast(minimumHeight),
            320 to minimumHeight,
            1000 to preferredSize.height.coerceAtLeast(minimumHeight),
            320 to minimumHeight,
        )

        assertTrue(
            minimumHeight >= JBUI.scale(300),
            "面板最小高度必须为信息视口和代码编辑器保留各自的最小空间；实际=$minimumHeight。",
        )

        try {
            testSizes.forEach { (logicalWidth, height) ->
                panel.setSize(JBUI.scale(logicalWidth), height)
                panel.revalidate()
                layoutRecursively(panel)

                val viewport = scrollPane.viewport
                assertEquals(
                    viewport.extentSize.width,
                    headerContent.width,
                    "宏信息视图必须跟随滚动视口宽度；面板宽度=${panel.width}。",
                )
                assertTrue(
                    editor.height >= JBUI.scale(140),
                    "窄或矮弹窗中编辑器仍须保留最小可读高度；实际=${editor.height}，面板=${panel.width}x${panel.height}。",
                )

                val controls = textControls(headerContent)
                assertTrue(controls.isNotEmpty(), "宏信息视图至少应包含一个可读文本控件。")
                assertHeaderChildrenFit(headerContent)
                assertClippedTextRemainsAccessible(controls, headerContent)
                assertViewportEndpointsAreReachable(
                    scrollPane,
                    headerContent,
                    controls,
                    requireVerticalScroll && logicalWidth <= 360,
                )
            }
        } finally {
            // 测试可能从未给面板设置过尺寸（0x0）；此时恢复到首选尺寸，
            // 让后续断言仍看到「正常宽度」档的信息行与文字按钮。
            panel.setSize(if (originalSize.width > 0 && originalSize.height > 0) originalSize else preferredSize)
            panel.revalidate()
            layoutRecursively(panel)
            scrollPane.verticalScrollBar.value = originalScrollValue
        }
    }

    fun assertScrollableContentRemainsReachable(panel: MacroExpansionPanel) {
        assertResponsiveLayout(panel, requireVerticalScroll = true)
    }

    fun assertNarrowLayoutAndScrollReachability(panel: MacroExpansionPanel) {
        val originalSize = panel.size
        val layout = panel.layout as BorderLayout
        val header = assertNotNull(layout.getLayoutComponent(BorderLayout.NORTH))
        val editor = assertNotNull(layout.getLayoutComponent(BorderLayout.CENTER))
        val scrollPane = assertNotNull(findScrollPane(header))
        val headerContent = assertNotNull(scrollPane.viewport.view as? JComponent)
        val originalScrollValue = scrollPane.verticalScrollBar.value

        try {
            panel.setSize(JBUI.scale(320), panel.minimumSize.height)
            panel.revalidate()
            layoutRecursively(panel)

            assertTrue(
                editor.height >= JBUI.scale(140),
                "下钻层窄窗中代码编辑器仍须保留最小可读高度；实际=${editor.height}。",
            )
            val controls = textControls(headerContent)
            assertTrue(controls.isNotEmpty(), "每个下钻层都必须保留可操作的头部控件。")
            assertHeaderChildrenFit(headerContent)
            assertClippedTextRemainsAccessible(controls, headerContent)
            assertViewportEndpointsAreReachable(
                scrollPane,
                headerContent,
                controls,
                requireVerticalScroll = true,
            )
        } finally {
            // 测试可能从未给面板设置过尺寸（0x0）；此时恢复到首选尺寸，
            // 让后续断言仍看到「正常宽度」档的信息行与文字按钮。
            panel.setSize(if (originalSize.width > 0 && originalSize.height > 0) originalSize else panel.preferredSize)
            panel.revalidate()
            layoutRecursively(panel)
            scrollPane.verticalScrollBar.value = originalScrollValue
        }
    }

    private fun findScrollPane(component: Component): JScrollPane? {
        if (component is JScrollPane) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::findScrollPane)
    }

    private fun layoutRecursively(container: Container) {
        container.doLayout()
        container.components.filterIsInstance<Container>().forEach(::layoutRecursively)
    }

    private fun textControls(container: Container): List<Component> = buildList {
        container.components.forEach { child ->
            if (child.isVisible && (child is JBLabel || child is AbstractButton)) add(child)
            if (child is Container) addAll(textControls(child))
        }
    }

    private fun assertHeaderChildrenFit(container: Container) {
        val controls = container.components.filter { it.isVisible && (it is JBLabel || it is AbstractButton) }
        controls.forEach { child ->
            val bounds = child.bounds
            assertTrue(
                bounds.width > 0 && bounds.height > 0,
                "宏预览信息控件必须具有可见尺寸：${child.javaClass.simpleName}，父容器=${container.javaClass.simpleName}。",
            )
            assertTrue(
                Rectangle(0, 0, container.width, container.height).contains(bounds),
                "宏预览信息控件必须完整位于其布局行内：bounds=$bounds，" +
                    "父容器=${container.javaClass.simpleName}=${container.width}x${container.height}。",
            )
        }
        controls.forEachIndexed { index, first ->
            controls.drop(index + 1).forEach { second ->
                assertTrue(
                    !first.bounds.intersects(second.bounds),
                    "同一宏预览信息行中的控件不得重叠：${first.bounds} 与 ${second.bounds}。",
                )
            }
        }

        container.components.filterIsInstance<Container>().forEach(::assertHeaderChildrenFit)
    }

    private fun assertClippedTextRemainsAccessible(controls: List<Component>, headerContent: Container) {
        val originalTooltips = controls
            .filter { it.width < it.preferredSize.width }
            .associateWith { (it as? javax.swing.JComponent)?.toolTipText }
        repeat(2) {
            layoutRecursively(headerContent)
            originalTooltips.forEach { (control, tooltip) ->
                assertEquals(
                    tooltip,
                    (control as? javax.swing.JComponent)?.toolTipText,
                    "重复测量不能层层嵌套超宽文本的 tooltip：${controlText(control)}",
                )
            }
        }

        controls.forEach { control ->
            val text = when (control) {
                is JBLabel -> control.text
                is AbstractButton -> control.text
                else -> null
            }?.takeIf(String::isNotBlank) ?: return@forEach
            if (control.width >= control.preferredSize.width) return@forEach

            assertEquals(
                text,
                (control as? javax.swing.JComponent)?.accessibleContext?.accessibleName,
                "被窄视口裁切的文本必须完整暴露给辅助技术。控件=$text",
            )
            val tooltip = (control as? javax.swing.JComponent)?.toolTipText.orEmpty()
            val htmlText = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            assertTrue(
                tooltip.contains(text) || tooltip.contains(htmlText),
                "被窄视口裁切的文本必须能通过悬浮提示读出全文。控件=$text，tooltip=$tooltip",
            )
            assertEquals(
                1,
                Regex("<html>", RegexOption.IGNORE_CASE).findAll(tooltip).count(),
                "超宽文本的悬浮提示只能有一层 HTML 文档包装。控件=$text，tooltip=$tooltip",
            )
        }
    }

    private fun assertViewportEndpointsAreReachable(
        scrollPane: JScrollPane,
        headerContent: JComponent,
        controls: List<Component>,
        requireVerticalScroll: Boolean,
    ) {
        val viewport = scrollPane.viewport
        val scrollBar = scrollPane.verticalScrollBar
        if (controls.isEmpty()) return

        scrollBar.value = scrollBar.minimum
        layoutRecursively(scrollPane)
        assertControlFullyVisible(controls.first(), headerContent, viewport, "header 顶部")

        val requiresScroll = headerContent.height > viewport.extentSize.height
        assertTrue(
            !requireVerticalScroll || requiresScroll,
            "多层宏信息应产生可滚动内容；content=${headerContent.height}px，viewport=${viewport.extentSize.height}px。",
        )

        scrollBar.value = (scrollBar.maximum - scrollBar.visibleAmount).coerceAtLeast(scrollBar.minimum)
        layoutRecursively(scrollPane)
        assertControlFullyVisible(controls.last(), headerContent, viewport, "header 底部")

        controls.forEach { control ->
            val bounds = SwingUtilities.convertRectangle(control.parent, control.bounds, headerContent)
            headerContent.scrollRectToVisible(bounds)
            layoutRecursively(scrollPane)
            assertControlFullyVisible(control, headerContent, viewport, "逐项滚动")
        }
    }

    private fun assertControlFullyVisible(
        control: Component,
        headerContent: Container,
        viewport: javax.swing.JViewport,
        phase: String,
    ) {
        val bounds = SwingUtilities.convertRectangle(control.parent, control.bounds, headerContent)
        assertTrue(
            viewport.viewRect.contains(bounds),
            "$phase 控件必须完整处于当前滚动视口内：text=${controlText(control)}，control=$bounds，viewport=${viewport.viewRect}。",
        )
    }

    private fun controlText(control: Component): String = when (control) {
        is JBLabel -> control.text
        is AbstractButton -> control.text
        else -> control.javaClass.simpleName
    }
}
