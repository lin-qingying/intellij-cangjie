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
 * The use of this software is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.compiler

import org.cangnova.cangjie.macro.service.MacroLineAnchor
import org.junit.Test
import kotlin.test.assertEquals

/**
 * `.macrocall` 解析与锚点对齐（规格 #14 的数据来源）
 *
 * 关键不变量：**展开文本的行数 == 锚点数**。面板靠行号索引锚点，
 * 一旦两者错位，Ctrl+Click 会跳到错误的行，而且没有任何报错。
 */
class MacroCallFileParserTest {

    @Test
    fun `strips line prefixes and keeps one anchor per expanded line`() {
        val content = """
            /* ===== Emitted by MacroCall @Outer in demo.cj:3:1 ===== */
            /* 3.1 */class Demo {
            /* 4.5 */    var state = 1
            /* 5.5 */    var cnt = 42
            /* 6.1 */}
            /* ===== End of the Emit ===== */
        """.trimIndent()

        val blocks = MacroCallFileParser.parse(content)

        assertEquals(1, blocks.size)
        val block = blocks.single()
        assertEquals("Outer", block.macroName)
        assertEquals("demo.cj", block.sourceFileName)
        assertEquals(3, block.line)
        assertEquals(1, block.column)

        assertEquals(
            """
            class Demo {
                var state = 1
                var cnt = 42
            }
            """.trimIndent(),
            block.expandedText
        )

        assertEquals(4, block.expandedText.lines().size)
        assertEquals(
            listOf(
                MacroLineAnchor(3, 1),
                MacroLineAnchor(4, 5),
                MacroLineAnchor(5, 5),
                MacroLineAnchor(6, 1),
            ),
            block.lineAnchors
        )
    }

    @Test
    fun `lines without a prefix inherit the previous anchor`() {
        val content = """
            /* ===== Emitted by MacroCall @M in a.cj:10:1 ===== */
            /* 10.1 */let x = 1
            let y = 2
            /* ===== End of the Emit ===== */
        """.trimIndent()

        val block = MacroCallFileParser.parse(content).single()

        assertEquals(2, block.expandedText.lines().size)
        assertEquals(block.lineAnchors.size, block.expandedText.lines().size)
        assertEquals(MacroLineAnchor(10, 1), block.lineAnchors[0])
        assertEquals(MacroLineAnchor(10, 1), block.lineAnchors[1])
    }

    @Test
    fun `block without prefixes falls back to the emit marker position`() {
        val content = """
            /* ===== Emitted by MacroCall @M in a.cj:7:3 ===== */
            func f() {
                return 0
            }
            /* ===== End of the Emit ===== */
        """.trimIndent()

        val block = MacroCallFileParser.parse(content).single()

        assertEquals(3, block.expandedText.lines().size)
        assertEquals(
            listOf(
                MacroLineAnchor(7, 3),
                MacroLineAnchor(7, 3),
                MacroLineAnchor(7, 3),
            ),
            block.lineAnchors
        )
    }

    @Test
    fun `generated output position maps to expanded text and source anchor`() {
        val content = """
            /* ===== Emitted by MacroCall @Outer in demo.cj:3:1 ===== */
            /* 3.1 */class Demo {
            /* 4.5 */    var state = 1
            /* 5.5 */    var cnt = 42
            /* 6.1 */}
            /* ===== End of the Emit ===== */
        """.trimIndent()

        val block = MacroCallFileParser.parse(content).single()
        val position = block.mapGeneratedPosition(outputLine = 4, outputColumn = 14)

        assertEquals(3, position?.expandedLine)
        assertEquals(5, position?.expandedColumn)
        assertEquals("v", position?.let { block.expandedText.substring(it.expandedOffset, it.expandedOffset + 1) })
        assertEquals(MacroLineAnchor(5, 5), position?.sourceAnchor)
    }

    @Test
    fun `generated mapping accounts for trimmed indentation on first line`() {
        val content = """
            /* ===== Emitted by MacroCall @M in a.cj:7:3 ===== */
            /* 7.3 */    let value = 1
            /* ===== End of the Emit ===== */
        """.trimIndent()

        val block = MacroCallFileParser.parse(content).single()
        val position = block.mapGeneratedPosition(outputLine = 2, outputColumn = 14)

        assertEquals("let value = 1", block.expandedText)
        assertEquals(1, position?.expandedLine)
        assertEquals(1, position?.expandedColumn)
        assertEquals(0, position?.expandedOffset)
        assertEquals(MacroLineAnchor(7, 3), position?.sourceAnchor)
    }

    @Test
    fun `generated byte column maps to UTF16 offset after non ASCII text`() {
        val generatedLine = "/* 2.1 */ let 名 = 1"
        val content = """
            /* ===== Emitted by MacroCall @M in a.cj:2:1 ===== */
            $generatedLine
            /* ===== End of the Emit ===== */
        """.trimIndent()

        val block = MacroCallFileParser.parse(content).single()
        val byteColumn = generatedLine.substringBefore('=').toByteArray(Charsets.UTF_8).size + 1
        val position = block.mapGeneratedPosition(outputLine = 2, outputColumn = byteColumn)

        assertEquals("let 名 = 1", block.expandedText)
        assertEquals(block.expandedText.indexOf('=') + 1, position?.expandedColumn)
        assertEquals(block.expandedText.indexOf('='), position?.expandedOffset)
        assertEquals('=', position?.let { block.expandedText[it.expandedOffset] })
    }

    @Test
    fun `blank head and tail lines are trimmed together with their anchors`() {
        val content = """
            /* ===== Emitted by MacroCall @M in a.cj:2:1 ===== */

            /* 2.1 */let a = 1

            /* ===== End of the Emit ===== */
        """.trimIndent()

        val block = MacroCallFileParser.parse(content).single()

        assertEquals("let a = 1", block.expandedText)
        assertEquals(listOf(MacroLineAnchor(2, 1)), block.lineAnchors)
    }

    @Test
    fun `content without emit markers yields no blocks`() {
        assertEquals(emptyList(), MacroCallFileParser.parse("package demo\n\nmain() {}\n"))
    }
}
