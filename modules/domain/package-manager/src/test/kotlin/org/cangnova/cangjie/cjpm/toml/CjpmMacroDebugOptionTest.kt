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

package org.cangnova.cangjie.cjpm.toml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CjpmMacroDebugOptionTest {
    @Test
    fun `enable appends option and keeps existing compiler flags`() {
        assertEquals("-g -O1 --debug-macro", CjpmMacroDebugOption.updateOptions("-g -O1", enabled = true))
    }

    @Test
    fun `disable removes only standalone macro debug option`() {
        assertEquals("-g -O1", CjpmMacroDebugOption.updateOptions("-g --debug-macro -O1", enabled = false))
        assertEquals("--debug-macro-extra", CjpmMacroDebugOption.updateOptions("--debug-macro-extra", enabled = false))
    }

    @Test
    fun `checking requires an independent argument token`() {
        assertTrue(CjpmMacroDebugOption.isEnabled("--debug-macro-extra --debug-macro"))
        assertFalse(CjpmMacroDebugOption.isEnabled("--debug-macro-extra"))
    }
}
