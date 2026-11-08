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
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CjpmPathResolverTest {

    private val anchor = Files.createTempDirectory("cjpm-anchor")

    @AfterTest
    fun tearDown() {
        anchor.toFile().deleteRecursively()
    }

    @Test
    fun `expands defined environment variable`() {
        val stdxRoot = Files.createTempDirectory("stdx")
        try {
            val resolved = CjpmPathResolver.resolve("\${CANGJIE_STDX_PATH}/lib", anchor) { name ->
                if (name == "CANGJIE_STDX_PATH") stdxRoot.toString() else null
            }
            assertNull(resolved.issues.firstOrNull())
            assertEquals(stdxRoot.resolve("lib"), resolved.path)
        } finally {
            stdxRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun `undefined environment variable fails with diagnostic`() {
        val resolved = CjpmPathResolver.resolve("\${CANGJIE_STDX_PATH}/lib", anchor) { null }
        assertNull(resolved.path)
        val issue = resolved.issues.single()
        assertEquals(PathIssueKind.UNDEFINED_ENV_VARIABLE, issue.kind)
        assertEquals(listOf("CANGJIE_STDX_PATH"), issue.variables)
    }

    @Test
    fun `relative path is anchored to manifest directory and normalized`() {
        val resolved = CjpmPathResolver.resolve("./libs/../deps", anchor) { null }
        assertEquals(anchor.resolve("deps"), resolved.path)
    }

    @Test
    fun `absolute path bypasses anchor`() {
        val absolute = Files.createTempDirectory("abs-target")
        try {
            val resolved = CjpmPathResolver.resolve(absolute.toString(), anchor) { null }
            assertEquals(absolute, resolved.path)
        } finally {
            absolute.toFile().deleteRecursively()
        }
    }

    @Test
    fun `tilde expands to user home`() {
        val resolved = CjpmPathResolver.resolve("~/.cjpm/cache", anchor) { null }
        val expected = Paths.get(System.getProperty("user.home"), ".cjpm", "cache").normalize()
        assertEquals(expected, resolved.path)
    }

    @Test
    fun `bare dollar variable is not expanded`() {
        val resolved = CjpmPathResolver.resolve("\$HOME/cache", anchor) { "ignored" }
        assertEquals(anchor.resolve("\$HOME").resolve("cache"), resolved.path)
    }

    @Test
    fun `blank path fails with empty issue`() {
        val resolved = CjpmPathResolver.resolve("   ", anchor) { null }
        assertNull(resolved.path)
        assertEquals(PathIssueKind.EMPTY_PATH, resolved.issues.single().kind)
    }

    @Test
    fun `undefinedVariables lists missing variables in order without duplicates`() {
        val missing = CjpmPathResolver.undefinedVariables("\${A}/\${B}/\${A}") { if (it == "A") "/a" else null }
        assertEquals(listOf("B"), missing)
    }

    @Test
    fun `undefinedVariables returns empty list when all variables are defined`() {
        val missing = CjpmPathResolver.undefinedVariables("\${A}/lib") { "/a" }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `undefinedVariables ignores plain paths`() {
        assertEquals(emptyList(), CjpmPathResolver.undefinedVariables("./libs/native") { null })
    }
}
