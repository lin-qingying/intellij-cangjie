package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import org.cangnova.cangjie.cfir.CfirElement
import org.cangnova.cangjie.cfir.CfirElementWithResolveState
import org.cangnova.cangjie.cfir.declarations.resolvePhaseOrNull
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
        val siblingOrdinals = HashMap<String, Int>()
        var truncated = false

        val visitor = object : CfirDefaultVisitor<Unit, Unit>() {
            override fun visitElement(element: CfirElement, data: Unit) {
                if (nodes.size >= maxNodes) {
                    truncated = true
                    return
                }

                val kind = element.javaClass.simpleName.ifBlank { "CfirElement" }
                val source = element.source
                val startOffset = source?.startOffset
                val endOffset = source?.endOffset
                val parentId = parentStack.lastOrNull()
                val ordinalKey = listOf(parentId ?: target.stableId, kind, startOffset, endOffset).joinToString("|")
                val siblingOrdinal = siblingOrdinals[ordinalKey] ?: 0
                siblingOrdinals[ordinalKey] = siblingOrdinal + 1
                val nodeId = if (startOffset != null && endOffset != null) {
                    "${target.stableId}/$kind@$startOffset:$endOffset#$siblingOrdinal"
                } else {
                    "${parentId ?: target.stableId}/$kind#$siblingOrdinal"
                }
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
