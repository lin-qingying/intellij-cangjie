package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.util.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.MacroLineAnchor

class MacroExpansionDrilldownViewTest {
    @Test
    fun enteringNestedContributionsRebasesRangesDepthAndSourceAnchors() {
        val view = MacroExpansionDrilldownView(
            text = "root\nouter\nend",
            macroName = "Root",
            contributions = listOf(
                MacroExpansionContribution(TextRange(0, 14), "Root", expansionDepth = 0),
                MacroExpansionContribution(TextRange(5, 10), "Outer", expansionDepth = 1),
                MacroExpansionContribution(TextRange(6, 9), "Inner", expansionDepth = 2),
                MacroExpansionContribution(TextRange(7, 8), "Leaf", expansionDepth = 3),
            ),
            lineAnchors = listOf(
                MacroLineAnchor(1, 1),
                MacroLineAnchor(2, 1),
                MacroLineAnchor(3, 1),
            ),
        )

        val outerView = view.enter(view.nestedContributions.single())
        assertEquals("outer", outerView.text)
        assertEquals("Outer", outerView.macroName)
        assertEquals(listOf(MacroExpansionContribution(TextRange(1, 4), "Inner", 1)), outerView.nestedContributions)
        assertEquals(listOf(MacroLineAnchor(2, 1)), outerView.lineAnchors)

        val innerView = outerView.enter(outerView.nestedContributions.single())
        assertEquals("ute", innerView.text)
        assertEquals(listOf(MacroExpansionContribution(TextRange(1, 2), "Leaf", 1)), innerView.nestedContributions)
    }
}
