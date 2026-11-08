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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CjpmEffectiveConfigBuilderTest {

    private val manifest = """
        [package]
        cjc-version = "0.1.0"
        name = "demo"
        version = "1.0.0"
        output-type = "executable"

        [dependencies]
        global-dep = { path = "./libs/global" }

        [target.x86_64-w64-mingw32]
        compile-option = "-O2"

        [target.x86_64-w64-mingw32.dependencies]
        win-dep = { path = "./libs/win" }
        global-dep = { path = "./libs/win-override" }

        [target.x86_64-w64-mingw32.bin-dependencies]
        path-option = ["./native/win"]

        [target.x86_64-w64-mingw32.debug]
        compile-option = "-g"

        [target.x86_64-unknown-linux-gnu.bin-dependencies]
        path-option = ["./native/linux"]
    """.trimIndent()

    @Test
    fun `merges global and target dependencies with target override`() {
        val config = CjpmTomlParser.parse(manifest)
        val effective = CjpmEffectiveConfigBuilder.forTarget(config, "x86_64-w64-mingw32")

        assertEquals(setOf("global-dep", "win-dep"), effective.dependencies.keys)
        assertEquals("./libs/win-override", effective.dependencies["global-dep"]?.path)
        assertEquals("-O2", effective.compileOption)
        assertNotNull(effective.binDependencies)
        assertEquals(listOf("./native/win"), effective.binDependencies?.pathOption)
        assertEquals("x86_64-w64-mingw32", effective.targetTriple)
    }

    @Test
    fun `build mode merges debug sub config with higher priority`() {
        val config = CjpmTomlParser.parse(manifest)
        val effective = CjpmEffectiveConfigBuilder.forTarget(config, "x86_64-w64-mingw32", CjpmBuildMode.DEBUG)

        assertEquals("-g", effective.compileOption)
        // debug 子配置未声明 bin-dependencies 时保留 target 段内容
        assertEquals(listOf("./native/win"), effective.binDependencies?.pathOption)
    }

    @Test
    fun `unknown triple falls back to global only`() {
        val config = CjpmTomlParser.parse(manifest)
        val effective = CjpmEffectiveConfigBuilder.forTarget(config, "riscv64-unknown-linux-gnu")

        assertEquals(setOf("global-dep"), effective.dependencies.keys)
        assertNull(effective.binDependencies)
        assertNull(effective.compileOption)
        assertNull(effective.targetTriple)
    }

    @Test
    fun `platform sections stay isolated`() {
        val config = CjpmTomlParser.parse(manifest)
        val linux = CjpmEffectiveConfigBuilder.forTarget(config, "x86_64-unknown-linux-gnu")

        assertEquals(listOf("./native/linux"), linux.binDependencies?.pathOption)
        assertEquals(setOf("global-dep"), linux.dependencies.keys)
        assertNull(linux.compileOption)
    }
}
