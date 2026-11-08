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

import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CjpmLockFileCacheTest {

    private val tempDir = Files.createTempDirectory("cjpm-lock-cache")

    @AfterTest
    fun tearDown() {
        CjpmLockFileCache.clear()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `parses and caches by fingerprint`() {
        val lockPath = tempDir.resolve("cjpm.lock")
        Files.writeString(lockPath, "[requires.demo]\npath = \"./libs/demo\"\n")

        val first = CjpmLockFileCache.getLockFile(lockPath)
        assertNotNull(first)
        assertTrue(first.requires.containsKey("demo"))
        // 指纹未变：返回同一实例，避免重复读盘解析
        assertSame(first, CjpmLockFileCache.getLockFile(lockPath))

        // 内容变更（体积变化保证指纹变化，规避 mtime 粒度问题）
        Files.writeString(
            lockPath,
            "[requires.demo]\npath = \"./libs/demo\"\n\n[requires.extra]\npath = \"./libs/extra\"\n"
        )
        val second = CjpmLockFileCache.getLockFile(lockPath)
        assertNotNull(second)
        assertTrue(second.requires.containsKey("extra"))
    }

    @Test
    fun `missing file yields null and is not cached as hit`() {
        assertNull(CjpmLockFileCache.getLockFile(tempDir.resolve("not-exist.lock")))
        assertNull(CjpmLockFileCache.getLockFile(Paths.get("D:", "definitely", "missing", "cjpm.lock")))
    }
}
