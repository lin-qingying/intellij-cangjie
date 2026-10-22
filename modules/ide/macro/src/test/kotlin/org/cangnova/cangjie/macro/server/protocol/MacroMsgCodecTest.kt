package org.cangnova.cangjie.macro.server.protocol

import MacroMsgFormat.MacroMsg
import MacroMsgFormat.MacroResult
import MacroMsgFormat.Token
import com.google.flatbuffers.FlatBufferBuilder
import org.cangnova.cangjie.macro.MacroTokenKind
import kotlin.test.assertEquals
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

    @Test
    fun expansionPreviewUsesSharedCjcTokenReconstruction() {
        val result = MacroMsgCodec.ParsedMacroResult(
            status = MacroMsgCodec.STATUS_SUCCESS,
            tokens = listOf(
                MacroMsgCodec.ParsedToken(MacroTokenKind.kindOf("IDENTIFIER").toInt(), "target"),
                MacroMsgCodec.ParsedToken(MacroTokenKind.kindOf("LPAREN").toInt(), "("),
                MacroMsgCodec.ParsedToken(MacroTokenKind.kindOf("STRING_LITERAL").toInt(), "generated"),
                MacroMsgCodec.ParsedToken(MacroTokenKind.kindOf("RPAREN").toInt(), ")"),
            ),
            diagnostics = emptyList(),
        )

        assertEquals("target(\"generated\")", result.toExpandedText())
    }

    @Test
    fun resultTokenDelimiterSurvivesFlatBufferParsing() {
        val parsed = MacroMsgCodec.parseMacroResult(
            rawResult(MacroMsgCodec.ParsedToken(
                kind = MacroTokenKind.kindOf("MULTILINE_RAW_STRING").toInt(),
                value = "raw body",
                delimiterNum = 2,
            )),
        )!!

        assertEquals(2, parsed.tokens.single().delimiterNum)
        assertEquals("##\"raw body\"##", parsed.toExpandedText())
    }

    @Test
    fun evalWithSingleIllegalTokenIsFailure() {
        val result = MacroMsgCodec.ParsedMacroResult(
            status = MacroMsgCodec.STATUS_EVAL,
            tokens = listOf(
                MacroMsgCodec.ParsedToken(
                    kind = MacroTokenKind.kindOf("ILLEGAL").toInt(),
                    value = "failed expansion",
                ),
            ),
            diagnostics = emptyList(),
        )

        assertFalse(result.isSuccess)
        assertTrue(result.isFailed)
    }

    private fun rawResult(token: MacroMsgCodec.ParsedToken): ByteArray {
        val builder = FlatBufferBuilder(256)
        val value = builder.createString(token.value)
        Token.startToken(builder)
        Token.addKind(builder, token.kind.toUByte())
        Token.addValue(builder, value)
        Token.addDelimiterNum(builder, token.delimiterNum.toUInt())
        val tokenOffset = Token.endToken(builder)
        val tokenVector = MacroResult.createTksVector(builder, intArrayOf(tokenOffset))
        val result = MacroResult.createMacroResult(
            builder,
            0,
            MacroMsgCodec.STATUS_SUCCESS,
            tokenVector,
            0,
            0,
            0,
        )
        val message = MacroMsg.createMacroMsg(builder, MacroMsgCodec.TYPE_MACRO_RESULT, result)
        builder.finish(message)
        return builder.sizedByteArray()
    }
}
