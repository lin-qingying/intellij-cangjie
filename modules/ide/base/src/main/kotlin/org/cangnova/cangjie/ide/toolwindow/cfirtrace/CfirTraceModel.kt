package org.cangnova.cangjie.ide.toolwindow.cfirtrace

/** 可独立保存和回放的 CFIR 可视化工件格式。 */
internal object CfirTraceSchema {
    const val CURRENT_VERSION: Int = 1
    const val FILE_EXTENSION: String = "cjtrace"
}

internal enum class CfirTraceEventKind {
    TOOL_RUN,
    PIPELINE_STAGE,
    RESOLVE_PHASE,
    DIAGNOSTIC,
}

internal enum class CfirTraceOutcome {
    SUCCEEDED,
    FAILED,
    CANCELLED,
}

/** 工件只保存标量定位信息，不保留 PSI、symbol 或 CFIR 对象。 */
internal data class CfirTraceTarget(
    val stableId: String,
    val filePath: String? = null,
    val declarationKind: String? = null,
    val declarationName: String? = null,
    val startOffset: Int? = null,
    val endOffset: Int? = null,
)

internal data class CfirTraceEvent(
    val id: Long,
    val parentId: Long?,
    val sequence: Long,
    val kind: CfirTraceEventKind,
    val name: String,
    val phase: String?,
    val target: CfirTraceTarget?,
    val attributes: Map<String, String>,
    val startedAtEpochMillis: Long,
    val elapsedNanos: Long,
    val outcome: CfirTraceOutcome,
    val failureType: String? = null,
    val failureMessage: String? = null,
)

internal data class CfirTraceNode(
    val id: String,
    val parentId: String?,
    val kind: String,
    val label: String,
    val target: CfirTraceTarget? = null,
    val resolveState: String? = null,
    val attributes: Map<String, String> = emptyMap(),
)

internal data class CfirTraceSnapshot(
    val id: String,
    val eventId: Long,
    val phase: String,
    val target: CfirTraceTarget,
    val nodes: List<CfirTraceNode>,
    val renderedText: String,
)

internal data class CfirTraceDependency(
    val sourceTargetId: String,
    val targetTargetId: String,
    val triggeredByEventId: Long?,
    val reason: String? = null,
)

internal data class CfirTraceDiagnostic(
    val id: String,
    val eventId: Long?,
    val factoryName: String,
    val severity: String,
    val message: String,
    val target: CfirTraceTarget?,
)

internal data class CfirTraceArtifact(
    val schemaVersion: Int,
    val traceId: String,
    val startedAtEpochMillis: Long,
    val completedAtEpochMillis: Long,
    val events: List<CfirTraceEvent>,
    val snapshots: List<CfirTraceSnapshot>,
    val dependencies: List<CfirTraceDependency>,
    val diagnostics: List<CfirTraceDiagnostic>,
    val truncationReason: String? = null,
)
