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

package org.cangnova.cangjie.debugger.macro

import kotlin.math.abs

/** `.macrocall` 展开源码位置与原始源码锚点之间的映射。 */
object MacroCallSourceMapping {
    private val startMarker = Regex("/\\* ===== Emitted by MacroCall @(.+?) in (.+?):(\\d+):(\\d+) ===== \\*/")
    private val linePrefix = Regex("^\\s*/\\* (\\d+)\\.(\\d+) \\*/")
    private const val END_MARKER = "/* ===== End of the Emit ===== */"

    data class AnchorPrefix(
        val sourceLine: Int,
        val sourceColumn: Int,
        val contentStartOffset: Int,
    )

    data class Position(
        val sourceFileName: String,
        val sourceLine: Int,
        val sourceColumn: Int,
        val expansionLine: Int,
        val expansionColumn: Int,
    )

    class Block internal constructor(
        val macroName: String,
        val sourceFileName: String,
        val callSiteLine: Int,
        val callSiteColumn: Int,
        val startLine: Int,
        val endLine: Int,
        internal val anchors: List<Position>,
    )

    fun parseAnchorPrefix(line: String): AnchorPrefix? {
        val match = linePrefix.find(line) ?: return null
        val sourceLine = match.groupValues[1].toIntOrNull() ?: return null
        val sourceColumn = match.groupValues[2].toIntOrNull() ?: return null
        return AnchorPrefix(sourceLine, sourceColumn, match.range.last + 1)
    }

    fun parse(content: String): List<Block> {
        val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = mutableListOf<Block>()
        var lineIndex = 0

        while (lineIndex < lines.size) {
            val marker = startMarker.find(lines[lineIndex])
            if (marker == null) {
                lineIndex++
                continue
            }

            val endIndex = (lineIndex + 1 until lines.size).firstOrNull { lines[it].contains(END_MARKER) }
            if (endIndex == null) {
                lineIndex++
                continue
            }

            val macroName = marker.groupValues[1]
            val sourceFileName = marker.groupValues[2]
            val callSiteLine = marker.groupValues[3].toIntOrNull() ?: 0
            val callSiteColumn = marker.groupValues[4].toIntOrNull() ?: 0
            var sourceLine = callSiteLine
            var sourceColumn = callSiteColumn
            val anchors = ArrayList<Position>(endIndex - lineIndex - 1)

            for (outputIndex in lineIndex + 1 until endIndex) {
                val prefix = parseAnchorPrefix(lines[outputIndex])
                if (prefix != null) {
                    sourceLine = prefix.sourceLine
                    sourceColumn = prefix.sourceColumn
                }
                val codeOffset = lines[outputIndex].indexOfFirstNonWhitespaceFrom(prefix?.contentStartOffset ?: 0)
                anchors += Position(
                    sourceFileName = sourceFileName,
                    sourceLine = sourceLine,
                    sourceColumn = sourceColumn,
                    expansionLine = outputIndex + 1,
                    expansionColumn = codeOffset + 1,
                )
            }

            blocks += Block(
                macroName = macroName,
                sourceFileName = sourceFileName,
                callSiteLine = callSiteLine,
                callSiteColumn = callSiteColumn,
                startLine = lineIndex + 1,
                endLine = endIndex + 1,
                anchors = anchors,
            )
            lineIndex = endIndex + 1
        }

        return blocks
    }

    fun mapExpansionPosition(blocks: List<Block>, line: Int, column: Int): Position? {
        if (line < 1) return null
        return blocks.asSequence()
            .filter { line in (it.startLine + 1) until it.endLine }
            .flatMap { it.anchors.asSequence() }
            .firstOrNull { it.expansionLine == line }
            ?.copy(expansionColumn = column.coerceAtLeast(1))
    }

    fun mapSourcePosition(
        blocks: List<Block>,
        sourceFileName: String,
        line: Int,
        column: Int,
        preferredExpansionLine: Int? = null,
    ): Position? {
        if (line < 1 || column < 1) return null
        val candidates = blocks.asSequence()
            .flatMap { it.anchors.asSequence() }
            .filter { sameFileName(it.sourceFileName, sourceFileName) }
            .toList()

        return candidates.minByOrNull { position ->
            val sourceDistance = abs(position.sourceLine - line).toLong() * 1_000_000L +
                    abs(position.sourceColumn - column).toLong() * 100L
            val expansionDistance = preferredExpansionLine
                ?.let { abs(position.expansionLine - it).toLong() }
                ?: 0L
            sourceDistance + expansionDistance
        }
    }

    private fun sameFileName(left: String, right: String): Boolean {
        fun baseName(path: String) = path.replace('\\', '/').substringAfterLast('/')
        return left.equals(right, ignoreCase = true) || baseName(left).equals(baseName(right), ignoreCase = true)
    }

    private fun String.indexOfFirstNonWhitespaceFrom(startOffset: Int): Int {
        for (offset in startOffset.coerceIn(0, length) until length) {
            if (!this[offset].isWhitespace()) return offset
        }
        return startOffset.coerceIn(0, length)
    }
}
