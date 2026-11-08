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

package org.cangnova.cangjie.cjpm.config.toml

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.cangnova.cangjie.cjpm.path.CjpmPathResolver
import org.cangnova.cangjie.cjpm.path.PathIssueKind

/**
 * 验证官方文档风格的 `[target.<triple>.bin-dependencies] path-option` 写法
 * 能够被解析，且 `${CANGJIE_STDX_PATH}` 占位符能按环境变量语义落地。
 */
class CjpmTargetBinDependenciesParseTest {

    private val manifest = """
        [target.x86_64-w64-mingw32]
        [target.x86_64-w64-mingw32.bin-dependencies]
        path-option = ["@STDX@"]

        [target.x86_64-unknown-linux-gnu]
        [target.x86_64-unknown-linux-gnu.bin-dependencies]
        path-option = ["@STDX@"]

        [target.x86_64-apple-darwin]
        [target.x86_64-apple-darwin.bin-dependencies]
        path-option = ["@STDX@"]

        [target.aarch64-apple-darwin]
        [target.aarch64-apple-darwin.bin-dependencies]
        path-option = ["@STDX@"]

        [target.aarch64-unknown-linux-gnu]
        [target.aarch64-unknown-linux-gnu.bin-dependencies]
        path-option = ["@STDX@"]
    """.trimIndent().replace("@STDX@", "\${CANGJIE_STDX_PATH}")

    @Test
    fun `parses all five target platforms bin dependencies`() {
        val config = CjpmTomlParser.parse(manifest)

        val expectedTriples = setOf(
            "x86_64-w64-mingw32",
            "x86_64-unknown-linux-gnu",
            "x86_64-apple-darwin",
            "aarch64-apple-darwin",
            "aarch64-unknown-linux-gnu",
        )
        assertEquals(expectedTriples, config.target.keys)

        config.target.values.forEach { targetConfig ->
            val binDeps = targetConfig.binDependencies
            assertTrue(binDeps != null, "bin-dependencies section should be parsed")
            assertEquals(listOf("\${CANGJIE_STDX_PATH}"), binDeps?.pathOption)
        }
    }

    @Test
    fun `stdx entry resolves to expanded absolute path when env is defined`() {
        val stdxRoot = Files.createTempDirectory("stdx")
        try {
            val resolved = CjpmPathResolver.resolve("\${CANGJIE_STDX_PATH}", stdxRoot) { name ->
                if (name == "CANGJIE_STDX_PATH") stdxRoot.toString() else null
            }
            assertNull(resolved.issues.firstOrNull())
            assertEquals(stdxRoot, resolved.path)
        } finally {
            stdxRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun `stdx entry fails with diagnostic when env is missing`() {
        val resolved = CjpmPathResolver.resolve("\${CANGJIE_STDX_PATH}", stdxAnchor()) { null }
        assertNull(resolved.path)
        val issue = resolved.issues.single()
        assertEquals(PathIssueKind.UNDEFINED_ENV_VARIABLE, issue.kind)
        assertEquals(listOf("CANGJIE_STDX_PATH"), issue.variables)
    }

    private fun stdxAnchor() = Files.createTempDirectory("cjpm-stdx-anchor")
}
