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
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.isDirectSubClassOf
import org.cangnova.cangjie.analysis.api.components.isEquivalentTo
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDirectInheritorsProvider
import org.cangnova.cangjie.analysis.api.symbols.CaClassSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaExtendSymbol
import org.cangnova.cangjie.analysis.api.symbols.symbol
import org.cangnova.cangjie.psi.CjClass
import org.cangnova.cangjie.psi.CjExtend
import org.cangnova.cangjie.psi.CjInterface
import org.cangnova.cangjie.psi.CjPsiUtil
import org.cangnova.cangjie.psi.CjTypeAlias
import org.cangnova.cangjie.psi.CjTypeStatement
import org.cangnova.cangjie.psi.psiUtil.normalizeSuperTypeShortName

/**
 * IDE 宿主侧的直接继承/实现者提供器，对位 Kotlin `KotlinIdeDirectInheritorsProvider`。
 *
 * 两阶段漏斗：
 * 1. 通过持久 `TYPE_ALIAS_BY_EXPANSION` 索引递归展开所有指向目标类型的 `type` 别名短名；
 * 2. 通过持久 `SUPER_TYPE` 索引流式召回候选声明，并用 Analysis API 做 `isDirectSubClassOf` /
 *    `CaExtendSymbol.superTypes` 精确核验，命中即回调，支持 Gutter 图标存在性早停。
 */
class CaIdeDirectInheritorsProvider(
    private val project: Project,
) : CangJieDirectInheritorsProvider {

    override fun processDirectCangJieInheritors(
        baseDeclaration: CjTypeStatement,
        scope: GlobalSearchScope,
        includeLocalInheritors: Boolean,
        processor: (CjTypeStatement) -> Boolean,
    ): Boolean {
        if (DumbService.isDumb(project)) return true
        if (baseDeclaration !is CjClass && baseDeclaration !is CjInterface) {
            return true
        }
        val baseShortName = baseDeclaration.name?.let(::normalizeSuperTypeShortName) ?: return true

        val baseSymbolPointer = analyze(baseDeclaration) {
            (baseDeclaration.symbol as? CaClassSymbol)?.createPointer()
        } ?: return true

        val candidateNames = expandAliasNames(baseShortName, scope)
        val visitedCandidates = LinkedHashSet<CjTypeStatement>()
        val stubIndex = StubIndex.getInstance()

        for (name in candidateNames) {
            ProgressManager.checkCanceled()
            val keepGoing = stubIndex.processElements(
                CangJieStubIndexKeys.SUPER_TYPE,
                name,
                project,
                scope,
                CjTypeStatement::class.java,
            ) { candidate ->
                ProgressManager.checkCanceled()
                if (candidate == baseDeclaration || !visitedCandidates.add(candidate)) {
                    return@processElements true
                }
                if (!includeLocalInheritors && CjPsiUtil.isLocal(candidate)) {
                    return@processElements true
                }

                val isDirectInheritor = analyze(candidate) {
                    val baseSymbol = baseSymbolPointer.restoreSymbol(this) as? CaClassSymbol
                        ?: return@analyze false
                    when (candidate) {
                        is CjExtend -> {
                            val extendSymbol = candidate.symbol as? CaExtendSymbol ?: return@analyze false
                            extendSymbol.superTypes.any { superType ->
                                val superClass = superType.classLikeSymbol as? CaClassSymbol
                                superClass != null && superClass.isEquivalentTo(baseSymbol)
                            }
                        }

                        else -> {
                            val candidateSymbol = candidate.symbol as? CaClassSymbol ?: return@analyze false
                            candidateSymbol.isDirectSubClassOf(baseSymbol)
                        }
                    }
                }
                if (!isDirectInheritor) return@processElements true
                processor(candidate)
            }
            if (!keepGoing) return false
        }

        return true
    }

    private fun expandAliasNames(
        baseShortName: String,
        scope: GlobalSearchScope,
    ): Set<String> {
        val result = linkedSetOf(baseShortName)
        val queue = ArrayDeque<String>()
        queue.addLast(baseShortName)
        val stubIndex = StubIndex.getInstance()

        while (queue.isNotEmpty()) {
            ProgressManager.checkCanceled()
            val current = queue.removeFirst()
            stubIndex.processElements(
                CangJieStubIndexKeys.TYPE_ALIAS_BY_EXPANSION,
                current,
                project,
                scope,
                CjTypeAlias::class.java,
            ) { alias ->
                val aliasName = alias.name?.let(::normalizeSuperTypeShortName)
                if (aliasName != null && result.add(aliasName)) {
                    queue.addLast(aliasName)
                }
                true
            }
        }
        return result
    }
}
