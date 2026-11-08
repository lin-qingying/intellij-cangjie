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

package org.cangnova.cangjie.cjpm.path

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CjpmLibraryFileRulesTest {

    private val tempDir = Files.createTempDirectory("cjpm-lib-rules")

    @AfterTest
    fun tearDown() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `returns null for non cjo file`() {
        assertNull(CjpmLibraryFileRules.find(tempDir.resolve("readme.txt")))
    }

    @Test
    fun `returns null when no library variant exists`() {
        val cjo = Files.writeString(tempDir.resolve("pro.xoo.cjo"), "")
        assertNull(CjpmLibraryFileRules.find(cjo))
    }

    @Test
    fun `finds stdx mingw style dll next to cjo`() {
        // stdx Windows 动态库布局：stdx.actors.cjo + libstdx.actors.dll（lib 前缀 + dll）
        if (!System.getProperty("os.name")?.contains("windows", ignoreCase = true)!!) return

        val dir = Files.createTempDirectory("stdx-mingw")
        try {
            val cjo = dir.resolve("stdx.actors.cjo")
            Files.writeString(cjo, "")
            Files.writeString(dir.resolve("libstdx.actors.dll"), "")
            Files.writeString(dir.resolve("libstdx.actors.dll.a"), "")

            val found = CjpmLibraryFileRules.find(cjo)
            assertNotNull(found)
            // 导入库 .dll.a 的候选优先级高于 .dll
            assertEquals("libstdx.actors.dll.a", found.fileName.toString())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `finds dll when import library is absent`() {
        if (!System.getProperty("os.name")?.contains("windows", ignoreCase = true)!!) return

        val dir = Files.createTempDirectory("stdx-dll-only")
        try {
            val cjo = dir.resolve("stdx.core.cjo")
            Files.writeString(cjo, "")
            Files.writeString(dir.resolve("libstdx.core.dll"), "")

            val found = CjpmLibraryFileRules.find(cjo)
            assertNotNull(found)
            assertEquals("libstdx.core.dll", found.fileName.toString())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
