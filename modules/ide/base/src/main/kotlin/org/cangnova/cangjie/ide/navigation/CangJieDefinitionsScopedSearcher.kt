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

package org.cangnova.cangjie.ide.navigation

import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.util.Processor
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyNavigationService
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjProperty
import org.cangnova.cangjie.psi.CjPropertyAccessor
import org.cangnova.cangjie.psi.CjTypeStatement

/**
 * 仓颉“转到实现 / 查找重写”（`Ctrl+Alt+B` / Go to Implementation(s)）搜索执行器。
 *
 * 接入平台 `definitionsScopedSearch` 扩展点：
 * - 对 `class` / `interface` 查找所有子类、实现类及 `extend T <: I`；
 * - 对函数 / 属性 / 访问器 查找所有重写、实现及 `redef` 成员；
 * - 复用 [CangJieHierarchyNavigationService] 的流式搜索，支持结果消费方提前终止。
 */
class CangJieDefinitionsScopedSearcher :
    QueryExecutorBase<PsiElement, DefinitionsScopedSearch.SearchParameters>(true) {

    override fun processQuery(
        queryParameters: DefinitionsScopedSearch.SearchParameters,
        consumer: Processor<in PsiElement>,
    ) {
        val element = queryParameters.element
        val project = element.project
        if (DumbService.isDumb(project)) return

        val declaration = resolveTargetDeclaration(element) ?: return
        val navigationService = CangJieHierarchyNavigationService.getInstanceOrNull(project) ?: return
        val scope = queryParameters.scope as? GlobalSearchScope ?: GlobalSearchScope.allScope(project)

        when (declaration) {
            is CjTypeStatement -> {
                navigationService.processInheritors(declaration, scope, deep = true) { target ->
                    consumer.process(target.declaration.navigationElement)
                }
            }

            is CjNamedFunction,
            is CjProperty,
            is CjPropertyAccessor,
                -> {
                navigationService.processOverridingMembers(declaration, scope, deep = true) { target ->
                    consumer.process(target.declaration.navigationElement)
                }
            }

            else -> Unit
        }
    }

    private fun resolveTargetDeclaration(element: PsiElement): CjDeclaration? {
        if (element is CjDeclaration) return element
        val parent = element.parent
        if (parent is CjDeclaration) return parent
        return element.reference?.resolve() as? CjDeclaration
    }
}
