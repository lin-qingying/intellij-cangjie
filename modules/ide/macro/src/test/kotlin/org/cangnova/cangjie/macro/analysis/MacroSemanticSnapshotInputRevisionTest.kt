package org.cangnova.cangjie.macro.analysis

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacroSemanticSnapshotInputRevisionTest {
    private val captured = MacroSemanticSnapshotInputRevision(
        psiModificationCount = 12,
        compilerSettingsModificationCount = 4,
        projectSdkId = "sdk-a",
    )

    @Test
    fun matchingInputRevisionCanBePublished() {
        assertTrue(captured.matches(12, 4, "sdk-a"))
    }

    @Test
    fun psiModificationRejectsStaleConstruction() {
        assertFalse(captured.matches(13, 4, "sdk-a"))
    }

    @Test
    fun compilerSettingsModificationRejectsStaleConstruction() {
        assertFalse(captured.matches(12, 5, "sdk-a"))
    }

    @Test
    fun projectSdkReplacementRejectsStaleConstruction() {
        assertFalse(captured.matches(12, 4, "sdk-b"))
        assertFalse(captured.matches(12, 4, null))
    }
}
