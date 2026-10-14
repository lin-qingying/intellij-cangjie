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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.compiler

import org.cangnova.cangjie.macro.service.MacroLineAnchor
import org.cangnova.cangjie.macro.service.MacroSourcePosition
import org.cangnova.cangjie.debugger.macro.MacroCallSourceMapping

/**
 * 解析编译器 `--debug-macro` 生成的 `.macrocall` 文件
 *
 * 编译器输出格式：
 * ```
 * /* ===== Emitted by MacroCall @MacroName in file.cj:4:1 ===== */
 * /* 4.1 */func foo() { ... }
 * /* ===== End of the Emit ===== */
 * ```
 *
 * 本解析器提取每个宏展开块的：
 * - 宏名称（如 `MacroName`）
 * - 源文件名（如 `file.cj`）
 * - 1-based 行号和 UTF-8 字节列号
 * - 展开后的代码（剥离行号前缀 `/* line.col */`）
 * - 展开代码**逐行**的源位置锚点（供展开块跳回调用点使用）
 */
internal object MacroCallFileParser {

    /**
     * 解析后的单个宏展开块
     */
    data class ParsedMacroBlock(
        val macroName: String,
        val sourceFileName: String,
        val line: Int,
        val column: Int,
        val expandedText: String,
        /**
         * 与 [expandedText] 的行一一对应的源位置锚点
         *
         * 无行号前缀的行（续行）沿用上一行的锚点；整块都没有前缀时全部回落到
         * 块自身的行列号，保证「展开文本行数 == 锚点数」这条不变量。
         */
        val lineAnchors: List<MacroLineAnchor> = emptyList(),
        /** `.macrocall` 文件中开始标记所在的 1-based 行号。 */
        val outputStartLine: Int = 1,
        /** 展开文本首行在开始标记之后原始内容中的行索引。 */
        val expandedRawLineStart: Int = 0,
        /** `.macrocall` 源行前缀长度，逐行与展开文本对齐。 */
        val generatedByteColumnPrefixes: List<Int> = emptyList(),
    ) {
        /** 将 `.macrocall` 物理行列映射到展开文本位置和该行源锚点。 */
        fun mapGeneratedPosition(outputLine: Int, outputColumn: Int): GeneratedPosition? {
            if (outputLine < 1 || outputColumn < 1) return null

            val rawLine = outputLine - outputStartLine
            val expandedLineIndex = rawLine - expandedRawLineStart
            if (expandedLineIndex !in lineAnchors.indices) return null

            val expandedLines = expandedText.split('\n')
            val expandedLine = expandedLines.getOrNull(expandedLineIndex) ?: return null
            val byteColumnPrefix = generatedByteColumnPrefixes.getOrNull(expandedLineIndex) ?: return null
            val expandedByteColumn = (outputColumn - byteColumnPrefix).coerceAtLeast(1)
            val expandedColumn = MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(expandedLine, expandedByteColumn)
                .coerceAtMost(expandedLine.length + 1)
            val expandedLineStart = expandedLines.take(expandedLineIndex).sumOf { it.length + 1 }
            return GeneratedPosition(
                expandedLine = expandedLineIndex + 1,
                expandedColumn = expandedColumn,
                expandedOffset = expandedLineStart + expandedColumn - 1,
                sourceAnchor = lineAnchors[expandedLineIndex],
            )
        }
    }

    /** `.macrocall` 中的展开位置及其对应源代码锚点。 */
    data class GeneratedPosition(
        val expandedLine: Int,
        val expandedColumn: Int,
        val expandedOffset: Int,
        val sourceAnchor: MacroLineAnchor,
    )

    private data class StrippedExpansion(
        val text: String,
        val anchors: List<MacroLineAnchor>,
        val firstRawLine: Int,
        val generatedByteColumnPrefixes: List<Int>,
    )

    // 匹配开始标记：/* ===== Emitted by MacroCall @MacroName in file.cj:4:1 ===== */
    private val START_MARKER_REGEX = Regex(
        """/\* ===== Emitted by MacroCall @(.+?) in (.+?):(\d+):(\d+) ===== \*/"""
    )

    private const val END_MARKER = "/* ===== End of the Emit ===== */"

    // 匹配行号前缀：/* 4.1 */ （行号.列号），允许前面有缩进空白
    // 表达式宏（如 let a = @macro(...)）展开后带有缩进，前缀不在行首
    /**
     * 解析 `.macrocall` 文件内容，提取所有宏展开块
     *
     * @param content `.macrocall` 文件的全部内容
     * @return 解析出的宏展开块列表，无标记时返回空列表
     */
    fun parse(content: String): List<ParsedMacroBlock> {
        val blocks = mutableListOf<ParsedMacroBlock>()
        var searchStart = 0

        while (searchStart < content.length) {
            // 查找下一个开始标记
            val startMatch = START_MARKER_REGEX.find(content, searchStart) ?: break

            val macroName = startMatch.groupValues[1]
            val sourceFileName = startMatch.groupValues[2]
            val line = startMatch.groupValues[3].toIntOrNull() ?: 0
            val column = startMatch.groupValues[4].toIntOrNull() ?: 0
            val outputStartLine = content.take(startMatch.range.first).count { it == '\n' } + 1

            // 块内容从开始标记之后开始
            val blockContentStart = startMatch.range.last + 1

            // 查找对应的结束标记
            val endIndex = content.indexOf(END_MARKER, blockContentStart)
            if (endIndex == -1) {
                // 缺少结束标记，跳过该块继续查找
                searchStart = blockContentStart
                continue
            }

            // 提取标记之间的原始内容
            val rawContent = content.substring(blockContentStart, endIndex)

            // 剥离每行的行号前缀并组装展开代码（同时保留逐行锚点）
            val stripped = stripLinePrefixes(
                rawContent = rawContent,
                fallbackAnchor = MacroLineAnchor(line, column)
            )

            blocks.add(
                ParsedMacroBlock(
                    macroName = macroName,
                    sourceFileName = sourceFileName,
                    line = line,
                    column = column,
                    expandedText = stripped.text,
                    lineAnchors = stripped.anchors,
                    outputStartLine = outputStartLine,
                    expandedRawLineStart = stripped.firstRawLine,
                    generatedByteColumnPrefixes = stripped.generatedByteColumnPrefixes,
                )
            )

            // 继续从结束标记之后搜索
            searchStart = endIndex + END_MARKER.length
        }

        return blocks
    }

    /**
     * 剥离每行的行号前缀 `/* line.col */`，并给出逐行锚点
     *
     * 输入示例：
     * ```
     * /* 4.1 */func foo() {
     * /* 5.5 */    return 42
     * /* 6.1 */}
     * ```
     *
     * 输出：
     * ```
     * func foo() {
     *     return 42
     * }
     * ```
     *
     * 文本口径与既有实现**逐字一致**（`joinToString("\n").trim()`）；锚点按裁剪后的
     * 行区间切片，因此锚点数与文本行数相等。
     *
     * @return (展开文本, 逐行锚点)
     */
    private fun stripLinePrefixes(
        rawContent: String,
        fallbackAnchor: MacroLineAnchor
    ): StrippedExpansion {
        val normalized = rawContent.replace("\r\n", "\n").replace("\r", "\n")
        val rawLines = normalized.split('\n')

        val strippedLines = ArrayList<String>(rawLines.size)
        val rawAnchors = ArrayList<MacroLineAnchor?>(rawLines.size)
        val rawByteColumnPrefixes = ArrayList<Int>(rawLines.size)
        for (line in rawLines) {
            val prefix = MacroCallSourceMapping.parseAnchorPrefix(line)
            if (prefix == null) {
                strippedLines += line
                rawAnchors += null
                rawByteColumnPrefixes += 0
                continue
            }
            strippedLines += line.substring(prefix.contentStartOffset)
            rawByteColumnPrefixes += line.substring(0, prefix.contentStartOffset).toByteArray(Charsets.UTF_8).size
            rawAnchors += MacroLineAnchor(prefix.sourceLine, prefix.sourceColumn)
        }

        val joined = strippedLines.joinToString("\n")
        val expandedText = joined.trim()

        val startChar = joined.indexOfFirst { !it.isWhitespace() }
        if (startChar < 0) {
            return StrippedExpansion("", emptyList(), 0, emptyList())
        }
        val endChar = joined.indexOfLast { !it.isWhitespace() }
        val firstLine = joined.take(startChar).count { it == '\n' }
        val lastLine = joined.take(endChar).count { it == '\n' }
        val firstLineStart = joined.lastIndexOf('\n', startChar).let { it + 1 }
        val firstLineTrimmedPrefixBytes = joined.substring(firstLineStart, startChar).toByteArray(Charsets.UTF_8).size

        // 续行沿用上一行锚点；块首即无前缀时回落到块自身行列号。
        val anchors = ArrayList<MacroLineAnchor>(lastLine - firstLine + 1)
        var carried: MacroLineAnchor = fallbackAnchor
        for (index in firstLine..lastLine) {
            val anchor = rawAnchors.getOrNull(index)
            if (anchor != null) {
                carried = anchor
            }
            anchors += carried
        }

        val generatedByteColumnPrefixes = (firstLine..lastLine).map { index ->
            rawByteColumnPrefixes[index] + if (index == firstLine) firstLineTrimmedPrefixBytes else 0
        }
        return StrippedExpansion(expandedText, anchors, firstLine, generatedByteColumnPrefixes)
    }
}
