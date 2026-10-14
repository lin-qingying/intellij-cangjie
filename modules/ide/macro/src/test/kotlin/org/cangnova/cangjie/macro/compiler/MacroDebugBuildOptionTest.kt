/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacroDebugBuildOptionTest {
    @Test
    fun `toggle adds option without discarding existing flags`() {
        assertEquals(
            "\"-g -O1 --debug-macro\"",
            MacroDebugBuildOption.toggleTomlLiteral("\"-g -O1\""),
        )
    }

    @Test
    fun `toggle removes only the standalone option`() {
        assertEquals(
            "\"-g -O1\"",
            MacroDebugBuildOption.toggleTomlLiteral("\"-g --debug-macro -O1\""),
        )
        assertTrue(MacroDebugBuildOption.isEnabled("--debug-macro-extra --debug-macro"))
        assertFalse(MacroDebugBuildOption.isEnabled("--debug-macro-extra"))
    }

    @Test
    fun `toggle preserves literal string delimiter and rejects unsupported values`() {
        assertEquals("'--debug-macro'", MacroDebugBuildOption.toggleTomlLiteral("''"))
        assertNull(MacroDebugBuildOption.toggleTomlLiteral("\"\"\"multi-line\"\"\""))
    }
}
