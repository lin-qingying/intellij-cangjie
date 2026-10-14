/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.util.TextRange
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroLineAnchor

/**
 * 当前预览层级的代码、嵌套贡献区间与源位置锚点。
 *
 * 每次进入一个宏贡献区间时，后代区间会相对当前文本重新计偏移；因此面板始终
 * 使用同一套高亮、锚点和导航逻辑，不需要重跑已经成功的宏展开。
 */
internal data class MacroExpansionDrilldownView(
    val text: String,
    val macroName: String?,
    val contributions: List<MacroExpansionContribution>,
    val lineAnchors: List<MacroLineAnchor>,
) {
    /** 当前层下一层可进入的宏贡献，按生成文本中的位置排序。 */
    val nestedContributions: List<MacroExpansionContribution>
        get() = contributions
            .filter { it.expansionDepth == 1 }
            .sortedBy { it.textRange.startOffset }

    /** 进入一个直接嵌套宏生成片段，并把后代偏移与层级归一到新视图。 */
    fun enter(contribution: MacroExpansionContribution): MacroExpansionDrilldownView {
        require(contribution in nestedContributions) {
            "Only a direct nested contribution can be entered from the current expansion view."
        }
        val range = contribution.textRange
        require(range.startOffset >= 0 && range.startOffset < range.endOffset && range.endOffset <= text.length) {
            "Nested macro contribution range must fit within the current expansion text."
        }

        val descendants = contributions.asSequence()
            .filter { child ->
                child.expansionDepth > contribution.expansionDepth &&
                    child.textRange.startOffset >= range.startOffset &&
                    child.textRange.endOffset <= range.endOffset
            }
            .map { child ->
                child.copy(
                    textRange = TextRange(
                        child.textRange.startOffset - range.startOffset,
                        child.textRange.endOffset - range.startOffset,
                    ),
                    expansionDepth = child.expansionDepth - contribution.expansionDepth,
                )
            }
            .toList()

        val firstLine = text.countNewlinesBefore(range.startOffset)
        val lastLine = text.countNewlinesBefore(range.endOffset - 1)
        return MacroExpansionDrilldownView(
            text = text.substring(range.startOffset, range.endOffset),
            macroName = contribution.macroName,
            contributions = descendants,
            lineAnchors = lineAnchors.drop(firstLine).take(lastLine - firstLine + 1),
        )
    }

    companion object {
        /** 创建完整展开文本的首层视图，并补上没有嵌套区间时的顶层来源标记。 */
        fun from(result: MacroExpansionResult): MacroExpansionDrilldownView {
            val contributions = result.sourceContributions.ifEmpty {
                result.macroName?.let { macroName ->
                    listOf(
                        MacroExpansionContribution(
                            textRange = TextRange(0, result.expandedText.length),
                            macroName = macroName,
                            expansionDepth = 0,
                        )
                    )
                }.orEmpty()
            }
            return MacroExpansionDrilldownView(
                text = result.expandedText,
                macroName = result.macroName,
                contributions = contributions,
                lineAnchors = result.lineAnchors,
            )
        }
    }
}

private fun String.countNewlinesBefore(offset: Int): Int =
    substring(0, offset).count { it == '\n' }
