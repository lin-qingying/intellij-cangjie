package org.cangnova.cangjie.macro.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

class MacroSemanticSnapshotConstructionRetryTest {
    @Test
    fun changedInputIsRecapturedUntilOneAttemptCompletes() {
        var attempts = 0
        var stabilizationWaits = 0

        runMacroSemanticSnapshotConstructionUntilStable(
            shouldContinue = { true },
            waitForInputStabilization = { stabilizationWaits++ },
        ) {
            attempts++
            if (attempts < 3) {
                MacroSnapshotConstructionAttempt.INPUT_CHANGED
            } else {
                MacroSnapshotConstructionAttempt.COMPLETED
            }
        }

        assertEquals(3, attempts)
        assertEquals(2, stabilizationWaits)
    }

    @Test
    fun invalidatedSessionStopsAfterTheCurrentAttempt() {
        var sessionActive = true
        var attempts = 0
        var stabilizationWaits = 0

        runMacroSemanticSnapshotConstructionUntilStable(
            shouldContinue = { sessionActive },
            waitForInputStabilization = {
                stabilizationWaits++
                sessionActive = false
            },
        ) {
            attempts++
            MacroSnapshotConstructionAttempt.INPUT_CHANGED
        }

        assertEquals(1, attempts)
        assertEquals(1, stabilizationWaits)
    }
}
