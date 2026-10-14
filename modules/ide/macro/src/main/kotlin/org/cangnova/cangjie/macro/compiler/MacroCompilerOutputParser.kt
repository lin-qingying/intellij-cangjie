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

import org.cangnova.cangjie.macro.service.DiagnosticLevel
import org.cangnova.cangjie.macro.service.MacroDiagnostic

/**
 * 解析编译器输出中的诊断段（`diagReport` 与原生报错同格式）
 *
 * 编译器（含宏 `diagReport`）的输出形如：
 * ```
 * error: This expression is not allowed to contain identifier
 *  ==> call.cj:9:22:
 *   |
 * 9 |     let b = @testDef(a)
 *   |                      ^ Here is the illegal identifier
 *   |
 * ```
 *
 * 抽取三样东西：级别 + message、`==> 文件:行:列`、`^` 之后的 hint。
 * **位置指向调用点**（宏内 diagReport 锚在调用方源码的 token 上），因此这条诊断
 * 天然可以贴到调用点的源码范围上，而不需要展开代码的行号信息。
 *
 * 解析不出结构时返回空列表：调用方自行决定是否退回「整段 stderr 作为一条诊断」。
 */
internal object MacroCompilerOutputParser {

    /** 诊断头：`error: xxx` / `warning: xxx` */
    private val HEADER_REGEX = Regex("""^(error|warning|note|info)\s*:\s*(.*)$""", RegexOption.IGNORE_CASE)

    /** 位置行：` ==> call.cj:9:22:` */
    private val LOCATION_REGEX = Regex("""^\s*==>\s*(.+?):(\d+):(\d+)\s*:?\s*$""")

    /** 提示行：`  |                      ^ Here is the illegal identifier` */
    private val HINT_REGEX = Regex("""^\s*\|\s*(\^+)\s*(.*)$""")

    /** 摘要行：`2 errors generated, 2 errors printed.` */
    private val SUMMARY_REGEX = Regex(
        """^\s*\d+\s+(errors?|warnings?)\s+generated""",
        RegexOption.IGNORE_CASE
    )

    /** 单个诊断最多向后看这么多行：够覆盖 `==>` + 代码框，不会跨到下一段。 */
    private const val LOOKAHEAD_LINES = 12

    /**
     * @param output 编译器 stderr 或 stdout 原始文本
     * @return 解析出的诊断列表，按出现顺序；无结构化诊断时为空
     */
    fun parse(output: String?): List<MacroDiagnostic> {
        val text = output?.replace("\r\n", "\n")?.replace("\r", "\n") ?: return emptyList()
        if (text.isBlank()) return emptyList()

        val lines = text.split('\n')
        val diagnostics = mutableListOf<MacroDiagnostic>()

        var index = 0
        while (index < lines.size) {
            val header = HEADER_REGEX.matchEntire(lines[index].trim())
            if (header == null) {
                index++
                continue
            }

            val level = levelOf(header.groupValues[1])
            val message = header.groupValues[2].trim()

            var fileName: String? = null
            var line: Int? = null
            var column: Int? = null
            var hint: String? = null
            var length: Int? = null

            var cursor = index + 1
            val limit = minOf(lines.size, index + 1 + LOOKAHEAD_LINES)
            while (cursor < limit) {
                val candidate = lines[cursor]
                // 下一个诊断开始，本段结束
                if (HEADER_REGEX.matchEntire(candidate.trim()) != null) break

                if (fileName == null) {
                    val location = LOCATION_REGEX.matchEntire(candidate)
                    if (location != null) {
                        fileName = location.groupValues[1].trim()
                        line = location.groupValues[2].toIntOrNull()
                        column = location.groupValues[3].toIntOrNull()
                        cursor++
                        continue
                    }
                }
                if (hint == null) {
                    val hintMatch = HINT_REGEX.matchEntire(candidate)
                    if (hintMatch != null) {
                        length = hintMatch.groupValues[1].length
                        hint = hintMatch.groupValues[2].trim().ifEmpty { null }
                        cursor++
                        continue
                    }
                }
                if (SUMMARY_REGEX.containsMatchIn(candidate)) break
                cursor++
            }

            if (message.isNotEmpty()) {
                diagnostics += MacroDiagnostic(
                    level = level,
                    message = message,
                    length = length,
                    hint = hint,
                    fileName = fileName,
                    line = line,
                    column = column
                )
            }
            index = if (cursor > index) cursor else index + 1
        }

        return diagnostics
    }

    private fun levelOf(raw: String): DiagnosticLevel = when (raw.lowercase()) {
        "error" -> DiagnosticLevel.ERROR
        "warning" -> DiagnosticLevel.WARNING
        else -> DiagnosticLevel.INFO
    }
}
