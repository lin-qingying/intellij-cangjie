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
package org.cangnova.cangjie.ide.base.index

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.stubs.StubIndexKey
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.PsiNameIdentifierOwner
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexEntry
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexEntryKind
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexNameFilter
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexPersistence
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexQuery
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexQueryService
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjClassLikeDeclaration
import org.cangnova.cangjie.psi.CjElement
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 宿主符号索引的**读侧**（任务 6.6② 的 S3）：把平台 stub 索引里的顶层短名还原成 [CaSymbolIndexEntry]。
 *
 * 分工：本类**只出条目**（包名 + 短名 + 种类 + 所属类型），符号恢复与可见性判定全部由分析层
 * 完成（`CaCfirSymbolProvider.getDeclarationsByNamePrefix` 按 kind 调 `getTopLevelClassLikeSymbols` /
 * `getTopLevelCallableSymbols` / 枚举构造器查找）。因此这里不碰 `CaSession`、不持有 PSI。
 *
 * 与无平台实现（`CaStandaloneSymbolIndexQueryService`，`SESSION_ONLY`）的**语义等价**是硬要求：
 * 过滤一律复用契约自带的 [CaSymbolIndexNameFilter.matches]（≤3 字符前缀→`startsWith`，否则 `contains`），
 * 作用域一律交给平台索引的 `GlobalSearchScope` 参数，不在这里自造规则。
 *
 * **dumb 期间返回空集合**：索引不可读时这是「少给」，不是失败；**绝不允许**任何扫描兜底
 * （13.1 明令禁止全工作区声明遍历）。
 */
class CangJieSymbolIndexQueryService(
    private val project: Project,
) : CaSymbolIndexQueryService {
    private val queryCountAtomic = AtomicInteger(0)
    private val scannedKeyCountAtomic = AtomicInteger(0)
    private val queryNanosAtomic = AtomicLong(0L)

    /**
     * 已执行的查询次数。
     *
     * 观测用：13.2 的「索引查询次数与耗时预算」要靠它，测试也用它断言「一次补全只查一轮」。
     */
    val queryCount: Int
        get() = queryCountAtomic.get()

    /**
     * 累计实际读取的索引键数：一次查询在四个语义索引中各定位一个有限名称片段键。
     *
     * 查询不枚举项目或库的全部名称，因此数量不随项目文件数或 SDK 声明数增长。
     */
    val scannedKeyCount: Int
        get() = scannedKeyCountAtomic.get()

    /**
     * 累计查询耗时（纳秒）。
     *
     * 与无平台实现的 `queryNanos` 对称：13.2 的「索引查询耗时预算」两端都要有数。
     * 只记数值、不做 IO（与统计接缝同一条纪律）。
     */
    val queryNanos: Long
        get() = queryNanosAtomic.get()

    override fun createSymbolIndexQuery(analysisScope: GlobalSearchScope): CaSymbolIndexQuery =
        HostSymbolIndexQuery(analysisScope)

    /**
     * 一次查询：四个键 × 前缀过滤 × 作用域限定。
     */
    private inner class HostSymbolIndexQuery(
        private val analysisScope: GlobalSearchScope,
    ) : CaSymbolIndexQuery {
        override val indexPersistence: CaSymbolIndexPersistence = CaSymbolIndexPersistence.PERSISTENT

        override fun findDeclarations(filter: CaSymbolIndexNameFilter): Collection<CaSymbolIndexEntry> {
            val startedNanos = System.nanoTime()
            queryCountAtomic.incrementAndGet()
            // dumb 期间索引不可读：这是「少给」而不是失败——调用方拿到空集合后仍会走作用域路径。
            if (DumbService.isDumb(project)) return emptyList()

            val result = linkedSetOf<CaSymbolIndexEntry>()
            val discoveryKey = CangJieStubIndexKeys.discoveryQueryKey(filter)
            for ((key, kind) in INDEXED_KEYS) {
                ProgressManager.checkCanceled()
                // 每个语义索引只读一个精确名称片段键；不枚举全局名称，也不扫描文件。
                scannedKeyCountAtomic.incrementAndGet()
                for (target in StubIndex.getElements(key, discoveryKey, project, analysisScope, CjElement::class.java)) {
                    ProgressManager.checkCanceled()
                    val containingFile = target.containingCjFile
                    if (containingFile.sourceKind == org.cangnova.cangjie.CjSourceKind.MACRO_CALL ||
                        org.cangnova.cangjie.CjSourceKind.isMacroCallOutputFileName(containingFile.name)
                    ) continue
                    val candidate = (target as? PsiNameIdentifierOwner)?.name ?: continue
                    val name = Name.identifier(candidate)
                    if (!filter.matches(name)) continue
                    result += CaSymbolIndexEntry(
                        packageFqName = containingFile.packageFqName,
                        name = name,
                        kind = kind,
                        ownerClassId = target.ownerClassIdOrNull(kind),
                    )
                }
            }
            queryNanosAtomic.addAndGet(System.nanoTime() - startedNanos)
            return result
        }
    }

    /**
     * 枚举构造器的所属枚举 ClassId。
     *
     * 分析层对 `ENUM_CONSTRUCTOR` 条目**必须**用 `ownerClassId` 定位所属枚举再取其成员
     * （`CaCfirSymbolProvider.resolveDiscoveryEntry`：`ownerClassId ?: return emptyList()`），
     * 所以这一条不是可选信息——缺了它整类候选会被静默丢掉。
     * 其余 kind 是顶层声明，`ownerClassId` 保持 `null`。
     */
    private fun CjElement.ownerClassIdOrNull(kind: CaSymbolIndexEntryKind) =
        if (kind == CaSymbolIndexEntryKind.ENUM_CONSTRUCTOR) {
            PsiTreeUtil.getParentOfType(this, CjClassLikeDeclaration::class.java, false)?.getClassId()
        } else {
            null
        }

    private companion object {
        /**
         * 键 → 种类的映射。与 [CangJieStubIndexKeys] 一一对应，改一处必须改两处。
         */
        private val INDEXED_KEYS: List<Pair<StubIndexKey<String, CjElement>, CaSymbolIndexEntryKind>> = listOf(
            CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE to CaSymbolIndexEntryKind.CLASS_LIKE,
            CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS to CaSymbolIndexEntryKind.TYPE_ALIAS,
            CangJieStubIndexKeys.TOP_LEVEL_CALLABLE to CaSymbolIndexEntryKind.CALLABLE,
            CangJieStubIndexKeys.ENUM_CONSTRUCTOR to CaSymbolIndexEntryKind.ENUM_CONSTRUCTOR,
        )
    }
}
