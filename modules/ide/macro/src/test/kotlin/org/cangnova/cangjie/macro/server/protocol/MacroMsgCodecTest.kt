package org.cangnova.cangjie.macro.server.protocol

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacroMsgCodecTest {
    @Test
    fun completedLspParallelEvaluationIsSuccessful() {
        val result = MacroMsgCodec.ParsedMacroResult(
            status = MacroMsgCodec.STATUS_EVAL,
            tokens = listOf(
                MacroMsgCodec.ParsedToken(
                    kind = 139,
                    value = "42",
                    beginLine = 1,
                    beginCol = 1,
                    endLine = 1,
                    endCol = 3,
                ),
            ),
            diagnostics = emptyList(),
        )

        assertTrue(result.isSuccess)
        assertFalse(result.isFailed)
    }

    @Test
    fun failedLspEvaluationIsNotSuccessful() {
        val result = MacroMsgCodec.ParsedMacroResult(
            status = MacroMsgCodec.STATUS_FAIL,
            tokens = emptyList(),
            diagnostics = emptyList(),
        )

        assertFalse(result.isSuccess)
        assertTrue(result.isFailed)
    }
}
