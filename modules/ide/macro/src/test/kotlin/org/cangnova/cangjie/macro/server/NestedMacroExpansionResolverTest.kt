package org.cangnova.cangjie.macro.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.cangnova.cangjie.macro.server.protocol.MacroMsgCodec
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.MacroExpansionError

class NestedMacroExpansionResolverTest {
    @Test
    fun expandsSiblingAndNestedMacrosWithRebasedContributionsAndParentNames() {
        val requestBatches = mutableListOf<List<MacroMsgCodec.MacroCallInfo>>()
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { text, _, _ ->
                MACRO_CALL.findAll(text).map { match ->
                    val name = match.groupValues[1]
                    NestedMacroCall(
                        callInfo = MacroMsgCodec.MacroCallInfo(idName = name, methodName = name),
                        startOffset = match.range.first,
                        endOffset = match.range.last + 1,
                    )
                }.toList()
            },
            expandCalls = { calls, _, _ ->
                requestBatches += calls
                calls.map { call ->
                    val expansion = when (call.idName) {
                        "A" -> "left @C() right"
                        "B" -> "expanded B output longer"
                        "C" -> "leaf"
                        else -> error("Unexpected macro ${call.idName}")
                    }
                    MacroMsgCodec.ParsedMacroResult(
                        status = MacroMsgCodec.STATUS_SUCCESS,
                        tokens = listOf(MacroMsgCodec.ParsedToken(kind = 0, value = expansion)),
                        diagnostics = emptyList(),
                    )
                }
            },
        )

        val result = resolver.resolve(
            text = "before @A() middle @B() after",
            macroLibs = emptyList(),
            parentNames = listOf("Root"),
            depth = 1,
            timeoutMs = 1000,
        )

        assertEquals("before left leaf right middle expanded B output longer after", result.text)
        assertEquals(listOf("A", "B"), requestBatches[0].map { it.idName })
        assertEquals(listOf(listOf("Root"), listOf("Root")), requestBatches[0].map { it.parentNames })
        assertEquals(listOf("C"), requestBatches[1].map { it.idName })
        assertEquals(listOf(listOf("Root", "A")), requestBatches[1].map { it.parentNames })

