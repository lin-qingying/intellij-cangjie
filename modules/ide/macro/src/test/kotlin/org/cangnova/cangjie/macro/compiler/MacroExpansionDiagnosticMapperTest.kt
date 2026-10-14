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

import org.cangnova.cangjie.macro.service.DiagnosticLevel
import org.cangnova.cangjie.macro.service.MacroDiagnostic
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacroExpansionDiagnosticMapperTest {

    @Test
    fun `generated semantic error maps to call site and keeps expansion offset`() {
        val macrocall = """
            /* ===== Emitted by MacroCall @M in demo.cj:3:1 ===== */
            /* 3.1 */let x = 1
            /* ===== End of the Emit ===== */
        """.trimIndent()
        val block = MacroCallFileParser.parse(macrocall).single()
        val diagnostic = MacroDiagnostic(
            level = DiagnosticLevel.ERROR,
            message = "unresolved reference: x",
            fileName = "demo.cj.macrocall",
            line = 2,
            column = 14,
            length = 1,
        )

        val assignment = MacroExpansionDiagnosticMapper.assignToBlocks(listOf(diagnostic), listOf(block))
        val mapped = assignment.byBlock.getValue(block).single()

        assertEquals(3, mapped.callSiteLine)
        assertEquals(1, mapped.callSiteColumn)
        assertEquals(1, mapped.callSiteLength)
        assertEquals(block.expandedText.indexOf('x'), mapped.expandedOffset)
        assertEquals(1, mapped.expandedLength)
        assertTrue(assignment.orphaned.isEmpty())
    }

    @Test
    fun `source diagnostics keep compiler call site coordinates`() {
        val macrocall = """
            /* ===== Emitted by MacroCall @M in demo.cj:3:1 ===== */
            let x = 1
            /* ===== End of the Emit ===== */
        """.trimIndent()
        val block = MacroCallFileParser.parse(macrocall).single()
        val diagnostic = MacroDiagnostic(
            level = DiagnosticLevel.WARNING,
            message = "invalid macro input",
            fileName = "demo.cj",
            line = 3,
            column = 8,
            length = 1,
        )

        val assignment = MacroExpansionDiagnosticMapper.assignToBlocks(listOf(diagnostic), listOf(block))
        val assigned = assignment.byBlock.getValue(block).single()

        assertEquals(3, assigned.line)
        assertEquals(8, assigned.column)
        assertEquals(null, assigned.expandedOffset)
        assertEquals(null, assigned.callSiteLine)
    }

    @Test
    fun `generated diagnostic length maps UTF8 bytes to UTF16 range`() {
        val generatedLine = "/* 2.1 */ let 名 = 1"
        val macrocall = """
            /* ===== Emitted by MacroCall @M in demo.cj:2:1 ===== */
            $generatedLine
            /* ===== End of the Emit ===== */
        """.trimIndent()
        val block = MacroCallFileParser.parse(macrocall).single()
        val byteColumn = generatedLine.substringBefore('名').toByteArray(Charsets.UTF_8).size + 1
        val diagnostic = MacroDiagnostic(
            level = DiagnosticLevel.ERROR,
            message = "invalid identifier",
            fileName = "demo.cj.macrocall",
            line = 2,
            column = byteColumn,
            length = "名".toByteArray(Charsets.UTF_8).size,
        )

        val mapped = MacroExpansionDiagnosticMapper.assignToBlocks(listOf(diagnostic), listOf(block))
            .byBlock.getValue(block).single()

        assertEquals(block.expandedText.indexOf('名'), mapped.expandedOffset)
        assertEquals(1, mapped.expandedLength)
    }
}
