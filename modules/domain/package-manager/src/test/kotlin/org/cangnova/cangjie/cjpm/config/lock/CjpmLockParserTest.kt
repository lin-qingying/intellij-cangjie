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

package org.cangnova.cangjie.cjpm.config.lock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CjpmLockParserTest {

    @Test
    fun `parses cjpm 1_1 x squashed header format`() {
        // cjpm 1.1.x 实测写出的格式：version 行与 [requires] 表头挤在同一行
        val content = "version = 0[requires]\n  stdx = {version = \"1.2.0\"}\n"
        val lock = CjpmLockParser.parse(content)

        assertNotNull(lock)
        assertEquals(0, lock.version)
        assertEquals(setOf("stdx"), lock.requires.keys)
        val stdx = lock.requires["stdx"]
        assertTrue(stdx is LockedDependency.Registry)
        assertEquals("1.2.0", (stdx as LockedDependency.Registry).version)
    }

    @Test
    fun `parses standard multi line format`() {
        val content = "version = 1\n\n[requires.demo]\nversion = \"0.1.0\"\n"
        val lock = CjpmLockParser.parse(content)

        assertNotNull(lock)
        assertEquals(1, lock.version)
        assertTrue(lock.requires["demo"] is LockedDependency.Registry)
    }
}
