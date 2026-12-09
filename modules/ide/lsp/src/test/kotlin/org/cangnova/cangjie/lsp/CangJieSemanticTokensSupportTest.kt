package org.cangnova.cangjie.lsp

import org.cangnova.cangjie.highlighter.CangJieHighlightingColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CangJieSemanticTokensSupportTest {
    private val support = CangJieSemanticTokensSupport()

    @Test
    fun everyAdvertisedTokenTypeHasAnIntelliJTextAttributeMapping() {
        support.tokenTypes.forEach { tokenType ->
            assertNotNull("Missing TextAttributesKey for $tokenType", support.getTextAttributesKey(tokenType, emptyList()))
        }
    }

    @Test
    fun commonCangJieTokensUseTheCangJieColorSchemeKeys() {
        assertEquals(CangJieHighlightingColors.KEYWORD, support.getTextAttributesKey("keyword", emptyList()))
        assertEquals(CangJieHighlightingColors.MACRO_CALL, support.getTextAttributesKey("macro", emptyList()))
        assertEquals(CangJieHighlightingColors.SAFE_ACCESS, support.getTextAttributesKey("operator", listOf("safeAccess")))
        assertEquals(CangJieHighlightingColors.ANNOTATION, support.getTextAttributesKey("decorator", emptyList()))
    }
}
