@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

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

package org.cangnova.cangjie.ide.index

import com.intellij.psi.search.GlobalSearchScope
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexEntry
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexEntryKind
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexNameFilter
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexQueryService
import org.cangnova.cangjie.ide.base.index.CangJieSymbolIndexQueryService
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 宿主符号索引的端到端回归（任务 6.6② 的 S4）。
 *
 * 验的是「写侧 + 读侧 + 注册」整条链：夹具把一个**未打开**的文件放进项目，然后只按前缀查索引。
 *
 * **为什么在产品级夹具跑**：服务的注册在 `modules/ide/base` 的 `cangjie-decompiled.xml` 里，而那条描述符链由**产品描述符** include（`/org.cangnova.cangjie.ide.base.xml`）。在 `:modules:ide:base:test` 里没有这层装配，`CaSymbolIndexQueryService` 会解析不到（实测报 "Cannot find service"），所以这条端到端用例必须在根产品插件的测试 source set 中运行。
 * 三条边界各有用例钉死：
 * - **只收顶层**：嵌套类与局部函数不得出现（它们不该作为跨包候选被召回）；
 * - **extend 内声明不入**：extend 成员只在 extend 可见处成立；
 * - **枚举构造器带 ownerClassId**：分析层对这类条目必须靠它定位所属枚举，缺了会被静默丢掉。
 *
 * 过滤器口径（≤3 字符前缀→`startsWith`，否则 `contains`）由契约的 `CaSymbolIndexNameFilter` 负责，
 * 本类只断言读侧真的复用了它。
 */
class CangJieSymbolIndexQueryTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    /**
     * 顶层四类声明都能按前缀查到，且种类正确。
     */
    fun testTopLevelDeclarationsAreDiscoverableByPrefix() {
        addSourceFile()

        val entries = query("Alpha")
        assertKind(query("alpha"), "alphaHelper", CaSymbolIndexEntryKind.CALLABLE)
        assertKind(entries, "AlphaType", CaSymbolIndexEntryKind.CLASS_LIKE)
        assertKind(entries, "AlphaAlias", CaSymbolIndexEntryKind.TYPE_ALIAS)
        assertKind(entries, "AlphaCase", CaSymbolIndexEntryKind.ENUM_CONSTRUCTOR)
        // 过滤器按契约**区分大小写**：大写前缀不该命中小写开头的 alphaHelper。
        assertTrue(
            entries.none { it.name.asString() == "alphaHelper" },
            "前缀 Alpha 不得命中 alphaHelper（过滤器区分大小写），实际 $entries",
        )
        assertTrue(
            entries.all { it.packageFqName.asString() == "index.sample" },
            "条目必须带声明所属包名，实际 ${entries.map { it.packageFqName.asString() }}",
        )
    }

    /**
     * 嵌套与 extend 内声明**不得**进索引：它们是成员，不是可跨包召回的顶层名字。
     */
    fun testMembersAndExtensionsAreNotIndexed() {
        addSourceFile()

        val entries = query("nested") + query("extension")
        assertTrue(entries.isEmpty(), "嵌套/扩展声明不得进索引，实际 $entries")
    }

    /**
     * 枚举构造器条目必须带 `ownerClassId`——分析层靠它定位所属枚举，缺了整类候选会被丢掉。
     */
    fun testEnumConstructorEntriesCarryOwnerClassId() {
        addSourceFile()

        val entry = query("AlphaCase").firstOrNull { it.name.asString() == "AlphaCase" }
        assertTrue(entry != null, "枚举构造器必须进索引")
        assertTrue(
            entry!!.ownerClassId != null,
            "枚举构造器条目必须带 ownerClassId（否则分析层静默丢弃），实际 $entry",
        )
        assertEquals("AlphaEnum", entry.ownerClassId!!.relativeClassName.asString())
    }

    /**
     * 前缀分级：>3 字符走子串匹配（契约口径），因此中间片段也能命中。
     */
    fun testLongPrefixFallsBackToContains() {
        addSourceFile()

        assertFalse(query("Helper").isEmpty(), ">3 字符前缀应按子串口径命中 alphaHelper")
        assertTrue(query("xyz").isEmpty(), "不存在的名字不得命中")
    }

    /** 重复触发的短子串仍保持契约，不得被有限前缀索引错误裁掉。 */
    fun testRepeatedShortPrefixFindsInteriorNameSegment() {
        addSourceFile()
        val entries = CaSymbolIndexQueryService.getInstance(project)
            .createSymbolIndexQuery(GlobalSearchScope.projectScope(project))
            .findDeclarations(CaSymbolIndexNameFilter("pha", isRepeatedInvocation = true))
        assertTrue(entries.any { it.name.asString() == "AlphaType" })
        assertTrue(entries.any { it.name.asString() == "alphaHelper" })
        assertTrue(query("pha").isEmpty(), "首次短前缀查询仍只匹配名字开头")
    }

    /** 多绑定变量必须按真实叶子召回，局部值和成员字段不进入顶层发现。 */
    fun testTopLevelPatternLeavesHaveIndependentDiscoveryNames() {
        myFixture.addFileToProject(
            "src/index/Bindings.cj",
            """
            package index.bindings
            public let (discoveryFirst, discoverySecond): (Int64, Bool) = (42, true)
            func owner(): Unit { let discoveryLocal = 1 }
            class Holder { public let discoveryMember: Int64 = 2 }
            """.trimIndent(),
        )
        val entries = query("discovery")
        assertEquals(setOf("discoveryFirst", "discoverySecond"), entries.map { it.name.asString() }.toSet())
        assertTrue(entries.all { it.kind == CaSymbolIndexEntryKind.CALLABLE })
    }

    /**
     * 查询有观测：次数与扫描键数都记，扫描量只随键集合增长（不是全工作区扫描）。
     */
    fun testQueriesAreCounted() {
        addSourceFile()

        // 计数器在宿主实现上：这一步同时断言「项目服务解析到的就是本实现」（XML 注册生效）
        val resolved = CaSymbolIndexQueryService.getInstance(project)
        assertTrue(
            resolved is CangJieSymbolIndexQueryService,
            "项目服务必须解析到宿主实现，实际是 ${resolved.javaClass.name}",
        )
        val service = resolved as CangJieSymbolIndexQueryService
        val before = service.queryCount
        query("Alpha")
        assertEquals(before + 1, service.queryCount, "一次查询记一次")
        assertTrue(service.scannedKeyCount > 0, "扫描键数必须被记录")
    }

    /**
     * 造一个含四类顶层声明 + 嵌套 + extend 的文件（**不打开**它）。
     */
    private fun addSourceFile() {
        myFixture.addFileToProject(
            "src/index/Alpha.cj",
            """
            package index.sample

            func alphaHelper(): Int64 { return 0 }

            class AlphaType {
                class NestedType {}
            }

            type AlphaAlias = Int64

            enum AlphaEnum {
                | AlphaCase
            }

            extend AlphaType {
                func extensionMember(): Int64 { return 1 }
            }
            """.trimIndent(),
        )
    }


    /**
     * 作用域限定：查询只在给定 scope 内召回（scope 由调用方给，与无平台实现同一口径）。
     */
    fun testScopeLimitsResults() {
        addSourceFile()

        val emptyScope = com.intellij.psi.search.GlobalSearchScope.EMPTY_SCOPE
        val entries = CaSymbolIndexQueryService.getInstance(project)
            .createSymbolIndexQuery(emptyScope)
            .findDeclarations(CaSymbolIndexNameFilter("Alpha"))
        assertTrue(entries.isEmpty(), "空 scope 下不得召回任何条目，实际 $entries")
    }

    /**
     * 增量：**新加的文件**里的声明在随后的查询里立即可见（平台索引随文件增量更新）。
     */
    fun testNewlyAddedFileIsVisibleImmediately() {
        addSourceFile()
        assertTrue(query("betaHelper").isEmpty(), "新增前不应命中")

        myFixture.addFileToProject(
            "src/index/Beta.cj",
            "package index.sample" + NL + NL + "func betaHelper(): Int64 { return 0 }" + NL,
        )

        assertTrue(
            query("betaHelper").any { it.name.asString() == "betaHelper" },
            "新增文件里的顶层声明必须立刻可召回（增量更新）",
        )
    }

    /**
     * **禁止全工作区扫描**的机械判据：扫描量只跟**索引键集合**走，不跟项目文件数走。
     */
    fun testScanCountIsBoundedByIndexKeysNotFiles() {
        addSourceFile()
        repeat(PLAYGROUND_FILES) { index ->
            myFixture.addFileToProject(
                "src/playground/P$index.cj",
                "package playground.p$index" + NL + NL + "func playground$index(): Int64 { return $index }" + NL,
            )
        }

        val service = CaSymbolIndexQueryService.getInstance(project) as CangJieSymbolIndexQueryService
        val beforeScans = service.scannedKeyCount
        val beforeNanos = service.queryNanos
        val entries = query("Alpha")

        assertTrue(entries.isNotEmpty(), "前置条件：前缀 Alpha 本来就有命中")
        val scanned = service.scannedKeyCount - beforeScans
        // 上界按「键集合规模」给：Alpha 夹具 5 个名字 + 干扰文件 PLAYGROUND_FILES 个名字，
        // 再加余量。**它不含文件数**——按文件扫描会立刻顶破。
        val upperBound = 4 * (PLAYGROUND_FILES + 16)
        assertTrue(
            scanned <= upperBound,
            "扫描量必须由索引键集合决定（≤ $upperBound），实际 $scanned —— 超出即意味着按文件扫描",
        )
        assertTrue(service.queryNanos > beforeNanos, "查询耗时要被记录，供 13.2 的预算使用")
    }

    private fun query(prefix: String): List<CaSymbolIndexEntry> =
        CaSymbolIndexQueryService.getInstance(project)
            .createSymbolIndexQuery(GlobalSearchScope.projectScope(project))
            .findDeclarations(CaSymbolIndexNameFilter(prefix))
            .toList()

    private fun assertKind(
        entries: List<CaSymbolIndexEntry>,
        name: String,
        kind: CaSymbolIndexEntryKind,
    ) {
        assertTrue(
            entries.any { it.name.asString() == name && it.kind == kind },
            "必须能按前缀查到 $name（$kind），实际 ${entries.map { it.name.asString() to it.kind }}",
        )
    }

    companion object {
        /** 干扰文件数：扫描量上界与文件数无关，靠它们把这条钉住。 */
        private const val PLAYGROUND_FILES = 20

        /** 行尾。 */
        private const val NL = "\n"
    }
}
