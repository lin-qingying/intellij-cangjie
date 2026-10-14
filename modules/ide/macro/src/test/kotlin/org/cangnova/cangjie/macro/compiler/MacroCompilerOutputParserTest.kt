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
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 编译器诊断段的解析（规格 #18 的数据来源）
 *
 * 用例文本取自官方文档 `Macro/compiling_error_reporting_and_debugging.md` 的
 * `diagReport` 输出样例：**诊断位置指向调用方源码**，这就是「诊断落在调用点」的依据。
 */
class MacroCompilerOutputParserTest {

    @Test
    fun `parses diagReport diagnostics with position and hint`() {
        val output = """
            error: This expression is not allowed to contain identifier
             ==> call.cj:9:22:
              |
            9 |     let b = @testDef(a)
              |                      ^ Here is the illegal identifier
              |

            error: This expression is not allowed to contain identifier
              ==> call.cj:10:26:
               |
            10 |     let c = @testDef(1 + a)
               |                          ^^^ Here is the illegal identifier
               |

            2 errors generated, 2 errors printed.
        """.trimIndent()

        val diagnostics = MacroCompilerOutputParser.parse(output)

        assertEquals(2, diagnostics.size)

        val first = diagnostics[0]
        assertEquals(DiagnosticLevel.ERROR, first.level)
        assertEquals("This expression is not allowed to contain identifier", first.message)
        assertEquals("call.cj", first.fileName)
        assertEquals(9, first.line)
        assertEquals(22, first.column)
        assertEquals(1, first.length)
        assertEquals("Here is the illegal identifier", first.hint)

        val second = diagnostics[1]
        assertEquals(10, second.line)
        assertEquals(26, second.column)
        assertEquals(3, second.length)
        assertEquals("Here is the illegal identifier", second.hint)
    }

    @Test
    fun `warnings keep their own level`() {
        val output = """
            warning: unused token
             ==> call.cj:3:5:
              |
            3 |     @M(a)
              |        ^ consider removing it
              |
        """.trimIndent()

        val diagnostics = MacroCompilerOutputParser.parse(output)

        assertEquals(1, diagnostics.size)
        assertEquals(DiagnosticLevel.WARNING, diagnostics.single().level)
        assertEquals("call.cj", diagnostics.single().fileName)
        assertEquals(1, diagnostics.single().length)
    }

    @Test
    fun `diagnostics without a frame keep the message only`() {
        val diagnostics = MacroCompilerOutputParser.parse("error: internal compiler error")

        assertEquals(1, diagnostics.size)
        assertEquals("internal compiler error", diagnostics.single().message)
        assertNull(diagnostics.single().line)
        assertNull(diagnostics.single().hint)
    }

    @Test
    fun `unstructured output yields nothing so the caller can fall back`() {
        assertTrue(MacroCompilerOutputParser.parse("Compiling demo.cj ...").isEmpty())
        assertTrue(MacroCompilerOutputParser.parse("").isEmpty())
        assertTrue(MacroCompilerOutputParser.parse(null).isEmpty())
    }

    @Test
    fun `carriage returns do not break frame parsing`() {
        val output = "error: boom\r\n ==> a.cj:2:3:\r\n  |\r\n2 |   x\r\n  |   ^ hint\r\n"

        val diagnostics = MacroCompilerOutputParser.parse(output)

        assertEquals(1, diagnostics.size)
        assertEquals(2, diagnostics.single().line)
        assertEquals(3, diagnostics.single().column)
        assertEquals("hint", diagnostics.single().hint)
    }
}
