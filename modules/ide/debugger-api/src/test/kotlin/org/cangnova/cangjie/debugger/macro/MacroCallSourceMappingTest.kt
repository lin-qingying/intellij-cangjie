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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacroCallSourceMappingTest {
    @Test
    fun `maps generated positions to source and back to nearest expanded line`() {
        val blocks = MacroCallSourceMapping.parse(
            """
            /* ===== Emitted by MacroCall @Build in demo.cj:4:1 ===== */
            /* 8.3 */  let result = 1
            /* 9.5 */  result
            /* ===== End of the Emit ===== */
            """.trimIndent(),
        )

        val fromExpansion = MacroCallSourceMapping.mapExpansionPosition(blocks, line = 2, column = 12)
        assertEquals(8, fromExpansion?.sourceLine)
        assertEquals(3, fromExpansion?.sourceColumn)
        assertEquals(12, fromExpansion?.expansionColumn)

        val fromSource = MacroCallSourceMapping.mapSourcePosition(
            blocks,
            sourceFileName = "C:/workspace/demo.cj",
            line = 9,
            column = 5,
        )
        assertEquals(3, fromSource?.expansionLine)
        assertEquals(9, fromSource?.sourceLine)
    }

    @Test
    fun `does not map marker lines or unrelated files`() {
        val blocks = MacroCallSourceMapping.parse(
            """
            /* ===== Emitted by MacroCall @Build in demo.cj:4:1 ===== */
            /* 8.3 */  let result = 1
            /* ===== End of the Emit ===== */
            """.trimIndent(),
        )

        assertNull(MacroCallSourceMapping.mapExpansionPosition(blocks, line = 1, column = 1))
        assertNull(MacroCallSourceMapping.mapSourcePosition(blocks, "other.cj", line = 8, column = 3))
    }
}
