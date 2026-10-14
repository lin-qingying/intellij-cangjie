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

package org.cangnova.cangjie.macro.service

import org.junit.Test
import kotlin.test.assertEquals

/**
 * 宏失败分类的判据钉死（规格 #20）
 *
 * 每条断言都对应编译器输出里的一个**真实特征串**；改判据必须改这里的用例，
 * 否则「分类」会悄悄漂移成一个没有依据的猜测。
 */
class MacroFailureClassifierTest {

    @Test
    fun `package not compiled is classified from cannot find package`() {
        val output = """
            error: can not find package 'define'
             ==> demo.cj:1:1:
              |
            1 | import define.*
              | ^
              |
        """.trimIndent()

        assertEquals(
            MacroFailureKind.MACRO_PACKAGE_NOT_COMPILED,
            MacroFailureClassifier.classifyOutput(output)
        )
    }

    @Test
    fun `missing dynamic library is classified before package lookup`() {
        // 一次失败里同时出现两条线索时的取舍：动态库加载失败说明宏包**已经**编译过，
        // 根因是产物不可用，而不是「没编译」。
        val output = """
            error: can not find package 'define'
            error: lib-macro_define.so: cannot open shared object file: No such file or directory
        """.trimIndent()

        assertEquals(
            MacroFailureKind.MACRO_LIB_UNAVAILABLE,
            MacroFailureClassifier.classifyOutput(output)
        )
    }

    @Test
    fun `windows module-not-found message is classified as library unavailable`() {
        val output = "error: 找不到指定的模块。 (os error 126)"

        assertEquals(
            MacroFailureKind.MACRO_LIB_UNAVAILABLE,
            MacroFailureClassifier.classifyOutput(output)
        )
    }

    @Test
    fun `macro panic is classified from panic and assertion failures`() {
        assertEquals(
            MacroFailureKind.MACRO_PANIC,
            MacroFailureClassifier.classifyOutput("panic: assertion failed: input must not be empty")
        )
        assertEquals(
            MacroFailureKind.MACRO_PANIC,
            MacroFailureClassifier.classifyOutput("An exception has occurred: Cangjie runtime error")
        )
    }

    @Test
    fun `timed out output is classified as execution timeout`() {
        assertEquals(
            MacroFailureKind.EXECUTION_TIMEOUT,
            MacroFailureClassifier.classifyOutput("macro expansion timed out after 10000ms")
        )
    }

    @Test
    fun `unrecognised output stays unknown instead of guessing`() {
        assertEquals(
            MacroFailureKind.UNKNOWN,
            MacroFailureClassifier.classifyOutput("something went wrong somewhere")
        )
        assertEquals(MacroFailureKind.UNKNOWN, MacroFailureClassifier.classifyOutput(null))
        assertEquals(MacroFailureKind.UNKNOWN, MacroFailureClassifier.classifyOutput("   "))
    }

    @Test
    fun `package name is extracted for the quick fix message`() {
        assertEquals(
            "define",
            MacroFailureClassifier.extractPackageName("error: can not find package 'define'")
        )
        assertEquals(null, MacroFailureClassifier.extractPackageName("error: unrelated"))
    }

    @Test
    fun `process execution error carries the classified kind`() {
        val error = MacroExpansionError.ProcessExecutionError(
            commandLine = "cjc-frontend --debug-macro demo.cj",
            exitCode = 1,
            stderr = "error: lib-macro_define.so: cannot open shared object file"
        )

        assertEquals(MacroFailureKind.MACRO_LIB_UNAVAILABLE, error.failureKind)
    }

    @Test
    fun `dedicated error types report their own kind`() {
        assertEquals(MacroFailureKind.ENGINE_UNAVAILABLE, MacroExpansionError.CompilerUnavailable("x").failureKind)
        assertEquals(MacroFailureKind.SDK_NOT_CONFIGURED, MacroExpansionError.SdkNotConfigured().failureKind)
        assertEquals(MacroFailureKind.EXECUTION_TIMEOUT, MacroExpansionError.Timeout(1000).failureKind)
        assertEquals(MacroFailureKind.PARSE_ERROR, MacroExpansionError.ParseError("x").failureKind)
        assertEquals(MacroFailureKind.UNKNOWN, MacroExpansionError.MacroNotFound("M").failureKind)
    }
}
