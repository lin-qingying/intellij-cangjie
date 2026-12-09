package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.UIManager

/** 用带方向的父子连线展示选中阶段的 CFIR 节点结构。 */
internal class CfirTraceGraphPanel : JComponent() {
    private data class PositionedNode(
        val node: CfirTraceNode,
        val depth: Int,
        val x: Int,
        val y: Int,
    )

    private var snapshot: CfirTraceSnapshot? = null
    private var positionedNodes: List<PositionedNode> = emptyList()
    var onNodeSelected: ((CfirTraceNode) -> Unit)? = null

    init {
        background = UIManager.getColor("Panel.background") ?: Color.WHITE
        isOpaque = true
        toolTipText = " "
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                val selected = positionedNodes.lastOrNull { positioned ->
                    nodeBounds(positioned).contains(event.point)
                } ?: return
                onNodeSelected?.invoke(selected.node)
            }
        })
    }

    fun showSnapshot(value: CfirTraceSnapshot?) {
        snapshot = value
        positionedNodes = value?.let(::layoutNodes).orEmpty()
        val maxDepth = positionedNodes.maxOfOrNull(PositionedNode::depth) ?: 0
        val maxRows = positionedNodes.groupingBy(PositionedNode::depth).eachCount().values.maxOrNull() ?: 1
        preferredSize = Dimension(
            JBUI.scale(48) + (maxDepth + 1) * NODE_COLUMN_SPACING,
            JBUI.scale(80) + maxRows * NODE_ROW_SPACING,
        )
        revalidate()
        repaint()
    }

    override fun paintComponent(graphics: Graphics) {
        super.paintComponent(graphics)
        val g = graphics.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val current = snapshot ?: run {
                g.color = foreground
                g.drawString("选择一个阶段快照以查看 CFIR 节点关系", JBUI.scale(18), JBUI.scale(28))
                return
            }

            val positionsById = positionedNodes.associateBy { it.node.id }
            g.color = EDGE_COLOR
            g.stroke = BasicStroke(JBUI.scale(1.2f))
            positionedNodes.forEach { child ->
                val parent = child.node.parentId?.let(positionsById::get) ?: return@forEach
                val startX = parent.x + NODE_WIDTH
                val startY = parent.y + NODE_HEIGHT / 2
                val endX = child.x
                val endY = child.y + NODE_HEIGHT / 2
                val middleX = (startX + endX) / 2
                g.drawLine(startX, startY, middleX, startY)
                g.drawLine(middleX, startY, middleX, endY)
                g.drawLine(middleX, endY, endX, endY)
                g.fillPolygon(
                    intArrayOf(endX, endX - JBUI.scale(6), endX - JBUI.scale(6)),
                    intArrayOf(endY, endY - JBUI.scale(4), endY + JBUI.scale(4)),
                    3,
                )
            }

            positionedNodes.forEach { positioned -> paintNode(g, positioned) }
            if (current.nodes.size > positionedNodes.size) {
                g.color = foreground
                g.drawString(
                    "Showing ${positionedNodes.size} of ${current.nodes.size} nodes",
                    JBUI.scale(18),
                    height - JBUI.scale(12),
                )
            }
        } finally {
            g.dispose()
        }
    }

    override fun getToolTipText(event: MouseEvent): String? {
        val positioned = positionedNodes.lastOrNull { nodeBounds(it).contains(event.point) } ?: return null
        return buildString {
            append(positioned.node.kind)
            positioned.node.resolveState?.let { append(" · ").append(it) }
            positioned.node.target?.let { target ->
                target.startOffset?.let { append(" · offset ").append(it) }
            }
        }
    }

    private fun layoutNodes(value: CfirTraceSnapshot): List<PositionedNode> {
        val nodesById = value.nodes.associateBy(CfirTraceNode::id)
        val depths = HashMap<String, Int>()
        fun depth(node: CfirTraceNode): Int = depths.getOrPut(node.id) {
            node.parentId?.let(nodesById::get)?.let { depth(it) + 1 } ?: 0
        }

        val visible = value.nodes.take(MAX_VISIBLE_NODES)
        val rowByDepth = HashMap<Int, Int>()
        return visible.map { node ->
            val nodeDepth = depth(node)
            val row = rowByDepth[nodeDepth] ?: 0
            rowByDepth[nodeDepth] = row + 1
            PositionedNode(
                node = node,
                depth = nodeDepth,
                x = JBUI.scale(18) + nodeDepth * NODE_COLUMN_SPACING,
                y = JBUI.scale(22) + row * NODE_ROW_SPACING,
            )
        }
    }

    private fun paintNode(g: Graphics2D, positioned: PositionedNode) {
        val bounds = nodeBounds(positioned)
        g.color = if (positioned.depth == 0) ROOT_COLOR else NODE_COLOR
        g.fill(RoundRectangle2D.Float(bounds.x.toFloat(), bounds.y.toFloat(), bounds.width.toFloat(), bounds.height.toFloat(), 10f, 10f))
        g.color = NODE_BORDER_COLOR
        g.draw(RoundRectangle2D.Float(bounds.x.toFloat(), bounds.y.toFloat(), bounds.width.toFloat(), bounds.height.toFloat(), 10f, 10f))

        g.font = font.deriveFont(Font.PLAIN, JBUI.scale(11).toFloat())
        g.color = NODE_TEXT_COLOR
        val title = positioned.node.label.take(MAX_LABEL_LENGTH)
        g.drawString(title, bounds.x + JBUI.scale(8), bounds.y + JBUI.scale(18))
        positioned.node.resolveState?.let { state ->
            g.color = STATE_TEXT_COLOR
            g.font = font.deriveFont(Font.PLAIN, JBUI.scale(9).toFloat())
            g.drawString(state, bounds.x + JBUI.scale(8), bounds.y + JBUI.scale(34))
        }
    }

    private fun nodeBounds(positioned: PositionedNode) =
        java.awt.Rectangle(positioned.x, positioned.y, NODE_WIDTH, NODE_HEIGHT)

    companion object {
        private const val MAX_VISIBLE_NODES = 1_200
        private const val MAX_LABEL_LENGTH = 28
        private val NODE_WIDTH = JBUI.scale(190)
        private val NODE_HEIGHT = JBUI.scale(48)
        private val NODE_COLUMN_SPACING = JBUI.scale(250)
        private val NODE_ROW_SPACING = JBUI.scale(68)
        private val EDGE_COLOR = Color(0x8A, 0x94, 0xA6)
        private val ROOT_COLOR = Color(0xD7, 0xE7, 0xFF)
        private val NODE_COLOR = Color(0xF1, 0xF4, 0xF8)
        private val NODE_BORDER_COLOR = Color(0x9A, 0xA6, 0xB8)
        private val NODE_TEXT_COLOR = Color(0x24, 0x2A, 0x35)
        private val STATE_TEXT_COLOR = Color(0x55, 0x63, 0x75)
    }
}
