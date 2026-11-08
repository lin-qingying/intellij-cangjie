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
import kotlin.test.assertTrue

class CjpmTomlParserNormalizeTest {

    @Test
    fun `parses manifest with header swallowed by comment`() {
        // 中心仓 stdx-1.2.0 的真实清单片段：注释行尾直接跟着 [package]
        val content = """
            # See https://cangjie-lang.cn/pages/LICENSE for license information.[package]
              cjc-version = "1.2.0"
              name = "stdx"
              version = "1.2.0"
              src-dir = "src/stdx"
              output-type = "static"
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertNotNull(config.`package`)

        assertEquals("stdx", config.`package`.name)
        assertEquals("1.2.0", config.`package`.version)
        assertEquals("src/stdx", config.`package`.srcDir)
    }

    @Test
    fun `does not activate commented out dependency table`() {
        // 注释掉的依赖表必须保持注释，否则会静默改变依赖集合
        val content = """
            [package]
            cjc-version = "1.0.0"
            name = "app"
            version = "0.1.0"
            output-type = "executable"

            # [dependencies]
            # stdx = "1.1.0"
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertNotNull(config.`package`)
        assertTrue(config.dependencies.isEmpty(), "注释掉的 [dependencies] 不应被激活，实际：${config.dependencies}")
    }

    @Test
    fun `parses manifest with value followed by header`() {
        // 同一清单中的 `exclude = [...][package.package-configuration."stdx.compress.zlib"]`
        val content = """
            [package]
              cjc-version = "1.2.0"
              name = "stdx"
              version = "1.2.0"
              output-type = "static"
              exclude = ["build_temp", "third_party/zlib"][package.package-configuration."stdx.compress.zlib"]
              package-configuration = {}
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertNotNull(config.`package`)

        assertEquals("stdx", config.`package`.name)
        // exclude 表头拆行后不应破坏包字段解析
        assertEquals("1.2.0", config.`package`.version)
    }

    @Test
    fun `parses manifest with stacked headers`() {
        // yaml4cj-1.0.4 的真实清单片段：两个表头连写
        val content = """
            [dependencies][package]
              cjc-version = "1.0.5"
              name = "yaml4cj"
              version = "1.0.4"
              output-type = "dynamic"
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertNotNull(config.`package`)

        assertEquals("yaml4cj", config.`package`.name)
    }

    @Test
    fun `array values are not split as headers`() {
        val content = """
            [package]
              cjc-version = "1.0.5"
              name = "demo"
              version = "1.0.0"
              output-type = "executable"
              exclude = ["a", "b/c"]

            [target.x86_64-w64-mingw32.bin-dependencies]
              path-option = [ "${'$'}{CANGJIE_STDX_PATH}/dynamic/stdx" ]
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertNotNull(config.`package`)
        assertEquals("demo", config.`package`.name)

        val binDeps = config.target["x86_64-w64-mingw32"]?.binDependencies
        assertNotNull(binDeps)
        assertEquals(1, binDeps.pathOption?.size)
    }

    @Test
    fun `parses dependency declared as version string`() {
        // cjpm 官方简写：`"stdx" = "1.2.0"`，等价于只声明版本号
        val content = """
            [package]
              cjc-version = "1.1.0"
              name = "mariadb"
              version = "2.0.2"
              output-type = "static"

            [dependencies]
              "stdx" = "1.2.0"
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertNotNull(config.`package`)

        val stdx = config.dependencies["stdx"]
        assertNotNull(stdx)
        assertEquals("1.2.0", stdx.version)
        assertEquals(null, stdx.path)
        assertEquals(null, stdx.git)
    }

    @Test
    fun `parses mixed string and table dependency declarations`() {
        val content = """
            [package]
              cjc-version = "1.1.0"
              name = "demo"
              version = "1.0.0"
              output-type = "executable"

            [dependencies]
              "stdx" = "1.2.0"
              "yaml4cj" = { version = "1.0.4" }
              "local" = { path = "./libs/local" }
        """.trimIndent()

        val config = CjpmTomlParser.parse(content)
        assertEquals(setOf("stdx", "yaml4cj", "local"), config.dependencies.keys)
        assertEquals("1.2.0", config.dependencies["stdx"]?.version)
        assertEquals("1.0.4", config.dependencies["yaml4cj"]?.version)
        assertEquals("./libs/local", config.dependencies["local"]?.path)
    }
}
