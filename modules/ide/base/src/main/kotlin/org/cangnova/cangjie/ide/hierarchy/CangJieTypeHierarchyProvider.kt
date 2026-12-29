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

package org.cangnova.cangjie.ide.hierarchy

import com.intellij.ide.hierarchy.HierarchyBrowser
import com.intellij.ide.hierarchy.HierarchyNodeDescriptor
import com.intellij.ide.hierarchy.HierarchyProvider
import com.intellij.ide.hierarchy.HierarchyTreeStructure
import com.intellij.ide.hierarchy.TypeHierarchyBrowserBase
import com.intellij.ide.util.treeView.NodeDescriptor
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ui.util.CompositeAppearance
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.ui.SimpleTextAttributes
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyNavigationService
import org.cangnova.cangjie.psi.CjExtend
import org.cangnova.cangjie.psi.CjTypeStatement
import javax.swing.JPanel
import javax.swing.JTree

/**
 * 仓颉类型层级视图提供器（`Ctrl+H` / Type Hierarchy），复用 [CangJieHierarchyNavigationService]。
 */
class CangJieTypeHierarchyProvider : HierarchyProvider {

    override fun getTarget(dataContext: DataContext): PsiElement? {
        val element = CommonDataKeys.PSI_ELEMENT.getData(dataContext)
        if (element is CjTypeStatement) return element
        if (element?.parent is CjTypeStatement) return element.parent

        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return null
        val file = CommonDataKeys.PSI_FILE.getData(dataContext) ?: return null
        val offset = editor.caretModel.offset
        val leaf = file.findElementAt(offset)
            ?: (if (offset > 0) file.findElementAt(offset - 1) else null)
            ?: return null

        val resolved = leaf.parent?.reference?.resolve()
        if (resolved is CjTypeStatement) return resolved
        return PsiTreeUtil.getParentOfType(leaf, CjTypeStatement::class.java)
    }

    override fun createHierarchyBrowser(target: PsiElement): HierarchyBrowser =
        CangJieTypeHierarchyBrowser(target.project, target)

    override fun browserActivated(hierarchyBrowser: HierarchyBrowser) {
        (hierarchyBrowser as? CangJieTypeHierarchyBrowser)
            ?.changeView(TypeHierarchyBrowserBase.getTypeHierarchyType())
    }
}

/**
 * 仓颉类型层级浏览器，支持 Type / Supertypes / Subtypes 三种标准视图。
 */
internal class CangJieTypeHierarchyBrowser(
    project: Project,
    target: PsiElement,
) : TypeHierarchyBrowserBase(project, target) {

    override fun isInterface(psiElement: PsiElement): Boolean =
        psiElement is org.cangnova.cangjie.psi.CjInterface

    override fun canBeDeleted(psiElement: PsiElement?): Boolean = false

    override fun getQualifiedName(psiElement: PsiElement?): String =
        (psiElement as? CjTypeStatement)?.fqName?.asString()
            ?: (psiElement as? CjTypeStatement)?.name.orEmpty()

    override fun isApplicableElement(element: PsiElement): Boolean = element is CjTypeStatement

    override fun createTrees(trees: MutableMap<in String, in JTree>) {
        createTreeAndSetupCommonActions(trees, IdeActions.GROUP_TYPE_HIERARCHY_POPUP)
    }

    override fun createLegendPanel(): JPanel? = null

    override fun getComparator(): Comparator<NodeDescriptor<*>> =
        Comparator.comparing { descriptor -> descriptor.toString() }

    override fun createHierarchyTreeStructure(
        type: String,
        psiElement: PsiElement,
    ): HierarchyTreeStructure? {
        val target = psiElement as? CjTypeStatement ?: return null
        return when (type) {
            getSupertypesHierarchyType() -> CangJieSupertypesHierarchyTreeStructure(myProject, target)
            getSubtypesHierarchyType() -> CangJieSubtypesHierarchyTreeStructure(myProject, target)
            getTypeHierarchyType() -> CangJieTypeHierarchyTreeStructure(myProject, target)
            else -> null
        }
    }

    override fun getElementFromDescriptor(descriptor: HierarchyNodeDescriptor): PsiElement? =
        descriptor.psiElement
}

internal class CangJieTypeHierarchyNodeDescriptor(
    project: Project,
    parentDescriptor: NodeDescriptor<*>?,
    element: CjTypeStatement,
    isBase: Boolean,
) : HierarchyNodeDescriptor(project, parentDescriptor, element, isBase) {

    override fun update(): Boolean {
        val changed = super.update()
        val element = psiElement as? CjTypeStatement ?: return invalidElement()
        val oldText = myHighlightedText
        myHighlightedText = CompositeAppearance()

        val displayName = when (element) {
            is CjExtend -> "extend ${element.receiverTypeReceiver?.text ?: element.name.orEmpty()}"
            else -> element.name ?: "<anonymous>"
        }
        val textAttributes = if (myIsBase) {
            SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES.toTextAttributes()
        } else {
            SimpleTextAttributes.REGULAR_ATTRIBUTES.toTextAttributes()
        }
        myHighlightedText.ending.addText(displayName, textAttributes)
        val packageName = element.containingCjFile.packageFqName.asString()
        if (packageName.isNotEmpty()) {
            myHighlightedText.ending.addText(" ($packageName)", getPackageNameAttributes())
        }
        myName = myHighlightedText.text
        return changed || myHighlightedText != oldText
    }
}

