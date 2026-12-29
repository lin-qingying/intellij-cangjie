package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import org.cangnova.cangjie.cfir.CfirElement
import org.cangnova.cangjie.cfir.CfirElementWithResolveState
import org.cangnova.cangjie.cfir.declarations.resolvePhaseOrNull
import org.cangnova.cangjie.cfir.expressions.CfirLazyBlock
import org.cangnova.cangjie.cfir.expressions.CfirLazyExpression
import org.cangnova.cangjie.cfir.renderer.CfirRenderer
import org.cangnova.cangjie.cfir.visitors.CfirDefaultVisitor
import java.util.ArrayDeque

/** 在 IDE 工具侧将当前 CFIR 状态冻结成可序列化的树快照。 */
internal class CfirTraceSnapshotBuilder(
    private val maxNodes: Int = 12_000,
    private val maxRenderedCharacters: Int = 120_000,
) {
    fun build(
        traceId: String,
        ordinal: Int,
        eventId: Long,
        phase: String,
        target: CfirTraceTarget,
        root: CfirElement,
    ): CfirTraceSnapshot {
        val nodes = ArrayList<CfirTraceNode>(minOf(maxNodes, 1_024))
        val parentStack = ArrayDeque<String>()
        val idOrdinals = HashMap<String, Int>()
        var truncated = false

        val visitor = object : CfirDefaultVisitor<Unit, Unit>() {
            override fun visitElement(element: CfirElement, data: Unit) {
                if (nodes.size >= maxNodes) {
                    truncated = true
                    return
                }

                val kind = element.javaClass.simpleName.ifBlank { "CfirElement" }
                // LazyBlock没有可读取的source槽；原始阶段保留该叶节点，不为可视化物化正文。
                val source = if (element is CfirLazyBlock) null else element.source
                val startOffset = source?.startOffset
                val endOffset = source?.endOffset
                val parentId = parentStack.lastOrNull()
                // 序号键必须与最终 nodeId 前缀一致：不同父节点下的同类型同偏移节点
                // （例如合成表达式或共享源码区间的类型引用）若只按 parentId 计数，会在拼出 nodeId 时发生 ID 碰撞。
                val baseId = if (startOffset != null && endOffset != null) {
                    "${target.stableId}/$kind@$startOffset:$endOffset"
                } else {
                    "${parentId ?: target.stableId}/$kind"
                }
                val ordinalForId = idOrdinals[baseId] ?: 0
                idOrdinals[baseId] = ordinalForId + 1
                val nodeId = "$baseId#$ordinalForId"
                val nodeTarget = target.copy(
                    stableId = nodeId,
                    declarationKind = kind,
                    startOffset = startOffset,
                    endOffset = endOffset,
                )
                val resolveState = (element as? CfirElementWithResolveState)?.resolvePhaseOrNull?.name
                val attributes = buildMap {
                    source?.kind?.let { put("sourceKind", it.javaClass.simpleName) }
                    resolveState?.let { put("resolvePhase", it) }
                    if (element is CfirLazyBlock || element is CfirLazyExpression) {
                        put("materialization", "LAZY")
                    }
                }
                nodes += CfirTraceNode(
                    id = nodeId,
                    parentId = parentId,
                    kind = kind,
                    label = buildString {
                        append(kind)
                        if (startOffset != null && endOffset != null) append(" [$startOffset..$endOffset]")
                    },
                    target = nodeTarget,
                    resolveState = resolveState,
                    attributes = attributes,
                )

                parentStack.addLast(nodeId)
                try {
                    element.acceptChildren(this, data)
                } finally {
                    parentStack.removeLast()
                }
            }
        }

        root.accept(visitor, Unit)
        val fullText = if (truncated) {
            "CFIR text omitted because the snapshot node budget was reached."
        } else {
            CfirRenderer.withReadability().renderElementAsString(root)
        }
        val renderedText = if (fullText.length > maxRenderedCharacters) {
            fullText.take(maxRenderedCharacters) + "\n… rendered CFIR text truncated …"
        } else {
            fullText
        }
        return CfirTraceSnapshot(
            id = "$traceId:snapshot:$ordinal",
            eventId = eventId,
            phase = phase,
            target = target,
            nodes = nodes.toList(),
            renderedText = renderedText,
        )
    }
}
