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

package org.cangnova.cangjie.ide.lineMarkers

import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyNavigationService
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyRelationKind
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyTarget
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.messages.CangJieBundle
import org.cangnova.cangjie.psi.CjClass
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjExtend
import org.cangnova.cangjie.psi.CjInterface
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjProperty
import org.cangnova.cangjie.psi.CjTypeStatement
import org.cangnova.cangjie.psi.psiUtil.parentOfType
import java.awt.event.MouseEvent
import javax.swing.Icon

/**
 * 仓颉继承与重写 Gutter 图标提供器，对位 Kotlin `KotlinLineMarkerProvider`。
 *
 * 四道性能防线：
 * 1. `getLineMarkerInfo` 恒返回 `null`，所有语义/索引查询放进 `collectSlowLineMarkers`；
 * 2. 严格锚定到叶节点（`nameIdentifier` 或 `extend` 关键字 token）；
 * 3. 零语义语法预剪枝（默认非 `open` 类与 `private` 成员不触发查询）；
 * 4. 向下图标只做首命中早停存在性检测，点击图标时再由 `PsiTargetNavigator` 后台全量收集。
 */
class CangJieInheritanceLineMarkerProvider : LineMarkerProviderDescriptor() {

    override fun getName(): String = "Cangjie overriding / implementing / subclassing markers"

    override fun getIcon(): Icon = AllIcons.Gutter.OverridingMethod

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    override fun collectSlowLineMarkers(
        elements: List<PsiElement>,
        result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        if (elements.isEmpty()) return
        val project = elements.first().project
        if (DumbService.isDumb(project)) return
        val navigationService = CangJieHierarchyNavigationService.getInstanceOrNull(project) ?: return
        val searchScope = GlobalSearchScope.allScope(project)

        for (element in elements) {
            ProgressManager.checkCanceled()
            val declaration = resolveAnchoredDeclaration(element) ?: continue
            when (declaration) {
                is CjNamedFunction,
                is CjProperty,
                    -> {
                    collectSuperMemberMarker(element, declaration, navigationService, result)
                    collectOverriddenMemberMarker(element, declaration, navigationService, searchScope, result)
                }

                is CjClass,
                is CjInterface,
                    -> {
                    collectSubclassedTypeMarker(element, declaration, navigationService, searchScope, result)
                }

                else -> Unit
            }
        }
    }

    /**
     * 仅对声明的叶节点锚点触发（`nameIdentifier`），避免在复合节点上重复计算并满足平台叶节点契约。
     */
    private fun resolveAnchoredDeclaration(leaf: PsiElement): CjDeclaration? {
        if (leaf.firstChild != null) return null
        val parent = leaf.parent as? CjDeclaration ?: return null
        val nameId = (parent as? PsiNameIdentifierOwner)?.nameIdentifier
        return if (nameId == leaf) parent else null
    }

    private fun collectSuperMemberMarker(
        anchor: PsiElement,
        member: CjDeclaration,
        navigationService: CangJieHierarchyNavigationService,
        result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        if (!mayOverrideSuperMemberSyntaxCheck(member)) return
        val superTargets = navigationService.findDirectSuperTargets(member)
        if (superTargets.isEmpty()) return

        val allAbstract = superTargets.all { it.relationKind == CangJieHierarchyRelationKind.IMPLEMENTS }
        val icon = if (allAbstract) AllIcons.Gutter.ImplementingMethod else AllIcons.Gutter.OverridingMethod
        val tooltip = buildSuperTooltip(member, superTargets, allAbstract)
        val pointer = SmartPointerManager.getInstance(member.project).createSmartPsiElementPointer(member)

        val navHandler = GutterIconNavigationHandler<PsiElement> { mouseEvent, _ ->
            val current = pointer.element ?: return@GutterIconNavigationHandler
            val project = current.project
            val title = CangJieBundle.message(
                "overridden.marker.overrides.choose.implementation.title",
                current.name.orEmpty(),
            )
            PsiTargetNavigator {
                CangJieHierarchyNavigationService.getInstanceOrNull(project)
                    ?.findDirectSuperTargets(current)
                    ?.map { it.declaration.navigationElement }
                    ?.distinct()
                    .orEmpty()
            }.navigate(mouseEvent, title, project)
        }

        result.add(
            LineMarkerInfo(
                anchor,
                anchor.textRange,
                icon,
                { tooltip },
                navHandler,
                GutterIconRenderer.Alignment.LEFT,
                { tooltip },
            ),
        )
    }

    private fun collectOverriddenMemberMarker(
        anchor: PsiElement,
        member: CjDeclaration,
        navigationService: CangJieHierarchyNavigationService,
        searchScope: GlobalSearchScope,
        result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        if (!mayBeOverriddenSyntaxCheck(member)) return
        // 存在性早停：只需知道是否至少有一个重写/实现者。
        if (!navigationService.hasOverridingMembers(member, searchScope)) return

        val isAbstract = isAbstractMemberSyntaxCheck(member)
        val icon = if (isAbstract) AllIcons.Gutter.ImplementedMethod else AllIcons.Gutter.OverridenMethod
        val tooltip = if (isAbstract) {
            CangJieBundle.message("overridden.marker.implementations.multiple")
        } else {
            CangJieBundle.message("overridden.marker.overrides.multiple")
        }
        val pointer = SmartPointerManager.getInstance(member.project).createSmartPsiElementPointer(member)

        val navHandler = GutterIconNavigationHandler<PsiElement> { mouseEvent: MouseEvent, _ ->
            val current = pointer.element ?: return@GutterIconNavigationHandler
            val project = current.project
            val title = CangJieBundle.message(
                "overridden.marker.implementations.choose.implementation.title",
                current.name.orEmpty(),
            )
            PsiTargetNavigator {
                val collected = LinkedHashSet<PsiElement>()
                CangJieHierarchyNavigationService.getInstanceOrNull(project)
                    ?.processOverridingMembers(current, GlobalSearchScope.allScope(project), deep = true) { target ->
                        collected.add(target.declaration.navigationElement)
                        true
                    }
                collected.toList()
            }.navigate(mouseEvent, title, project)
        }

        result.add(
            LineMarkerInfo(
                anchor,
                anchor.textRange,
                icon,
                { tooltip },
                navHandler,
                GutterIconRenderer.Alignment.RIGHT,
                { tooltip },
            ),
        )
    }