internal class CangJieSupertypesHierarchyTreeStructure(
    project: Project,
    target: CjTypeStatement,
) : HierarchyTreeStructure(
    project,
    CangJieTypeHierarchyNodeDescriptor(project, null, target, true),
) {
    override fun buildChildren(descriptor: HierarchyNodeDescriptor): Array<Any> {
        val typeStatement = descriptor.psiElement as? CjTypeStatement ?: return emptyArray()
        val service = CangJieHierarchyNavigationService.getInstanceOrNull(myProject) ?: return emptyArray()
        return service.findDirectSuperTargets(typeStatement)
            .mapNotNull { it.declaration as? CjTypeStatement }
            .map { CangJieTypeHierarchyNodeDescriptor(myProject, descriptor, it, false) }
            .toTypedArray()
    }
}

internal class CangJieSubtypesHierarchyTreeStructure(
    project: Project,
    target: CjTypeStatement,
) : HierarchyTreeStructure(
    project,
    CangJieTypeHierarchyNodeDescriptor(project, null, target, true),
) {
    override fun buildChildren(descriptor: HierarchyNodeDescriptor): Array<Any> {
        val typeStatement = descriptor.psiElement as? CjTypeStatement ?: return emptyArray()
        val service = CangJieHierarchyNavigationService.getInstanceOrNull(myProject) ?: return emptyArray()
        val children = mutableListOf<CangJieTypeHierarchyNodeDescriptor>()
        service.processInheritors(typeStatement, GlobalSearchScope.allScope(myProject), deep = false) { target ->
            val child = target.declaration as? CjTypeStatement
            if (child != null) {
                children.add(CangJieTypeHierarchyNodeDescriptor(myProject, descriptor, child, false))
            }
            true
        }
        return children.toTypedArray()
    }
}

internal class CangJieTypeHierarchyTreeStructure private constructor(
    project: Project,
    private val target: CjTypeStatement,
    private val superChainNodes: List<CangJieTypeHierarchyNodeDescriptor>,
) : HierarchyTreeStructure(
    project,
    superChainNodes.first(),
) {
    constructor(project: Project, target: CjTypeStatement) : this(
        project = project,
        target = target,
        superChainNodes = buildSuperChain(project, target),
    )

    init {
        setBaseElement(superChainNodes.last())
    }

    override fun buildChildren(descriptor: HierarchyNodeDescriptor): Array<Any> {
        val chainIndex = superChainNodes.indexOf(descriptor)
        if (chainIndex in 0 until superChainNodes.lastIndex) {
            return arrayOf(superChainNodes[chainIndex + 1])
        }
        val current = descriptor.psiElement as? CjTypeStatement ?: return emptyArray()
        val service = CangJieHierarchyNavigationService.getInstanceOrNull(myProject) ?: return emptyArray()
        val children = mutableListOf<CangJieTypeHierarchyNodeDescriptor>()
        service.processInheritors(current, GlobalSearchScope.allScope(myProject), deep = false) { inheritor ->
            val child = inheritor.declaration as? CjTypeStatement
            if (child != null) {
                children.add(CangJieTypeHierarchyNodeDescriptor(myProject, descriptor, child, child == target))
            }
            true
        }
        return children.toTypedArray()
    }

    private companion object {
        fun buildSuperChain(project: Project, target: CjTypeStatement): List<CangJieTypeHierarchyNodeDescriptor> {
            val service = CangJieHierarchyNavigationService.getInstanceOrNull(project)
            val chain = mutableListOf(target)
            val visited = linkedSetOf(target)
            var current = target
            while (service != null) {
                val nextSuper = service.findDirectSuperTargets(current)
                    .mapNotNull { it.declaration as? CjTypeStatement }
                    .firstOrNull { visited.add(it) }
                    ?: break
                chain.add(nextSuper)
                current = nextSuper
            }
            chain.reverse()
            val descriptors = mutableListOf<CangJieTypeHierarchyNodeDescriptor>()
            var parent: CangJieTypeHierarchyNodeDescriptor? = null
            for (node in chain) {
                val descriptor = CangJieTypeHierarchyNodeDescriptor(project, parent, node, node == target)
                descriptors.add(descriptor)
                parent = descriptor
            }
            return descriptors
        }
    }
}
