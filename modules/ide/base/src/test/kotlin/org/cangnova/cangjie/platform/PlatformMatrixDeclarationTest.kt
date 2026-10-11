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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.platform

import com.intellij.openapi.application.ApplicationInfo
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 平台矩阵声明与实际测试平台的机械对齐（任务 12.7 的「未测平台不得声明兼容」）。
 *
 * 这条验收过去只能靠人记得「改了 `untilBuild` 要去别的平台跑一遍」——而声明兼容却从没测过的
 * 平台，后果是**静默**的：插件能被装上去，然后在用户机器上抛 `NoSuchMethodError`。
 * 因此把三件事钉成判据：
 * 1. 声明的兼容区间 `sinceBuild`/`untilBuild` 与构建目标 `platformVersion` 一致；
 * 2. 每个声明兼容的平台都有 `platform/<版本>/` 差异目录（平台 API 差异只许放那里）；
 * 3. **正在跑测试的平台**就是声明兼容的基线平台——声明里多写一个版本，这条就会红。
 */
class PlatformMatrixDeclarationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    /**
     * 声明的平台必须与构建目标、差异目录、正在跑测试的平台四者一致。
     */
    fun testDeclaredPlatformIsTheOneUnderTest() {
        val root = locateRepositoryRoot()
        val properties = Properties().apply {
            root.resolve("gradle.properties").inputStream().use { load(it) }
        }

        val sinceBuild = requireNotNull(properties.getProperty("sinceBuild")) { "gradle.properties 必须声明 sinceBuild" }
        val untilBuild = requireNotNull(properties.getProperty("untilBuild")) { "gradle.properties 必须声明 untilBuild" }
        val platformVersion = requireNotNull(properties.getProperty("platformVersion")) {
            "gradle.properties 必须声明 platformVersion"
        }

        // JUnit3 的 `assertEquals` 是 (message, expected, actual)：位置参数会把消息当成期望值，
        // 因此这里一律用命名参数走 kotlin.test 的重载（同仓其它测试也有同样的注记）。
        assertEquals(
            expected = sinceBuild,
            actual = platformVersion,
            message = "构建目标平台必须就是声明的兼容基线：改了声明就必须同时改构建目标",
        )
        assertTrue(
            root.resolve("platform").resolve(platformVersion).isDirectory(),
            "每个声明兼容的平台都必须有 platform/<版本>/ 差异目录（平台 API 差异只放那里）",
        )
        assertTrue(
            untilBuild.startsWith("$sinceBuild.") || untilBuild == sinceBuild,
            "兼容上限必须落在已测基线之内（当前 sinceBuild=$sinceBuild, untilBuild=$untilBuild）：" +
                "未测平台不得声明兼容",
        )

        val runningBaseline = ApplicationInfo.getInstance().build.baselineVersion
        assertEquals(
            expected = sinceBuild.toInt(),
            actual = runningBaseline,
            message = "跑测试的平台必须就是声明兼容的平台（未测平台不得声明兼容）",
        )
    }

    /**
     * 自本测试文件向上找到宿主仓根（含 `settings.gradle.kts` 的那层）。
     */
    private fun locateRepositoryRoot(): Path {
        var current: Path? = Path.of("").toAbsolutePath().normalize()
        while (current != null) {
            if (current.resolve("settings.gradle.kts").exists()) return current
            current = current.parent
        }
        error("找不到含 settings.gradle.kts 的仓根")
    }
}
