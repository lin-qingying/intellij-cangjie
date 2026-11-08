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

package org.cangnova.cangjie.project.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CjTargetConditionTest {

    private val windowsTriple = "x86_64-w64-mingw32"
    private val linuxTriple = "x86_64-unknown-linux-gnu"
    private val macosTriple = "aarch64-apple-darwin"

    @Test
    fun `null declaration matches any platform`() {
        assertTrue(CjTargetCondition.matches(null, windowsTriple))
        assertTrue(CjTargetCondition.matches("", linuxTriple))
        assertTrue(CjTargetCondition.matches(null, null))
    }

    @Test
    fun `exact triple matches only itself`() {
        assertTrue(CjTargetCondition.matches(windowsTriple, windowsTriple))
        assertFalse(CjTargetCondition.matches(windowsTriple, linuxTriple))
        assertFalse(CjTargetCondition.matches(windowsTriple, null))
    }

    @Test
    fun `cfg windows flag follows triple os`() {
        assertTrue(CjTargetCondition.matches("cfg(windows)", windowsTriple))
        assertFalse(CjTargetCondition.matches("cfg(windows)", linuxTriple))
    }

    @Test
    fun `cfg unix covers linux and macos`() {
        assertTrue(CjTargetCondition.matches("cfg(unix)", linuxTriple))
        assertTrue(CjTargetCondition.matches("cfg(unix)", macosTriple))
        assertFalse(CjTargetCondition.matches("cfg(unix)", windowsTriple))
    }

    @Test
    fun `cfg key value predicates`() {
        assertTrue(CjTargetCondition.matches("cfg(target_os = \"linux\")", linuxTriple))
        assertTrue(CjTargetCondition.matches("cfg(target_os = \"darwin\")", macosTriple))
        assertTrue(CjTargetCondition.matches("cfg(target_arch = \"x86_64\")", windowsTriple))
        assertFalse(CjTargetCondition.matches("cfg(target_os = \"linux\")", windowsTriple))
    }

    @Test
    fun `cfg combinators all any not`() {
        assertTrue(
            CjTargetCondition.matches("cfg(all(unix, target_arch = \"x86_64\"))", linuxTriple)
        )
        assertFalse(
            CjTargetCondition.matches("cfg(all(unix, target_arch = \"x86_64\"))", macosTriple)
        )
        assertTrue(
            CjTargetCondition.matches("cfg(any(windows, target_os = \"macos\"))", macosTriple)
        )
        assertTrue(CjTargetCondition.matches("cfg(not(windows))", linuxTriple))
        assertFalse(CjTargetCondition.matches("cfg(not(windows))", windowsTriple))
    }
}
