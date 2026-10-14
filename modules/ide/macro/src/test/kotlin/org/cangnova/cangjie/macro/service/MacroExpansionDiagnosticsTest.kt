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

package org.cangnova.cangjie.macro.service

import java.time.Instant
import org.cangnova.cangjie.macro.compiler.CompilerFrontendEngine
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class MacroExpansionDiagnosticsTest {

    @Test
    fun `report includes request timing engine cache and classified failure`() {
        val diagnostics = MacroExpansionDiagnostics(
            capturedAt = Instant.parse("2026-10-14T00:00:00Z"),
            engines = listOf(MacroEngineStatus("cjc-frontend", true, true, true)),
            cacheStats = MacroCacheStatus(singleMacroEntries = 2, fileEntries = 1),
            recentRequests = listOf(
                MacroExpansionRequestLog(
                    startedAt = Instant.parse("2026-10-14T00:00:01Z"),
                    operation = "single",
                    filePath = "D:/project/src/main.cj",
                    durationMs = 125,
                    outcome = MacroExpansionRequestLog.Outcome.FAILURE,
                    engineId = "cjc-frontend",
                    macroCount = 0,
                    recursive = true,
                    timeoutMs = 10_000,
                    failureKind = MacroFailureKind.EXECUTION_TIMEOUT,
                    failureMessage = "process timed out\ncompiler did not exit",
                )
            ),
        )

        val report = diagnostics.toReport()

        assertContains(report, "cjc-frontend: available=true, default=true, active=true")
        assertContains(report, "Cache: singleMacroEntries=2, fileEntries=1")
        assertContains(report, "single D:/project/src/main.cj: FAILURE, 125 ms")
        assertContains(report, "failureKind=EXECUTION_TIMEOUT")
        assertContains(report, "reason=process timed out compiler did not exit")
        assertFalse("reason=process timed out\ncompiler did not exit" in report)
    }

    @Test
    fun `request history is newest first and bounded`() {
        val history = MacroExpansionRequestHistory(capacity = 2)
        history.add(requestLog("first.cj", 1))
        history.add(requestLog("second.cj", 2))
        history.add(requestLog("third.cj", 3))

        assertEquals(listOf("third.cj", "second.cj"), history.snapshot().map { it.filePath })
    }

    @Test
    fun `cache result preserves compiler macro stdout`() {
        val result = MacroExpansionResult(
            filePath = "demo.cj",
            startOffset = 0,
            endOffset = 12,
            expandedText = "func generated() {}",
            macroName = "Build",
            source = MacroExpansionSource.Engine(CompilerFrontendEngine),
        ).apply {
            compilerStdout = "macro log: generated member"
        }

        val cached = result.asCachedResult()

        assertSame(CompilerFrontendEngine, assertNotNull((cached.source as? MacroExpansionSource.Cache)?.originalEngine))
        assertEquals("macro log: generated member", cached.compilerStdout)
    }

    private fun requestLog(filePath: String, second: Long): MacroExpansionRequestLog = MacroExpansionRequestLog(
        startedAt = Instant.ofEpochSecond(second),
        operation = "single",
        filePath = filePath,
        durationMs = second,
        outcome = MacroExpansionRequestLog.Outcome.SUCCESS,
        engineId = "cjc-frontend",
        macroCount = 1,
        recursive = false,
        timeoutMs = 10_000,
    )
}
