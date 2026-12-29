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
import com.intellij.ide.plugins.PluginMainDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.bufferedReader
import kotlin.io.path.isDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertIs

/**
 * 产品兼容性需要真实插件描述符，本测试属于 product/idea-plugin 的现有测试 source set。
 * IDE base 模块的 testSupport 宿主不加载产品插件，不能承担这一制品验收。
 *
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
            root.resolve("gradle.properties").bufferedReader(Charsets.UTF_8).use { load(it) }
        }
        val platformVersion = requireNotNull(System.getProperty("cangjie.intellij.platform")) {
            "测试任务必须传入所选择的平台，不能读取 gradle.properties 默认值代替当前构建"
        }
        // net.saliman.properties 由 platformVersion 选择正式平台 profile，产品 convention 消费该声明。
        assertEquals("platformVersion", properties.getProperty("propertiesPluginEnvironmentNameProperty"))
        val platformProperties = Properties().apply {
            root.resolve("gradle-$platformVersion.properties").bufferedReader(Charsets.UTF_8).use { load(it) }
        }
        val sinceBuild = requireNotNull(platformProperties.getProperty("sinceBuild")) {
            "平台 profile 必须声明 sinceBuild"
        }
        val untilBuild = requireNotNull(platformProperties.getProperty("untilBuild")) {
            "平台 profile 必须声明 untilBuild"
        }
        val descriptor = assertIs<PluginMainDescriptor>(
            requireNotNull(PluginManagerCore.getPlugin(PluginId.getId("org.cangnova.cangjie"))) {
                "产品测试必须加载 org.cangnova.cangjie 的真实描述符；不能用模块测试宿主替代"
            },
        )
        assertEquals(
            expected = sinceBuild,
            actual = descriptor.sinceBuild,
            message = "实际加载制品必须使用正式 profile 的兼容基线",
        )
        assertEquals(
            expected = untilBuild,
            actual = descriptor.untilBuild,
            message = "实际加载制品不得扩大已声明、已测平台区间",
        )

        // JUnit3 的 `assertEquals` 是 (message, expected, actual)：位置参数会把消息当成期望值，
        // 因此这里一律用命名参数走 kotlin.test 的重载（同仓其它测试也有同样的注记）。
        assertEquals(
            expected = sinceBuild.substringBefore('.'),
            actual = platformVersion,
            message = "构建目标平台必须就是声明的兼容基线：改了声明就必须同时改构建目标",
        )
        assertTrue(
            root.resolve("platform").resolve(platformVersion).isDirectory(),
            "每个声明兼容的平台都必须有 platform/<版本>/ 差异目录（平台 API 差异只放那里）",
        )
        assertTrue(
            untilBuild == "$platformVersion.*",
            "兼容上限必须落在已测基线之内（当前 sinceBuild=$sinceBuild, untilBuild=$untilBuild）：" +
                "未测平台不得声明兼容",
        )

        val runningBaseline = ApplicationInfo.getInstance().build.baselineVersion
        assertEquals(
            expected = platformVersion.toInt(),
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