    private fun collectSubclassedTypeMarker(
        anchor: PsiElement,
        typeStatement: CjTypeStatement,
        navigationService: CangJieHierarchyNavigationService,
        searchScope: GlobalSearchScope,
        result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        if (!mayBeSubclassedSyntaxCheck(typeStatement)) return
        if (!navigationService.hasInheritors(typeStatement, searchScope)) return

        val isInterface = typeStatement is CjInterface
        val icon = if (isInterface) AllIcons.Gutter.ImplementedMethod else AllIcons.Gutter.OverridenMethod
        val tooltip = if (isInterface) {
            CangJieBundle.message("overridden.marker.implementations.multiple")
        } else {
            CangJieBundle.message("overridden.marker.overrides.multiple")
        }
        val pointer = SmartPointerManager.getInstance(typeStatement.project).createSmartPsiElementPointer(typeStatement)

        val navHandler = GutterIconNavigationHandler<PsiElement> { mouseEvent: MouseEvent, _ ->
            val current = pointer.element ?: return@GutterIconNavigationHandler
            val project = current.project
            val title = CangJieBundle.message(
                "overridden.marker.implementations.choose.implementation.title",
                current.name.orEmpty(),
            )
            PsiTargetNavigator {
                val collected = LinkedHashSet<PsiElement>()
                CangJieHierarchyNavigationService.getInstanceOrNull(project)
                    ?.processInheritors(current, GlobalSearchScope.allScope(project), deep = true) { target ->
                        collected.add(target.declaration.navigationElement)
                        true
                    }
                collected.toList()
            }.navigate(mouseEvent, title, project)
        }

        result.add(
            LineMarkerInfo(
                anchor,
                anchor.textRange,
                icon,
                { tooltip },
                navHandler,
                GutterIconRenderer.Alignment.RIGHT,
                { tooltip },
            ),
        )
    }

    private fun mayOverrideSuperMemberSyntaxCheck(member: CjDeclaration): Boolean {
        if (member.hasModifier(CjTokens.PRIVATE_KEYWORD)) return false
        val owner = member.parentOfType<CjTypeStatement>() ?: return false
        if (member.hasModifier(CjTokens.OVERRIDE_KEYWORD) || member.hasModifier(CjTokens.REDEF_KEYWORD)) {
            return true
        }
        // 仓颉实现接口允许省略 override，因此只要所属类型声明了超类型（含 extend <: I）就进入语义检查。
        return owner.superTypeListEntries.isNotEmpty()
    }

    private fun mayBeOverriddenSyntaxCheck(member: CjDeclaration): Boolean {
        if (member.hasModifier(CjTokens.PRIVATE_KEYWORD)) return false
        val owner = member.parentOfType<CjTypeStatement>() ?: return false
        if (owner is CjInterface) return true
        if (owner !is CjClass || !mayBeSubclassedSyntaxCheck(owner)) return false
        return member.hasModifier(CjTokens.OPEN_KEYWORD) ||
            member.hasModifier(CjTokens.ABSTRACT_KEYWORD) ||
            member.hasModifier(CjTokens.STATIC_KEYWORD)
    }

    private fun mayBeSubclassedSyntaxCheck(typeStatement: CjTypeStatement): Boolean = when (typeStatement) {
        is CjInterface -> true
        is CjClass -> typeStatement.hasModifier(CjTokens.OPEN_KEYWORD) ||
            typeStatement.hasModifier(CjTokens.ABSTRACT_KEYWORD) ||
            typeStatement.hasModifier(CjTokens.SEALED_KEYWORD)
        else -> false
    }

    private fun isAbstractMemberSyntaxCheck(member: CjDeclaration): Boolean {
        if (member.hasModifier(CjTokens.ABSTRACT_KEYWORD)) return true
        val owner = member.parentOfType<CjTypeStatement>()
        if (owner is CjInterface) {
            return when (member) {
                is CjNamedFunction -> !member.hasBody()
                is CjProperty -> member.getter == null && member.setter == null
                else -> false
            }
        }
        return false
    }

    private fun buildSuperTooltip(
        member: CjDeclaration,
        targets: List<CangJieHierarchyTarget>,
        allAbstract: Boolean,
    ): String {
        val prefix = when (member) {
            is CjProperty -> if (allAbstract) {
                CangJieBundle.message("tooltip.implements.property")
            } else {
                CangJieBundle.message("tooltip.overrides.property")
            }

            else -> if (allAbstract) {
                CangJieBundle.message("tooltip.implements.function")
            } else {
                CangJieBundle.message("tooltip.overrides.function")
            }
        }
        val ownerNames = targets.mapNotNull { target ->
            val container = PsiTreeUtil.getParentOfType(target.declaration, CjTypeStatement::class.java)
            when (container) {
                is CjExtend -> container.receiverTypeReceiver?.text ?: container.name
                else -> container?.name
            }
        }.distinct()
        return if (ownerNames.isEmpty()) prefix else "$prefix ${ownerNames.joinToString(", ")}"
    }
}
