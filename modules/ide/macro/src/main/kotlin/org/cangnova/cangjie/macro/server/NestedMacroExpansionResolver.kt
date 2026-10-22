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
import org.cangnova.cangjie.macro.server.protocol.MacroMsgCodec
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.normalizeMacroLineSeparators

/**
 * 递归展开引擎共享的算法：生产环境提供 PSI/LSP 适配器，测试提供确定性协议响应。
 */
internal class NestedMacroExpansionResolver(
    private val extractCalls: (String, List<String>, Int) -> List<NestedMacroCall>,
    private val expandCalls: (List<MacroMsgCodec.MacroCallInfo>, Long, Int) -> List<MacroMsgCodec.ParsedMacroResult>,
    private val maxNestingDepth: Int = 5,
) {
    fun resolve(
        text: String,
        macroLibs: List<String>,
        parentNames: List<String>,
        depth: Int,
        timeoutMs: Long,
    ): NestedMacroExpansion {
        val normalizedText = normalizeMacroLineSeparators(text)
        if (depth > maxNestingDepth || normalizedText.isBlank()) {
            return NestedMacroExpansion(normalizedText, emptyList())
        }

        val extractedCalls = extractCalls(normalizedText, macroLibs, depth)
        if (extractedCalls.isEmpty()) return NestedMacroExpansion(normalizedText, emptyList())

        val calls = selectOutermostCalls(normalizedText, extractedCalls)

        val callInfos = calls.map { it.callInfo.copy(parentNames = parentNames) }
        val results = expandCalls(callInfos, timeoutMs, depth)
        check(results.size == calls.size) {
            "LSPMacroServer returned ${results.size} results for ${calls.size} nested macro calls"
        }
        val replacements = calls.zip(results)
            .filter { (_, result) -> result.isSuccess }
            .map { (call, result) ->
                val nested = resolve(
                    text = normalizeMacroLineSeparators(result.toExpandedText()),
                    macroLibs = macroLibs,
                    parentNames = parentNames + call.callInfo.idName,
                    depth = depth + 1,
                    timeoutMs = timeoutMs,
                )
                NestedMacroReplacement(call.startOffset, call.endOffset, call.callInfo.idName, nested)
            }

        if (replacements.isEmpty()) return NestedMacroExpansion(text, emptyList())

        val orderedReplacements = replacements.sortedBy { it.startOffset }

        // 逆序替换保留原始 PSI 偏移；贡献区间则按升序累计已替换文本的长度差。
        val expandedText = StringBuilder(normalizedText)
        orderedReplacements.asReversed().forEach { replacement ->
            expandedText.replace(replacement.startOffset, replacement.endOffset, replacement.expansion.text)
        }

        val contributions = buildList {
            var precedingShift = 0
            for (replacement in orderedReplacements) {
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
