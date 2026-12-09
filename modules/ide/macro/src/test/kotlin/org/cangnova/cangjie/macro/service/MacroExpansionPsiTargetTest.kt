package org.cangnova.cangjie.macro.service

import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase

/** 使用真实 PSI 验证预览光标选中当前宏 owner，不误选外层或相邻调用。 */
class MacroExpansionPsiTargetTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testNestedDeclarationMacroSelectsItsOwnPsiOwner() {
        val file = parse("""
            package probe
            @ContextOuter
            class ContextMacroProbe {
                @ContextInner
                var firstCount: Int64 = 40
            }
        """)
        val inner = assertNotNull(file.macroExpressionAtOffset(file.text.indexOf("@ContextInner") + 2))
        assertEquals("ContextInner", inner.shortName?.asString())
        val outer = assertNotNull(file.macroExpressionAtOffset(file.text.indexOf("@ContextOuter") + 2))
        assertNotSame(outer, inner)
        assertTrue(outer.textRange.contains(inner.textRange))
    }

    fun testSiblingMacroIsSelectedFromTheCurrentCaret() {
        val file = parse("""
            package probe
            func expressionMacroProbe(): Int64 {
                let constant: Int64 = @MakeInt64()
                let echoed: Int64 = @EchoTokens(1 + 1)
                return constant + echoed
            }
        """)
        val first = file.macroExpressionAtOffset(file.text.indexOf("@MakeInt64") + 2)
        val second = file.macroExpressionAtOffset(file.text.indexOf("@EchoTokens") + 2)
        assertEquals("MakeInt64", first?.shortName?.asString())
        assertEquals("EchoTokens", second?.shortName?.asString())
        assertNotSame(first, second)
    }

    fun testCaretOutsideAMacroHasNoMacroTarget() {
        val file = parse("""
            package probe
            func expressionMacroProbe(): Int64 {
                let constant: Int64 = @MakeInt64()
                return constant
            }
        """)
        assertNull(file.macroExpressionAtOffset(file.text.indexOf("return constant") + 2))
        assertNull(file.macroExpressionAtOffset(-1))
        assertNull(file.macroExpressionAtOffset(file.textLength))
    }

    private fun parse(source: String): CjFile = CjPsiFactory(project).createFile("macroSelection.cj", source.trimIndent())
}
