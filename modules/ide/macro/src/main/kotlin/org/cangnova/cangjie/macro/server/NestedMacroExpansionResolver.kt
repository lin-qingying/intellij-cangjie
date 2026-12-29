/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.server

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.progress.ProgressManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.cangnova.cangjie.macro.server.protocol.MacroMsgCodec
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.MacroExpansionError
import org.cangnova.cangjie.macro.service.normalizeMacroLineSeparators

/**
 * 递归展开引擎共享的算法：生产环境提供 PSI/LSP 适配器，测试提供确定性协议响应。
 */
internal class NestedMacroExpansionResolver(
    private val extractCalls: (String, List<String>, Int) -> List<NestedMacroCall>,
    private val expandCalls: (List<MacroMsgCodec.MacroCallInfo>, Long, Int) -> List<MacroMsgCodec.ParsedMacroResult>,
    private val maxNestingDepth: Int = Int.MAX_VALUE,
) {
    fun resolve(
        text: String,
        macroLibs: List<String>,
        parentNames: List<String>,
        depth: Int,
        timeoutMs: Long,
    ): NestedMacroExpansion {
        require(timeoutMs > 0)
        val startedAt = System.nanoTime()
        fun remainingMillis(): Long {
            ProgressManager.checkCanceled()
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            if (elapsed >= timeoutMs) {
                throw LspMacroServerRequestTimeoutException(timeoutMs, TimeoutException("Nested macro expansion timed out"))
            }
            return timeoutMs - elapsed
        }

        // 显式栈保留逐层 parentNames 和贡献区间，不把有限嵌套深度当作语言限制或成功截断点。
        val frames = ArrayDeque<ExpansionFrame>()
        frames.addLast(ExpansionFrame(normalizeMacroLineSeparators(text), parentNames, depth))
        while (frames.isNotEmpty()) {
            remainingMillis()
            val frame = frames.last()
            if (frame.pending == null) {
                val extracted = if (frame.text.isBlank()) emptyList() else extractCalls(frame.text, macroLibs, frame.depth)
                remainingMillis()
                val calls = selectOutermostCalls(frame.text, extracted)
                check(calls.isEmpty() || frame.depth <= maxNestingDepth) {
                    "Nested macro expansion exceeds the configured maximum depth $maxNestingDepth"
                }
                val results = if (calls.isEmpty()) emptyList() else expandCalls(
                    calls.map { it.callInfo.copy(parentNames = frame.parentNames) }, remainingMillis(), frame.depth,
                )
                check(results.size == calls.size) {
                    "LSPMacroServer returned ${results.size} results for ${calls.size} nested macro calls"
                }
                frame.pending = calls.zip(results).onEach { (call, result) ->
                    requireSuccessfulMacroResult(call.callInfo.idName, result)
                }
            }
            val pending = checkNotNull(frame.pending)
            if (frame.next < pending.size) {
                val (call, result) = pending[frame.next]
                frame.next++
                frames.addLast(ExpansionFrame(
                    normalizeMacroLineSeparators(result.toExpandedText()),
                    frame.parentNames + call.callInfo.idName,
                    frame.depth + 1,
                    call,
                ))
                continue
            }
            val expansion = combineExpansions(frame.text, frame.replacements, frame.depth)
            remainingMillis()
            frames.removeLast()
            if (frames.isEmpty()) return expansion
            val call = checkNotNull(frame.producingCall)
            frames.last().replacements += NestedMacroReplacement(call.startOffset, call.endOffset, call.callInfo.idName, expansion)
        }
        error("The root expansion frame must produce a result")
    }

    private fun combineExpansions(
        text: String,
        replacements: List<NestedMacroReplacement>,
        depth: Int,
    ): NestedMacroExpansion {
        val orderedReplacements = replacements.sortedBy { it.startOffset }
        // 逆序替换保留原始 PSI 偏移；贡献区间则按升序累计已替换文本的长度差。
        val expandedText = StringBuilder(text)
        orderedReplacements.asReversed().forEach { replacement ->
            ProgressManager.checkCanceled()
            expandedText.replace(replacement.startOffset, replacement.endOffset, replacement.expansion.text)
        }

        val contributions = buildList {
            var precedingShift = 0
            for (replacement in orderedReplacements) {
                ProgressManager.checkCanceled()
                val expandedStart = replacement.startOffset + precedingShift
                val expandedEnd = expandedStart + replacement.expansion.text.length
                if (expandedStart < expandedEnd) {
                    add(
                        MacroExpansionContribution(
                            TextRange(expandedStart, expandedEnd),
                            replacement.macroName,
                            expansionDepth = depth,
                        )
                    )
                }
                replacement.expansion.contributions.forEach { child ->
                    ProgressManager.checkCanceled()
                    add(
                        child.copy(
                            textRange = TextRange(
                                child.textRange.startOffset + expandedStart,
                                child.textRange.endOffset + expandedStart,
                            )
                        )
                    )
                }
                precedingShift += replacement.expansion.text.length - (replacement.endOffset - replacement.startOffset)
            }
        }

        return NestedMacroExpansion(normalizeMacroLineSeparators(expandedText.toString()), contributions)
    }

    private class ExpansionFrame(
        val text: String,
        val parentNames: List<String>,
        val depth: Int,
        val producingCall: NestedMacroCall? = null,
    ) {
        var pending: List<Pair<NestedMacroCall, MacroMsgCodec.ParsedMacroResult>>? = null
        var next: Int = 0
        val replacements = mutableListOf<NestedMacroReplacement>()
    }

    /** 同一轮只提交最外层调用；它的展开结果会重新解析并处理内部调用。 */
    private fun selectOutermostCalls(text: String, calls: List<NestedMacroCall>): List<NestedMacroCall> {
        calls.forEach { call ->
            require(call.startOffset >= 0 && call.endOffset <= text.length && call.startOffset < call.endOffset) {
                "Nested macro range is outside the source text: ${call.startOffset}..${call.endOffset}"
            }
        }

        val orderedCalls = calls.sortedWith(compareBy<NestedMacroCall> { it.startOffset }.thenByDescending { it.endOffset })
        val outermostCalls = mutableListOf<NestedMacroCall>()
        for (call in orderedCalls) {
            val containingCall = outermostCalls.lastOrNull()?.takeIf {
                call.startOffset < it.endOffset && call.endOffset <= it.endOffset
            }
            if (containingCall != null) continue

            val previousCall = outermostCalls.lastOrNull()
            require(previousCall == null || previousCall.endOffset <= call.startOffset) {
                "Nested macro calls have crossing ranges: ${previousCall?.callInfo?.idName} and ${call.callInfo.idName}"
            }
            outermostCalls += call
        }
        return outermostCalls
    }

    private data class NestedMacroReplacement(
        val startOffset: Int,
        val endOffset: Int,
        val macroName: String,
        val expansion: NestedMacroExpansion,
    )
}

internal data class NestedMacroCall(
    val callInfo: MacroMsgCodec.MacroCallInfo,
    val startOffset: Int,
    val endOffset: Int,
)

internal data class NestedMacroExpansion(
    val text: String,
    val contributions: List<MacroExpansionContribution>,
)

/** Native 子宏失败会使父宏失败；协议失败不能过滤成已完成的文本产品。 */
internal fun requireSuccessfulMacroResult(name: String, result: MacroMsgCodec.ParsedMacroResult) {
    if (result.isSuccess) return
    val reason = result.diagnostics.joinToString("\n") { diagnostic ->
        listOf(diagnostic.message, diagnostic.hint).filter(String::isNotBlank).joinToString("\n")
    }.ifEmpty { "Macro result status=${result.status}" }
    throw MacroExpansionError.ExpansionFailed(name, reason)
}
