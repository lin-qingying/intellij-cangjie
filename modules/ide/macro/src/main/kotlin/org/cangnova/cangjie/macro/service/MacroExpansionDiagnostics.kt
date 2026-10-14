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
 */

package org.cangnova.cangjie.macro.service

import java.time.Instant
import java.util.ArrayDeque

/** 宏展开服务快照：引擎状态、缓存占用与最近请求记录。 */
data class MacroExpansionDiagnostics(
    val capturedAt: Instant,
    val engines: List<MacroEngineStatus>,
    val cacheStats: MacroCacheStatus,
    val recentRequests: List<MacroExpansionRequestLog>,
) {
    /** 生成可直接复制到问题报告中的纯文本快照。 */
    fun toReport(): String = buildString {
        appendLine("Macro expansion diagnostics")
        appendLine("Captured at: $capturedAt")
        appendLine("Engines:")
        if (engines.isEmpty()) {
            appendLine("  (none registered)")
        } else {
            engines.forEach { engine ->
                appendLine(
                    "  ${engine.engineId}: available=${engine.available}, " +
                        "default=${engine.isDefault}, active=${engine.isActive}"
                )
            }
        }
        appendLine(
            "Cache: singleMacroEntries=${cacheStats.singleMacroEntries}, " +
                "fileEntries=${cacheStats.fileEntries}"
        )
        appendLine("Recent requests (${recentRequests.size}):")
        if (recentRequests.isEmpty()) {
            appendLine("  (none)")
        } else {
            recentRequests.forEach { request ->
                appendLine(
                    "  ${request.startedAt} ${request.operation} ${request.filePath}: " +
                        "${request.outcome}, ${request.durationMs} ms, " +
                        "engine=${request.engineId ?: "unknown"}, " +
                        "macros=${request.macroCount}, recursive=${request.recursive}, " +
                        "timeoutMs=${request.timeoutMs}"
                )
                request.failureKind?.let { appendLine("    failureKind=$it") }
                request.failureMessage?.let { appendLine("    reason=${it.singleLine()}") }
            }
        }
    }

    private fun String.singleLine(): String = replace(Regex("[\\r\\n]+"), " ")
}

/** 一个已注册宏展开引擎在快照中的状态。 */
data class MacroEngineStatus(
    val engineId: String,
    val available: Boolean,
    val isDefault: Boolean,
    val isActive: Boolean,
)

/** 缓存的容量快照，不泄漏缓存服务的实现类型。 */
data class MacroCacheStatus(
    val singleMacroEntries: Int,
    val fileEntries: Int,
)

/** 单次展开请求的内存日志记录，不保留宏源码或生成文本。 */
data class MacroExpansionRequestLog(
    val startedAt: Instant,
    val operation: String,
    val filePath: String,
    val durationMs: Long,
    val outcome: Outcome,
    val engineId: String?,
    val macroCount: Int,
    val recursive: Boolean,
    val timeoutMs: Long,
    val failureKind: MacroFailureKind? = null,
    val failureMessage: String? = null,
) {
    enum class Outcome {
        SUCCESS,
        CACHE_HIT,
        COALESCED,
        FAILURE,
        CANCELED,
    }
}

/** 线程安全、按最新优先读取的有界请求历史。 */
internal class MacroExpansionRequestHistory(private val capacity: Int = 50) {

    private val entries = ArrayDeque<MacroExpansionRequestLog>()

    init {
        require(capacity > 0) { "Macro expansion request history capacity must be positive" }
    }

    @Synchronized
    fun add(entry: MacroExpansionRequestLog) {
        entries.addFirst(entry)
        while (entries.size > capacity) {
            entries.removeLast()
        }
    }

    @Synchronized
    fun snapshot(): List<MacroExpansionRequestLog> = entries.toList()
}