        val contributionByMacro = result.contributions.associateBy { it.macroName }
        assertContribution(result, contributionByMacro.getValue("A"), "left leaf right", depth = 1)
        assertContribution(result, contributionByMacro.getValue("C"), "leaf", depth = 2)
        assertContribution(result, contributionByMacro.getValue("B"), "expanded B output longer", depth = 1)
    }

    @Test
    fun expandsOnlyOutermostCallBeforeRecursingIntoItsResult() {
        val requestBatches = mutableListOf<List<MacroMsgCodec.MacroCallInfo>>()
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { text, _, _ ->
                if (text == "@Outer(@Inner())") {
                    listOf(
                        nestedCall("Outer", 0, text.length),
                        nestedCall("Inner", text.indexOf("@Inner()"), text.indexOf("@Inner()") + "@Inner()".length),
                    )
                } else {
                    MACRO_CALL.findAll(text).map { match ->
                        val name = match.groupValues[1]
                        nestedCall(name, match.range.first, match.range.last + 1)
                    }.toList()
                }
            },
            expandCalls = { calls, _, _ ->
                requestBatches += calls
                calls.map { call ->
                    val expansion = when (call.idName) {
                        "Outer" -> "@Inner()"
                        "Inner" -> "expanded"
                        else -> error("Unexpected macro ${call.idName}")
                    }
                    success(expansion)
                }
            },
        )

        val result = resolver.resolve("@Outer(@Inner())", emptyList(), listOf("Root"), depth = 1, timeoutMs = 1000)

        assertEquals("expanded", result.text)
        assertEquals(listOf("Outer"), requestBatches[0].map { it.idName })
        assertEquals(listOf("Inner"), requestBatches[1].map { it.idName })
        assertEquals(listOf("Root", "Outer"), requestBatches[1].single().parentNames)
        assertEquals(listOf("Outer", "Inner"), result.contributions.map { it.macroName })
        assertEquals(listOf(1, 2), result.contributions.map { it.expansionDepth })
    }

    @Test
    fun failedNestedExpansionFailsTheParentProduct() {
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { text, _, _ ->
                MACRO_CALL.findAll(text).map { match ->
                    val name = match.groupValues[1]
                    nestedCall(name, match.range.first, match.range.last + 1)
                }.toList()
            },
            expandCalls = { calls, _, _ ->
                calls.map { call ->
                    if (call.idName == "Fail") failure() else success("ok")
                }
            },
        )

        val error = assertFailsWith<MacroExpansionError.ExpansionFailed> {
            resolver.resolve("@Good() + @Fail()", emptyList(), emptyList(), depth = 1, timeoutMs = 1000)
        }
        assertEquals("Fail", error.macroName)
        assertEquals("Macro result status=${MacroMsgCodec.STATUS_FAIL}", error.reason)
    }

    @Test
    fun rejectsProtocolResponsesThatDoNotMatchRequestedCalls() {
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { _, _, _ -> listOf(nestedCall("A", 0, 4)) },
            expandCalls = { _, _, _ -> emptyList() },
        )

        val error = assertFailsWith<IllegalStateException> {
            resolver.resolve("@A()", emptyList(), emptyList(), depth = 1, timeoutMs = 1000)
        }

        assertEquals("LSPMacroServer returned 0 results for 1 nested macro calls", error.message)
    }

    @Test
    fun rejectsUnfinishedExpansionAtTheConfiguredMaximumDepth() {
        var requestCount = 0
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { text, _, _ ->
                MACRO_CALL.findAll(text).map { match ->
                    nestedCall(match.groupValues[1], match.range.first, match.range.last + 1)
                }.toList()
            },
            expandCalls = { calls, _, _ ->
                requestCount += calls.size
                calls.map { success("@A()") }
            },
            maxNestingDepth = 3,
        )

        val error = assertFailsWith<IllegalStateException> {
            resolver.resolve("@A()", emptyList(), emptyList(), depth = 1, timeoutMs = 1000)
        }
        assertEquals("Nested macro expansion exceeds the configured maximum depth 3", error.message)
        assertEquals(3, requestCount)
    }

    @Test
    fun expandsFiniteDeepMacroChainWithoutTruncation() {
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { text, _, _ ->
                MACRO_CALL.findAll(text).map { nestedCall(it.groupValues[1], it.range.first, it.range.last + 1) }.toList()
            },
            expandCalls = { calls, _, depth -> calls.map { success(if (depth == 32) "42" else "@A()") } },
        )
        val result = resolver.resolve("@A()", emptyList(), emptyList(), depth = 1, timeoutMs = 1000)
        assertEquals("42", result.text)
        assertEquals((1..32).toList(), result.contributions.map { it.expansionDepth })
    }

    @Test
    fun refusesToPublishWhenTheFinalExtractionExceedsTheDeadline() {
        val resolver = NestedMacroExpansionResolver(
            extractCalls = { _, _, _ -> Thread.sleep(25); emptyList() },
            expandCalls = { _, _, _ -> error("An empty extraction cannot issue a protocol request") },
        )
        val error = assertFailsWith<LspMacroServerRequestTimeoutException> {
            resolver.resolve("42", emptyList(), emptyList(), depth = 1, timeoutMs = 5)
        }
        assertEquals(5, error.timeoutMs)
    }

    private fun assertContribution(
        result: NestedMacroExpansion,
        contribution: MacroExpansionContribution,
        expectedText: String,
        depth: Int,
    ) {
        assertEquals(expectedText, result.text.substring(contribution.textRange.startOffset, contribution.textRange.endOffset))
        assertEquals(depth, contribution.expansionDepth)
    }

    private fun nestedCall(name: String, startOffset: Int, endOffset: Int) = NestedMacroCall(
        callInfo = MacroMsgCodec.MacroCallInfo(idName = name, methodName = name),
        startOffset = startOffset,
        endOffset = endOffset,
    )

    private fun success(text: String) = MacroMsgCodec.ParsedMacroResult(
        status = MacroMsgCodec.STATUS_SUCCESS,
        tokens = listOf(MacroMsgCodec.ParsedToken(kind = 0, value = text)),
        diagnostics = emptyList(),
    )

    private fun failure() = MacroMsgCodec.ParsedMacroResult(
        status = MacroMsgCodec.STATUS_FAIL,
        tokens = emptyList(),
        diagnostics = emptyList(),
    )

    private companion object {
        val MACRO_CALL = Regex("@([A-Z][A-Za-z0-9_]*)\\(\\)")
    }
}
