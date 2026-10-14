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

package org.cangnova.cangjie.macro.compiler

import org.cangnova.cangjie.macro.service.MacroDiagnostic

/** 把编译器诊断归属到宏展开块，并保留生成位置与调用点位置的双向映射。 */
internal object MacroExpansionDiagnosticMapper {

    data class Assignment(
        val byBlock: Map<MacroCallFileParser.ParsedMacroBlock, List<MacroDiagnostic>>,
        val orphaned: List<MacroDiagnostic>,
    )

    fun assignToBlocks(
        diagnostics: List<MacroDiagnostic>,
        blocks: List<MacroCallFileParser.ParsedMacroBlock>,
    ): Assignment {
        val sourceOrderedBlocks = blocks.sortedBy { it.line }
        val byBlock = LinkedHashMap<MacroCallFileParser.ParsedMacroBlock, MutableList<MacroDiagnostic>>()
        val orphaned = mutableListOf<MacroDiagnostic>()

        for (diagnostic in diagnostics) {
            val line = diagnostic.line
            if (line == null) {
                orphaned += diagnostic
                continue
            }

            if (diagnostic.fileName?.endsWith(".macrocall", ignoreCase = true) == true) {
                val column = diagnostic.column
                val mapped = column?.let { outputColumn ->
                    blocks.firstNotNullOfOrNull { block ->
                        block.mapGeneratedPosition(line, outputColumn)?.let { block to it }
                    }
                }
                if (mapped == null) {
                    orphaned += diagnostic
                } else {
                    val (owner, generatedPosition) = mapped
                    val expandedLength = diagnostic.length?.takeIf { it > 0 }?.let { byteLength ->
                        val endOffset = owner.mapGeneratedPosition(line, column!! + byteLength)?.expandedOffset
                        endOffset?.minus(generatedPosition.expandedOffset)?.takeIf { it > 0 } ?: byteLength
                    } ?: 1
                    byBlock.getOrPut(owner) { mutableListOf() } += diagnostic.copy(
                        expandedOffset = generatedPosition.expandedOffset,
                        expandedLength = expandedLength,
                        callSiteLine = generatedPosition.sourceAnchor.sourceLine,
                        callSiteColumn = generatedPosition.sourceAnchor.sourceColumn,
                        callSiteLength = 1,
                    )
                }
                continue
            }

            val owner = sourceOrderedBlocks.lastOrNull { it.line <= line }
            if (owner == null) orphaned += diagnostic
            else byBlock.getOrPut(owner) { mutableListOf() } += diagnostic
        }

        return Assignment(byBlock, orphaned)
    }
}
