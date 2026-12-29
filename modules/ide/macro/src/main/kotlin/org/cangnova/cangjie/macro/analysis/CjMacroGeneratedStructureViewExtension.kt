@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
)

package org.cangnova.cangjie.macro.analysis

import com.intellij.ide.structureView.StructureViewExtension
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.cfir.declarations.CfirClassDeclaration
import org.cangnova.cangjie.cfir.declarations.CfirDeclaration
import org.cangnova.cangjie.cfir.declarations.CfirExtend
import org.cangnova.cangjie.cfir.psi
import org.cangnova.cangjie.psi.CjClassLikeDeclaration
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjExtend
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.source.psiOrNull

/**
 * 在现有 CangJie Structure View 上叠加最终 LL-CFIR 中的宏生成声明。
 *
 * 生成声明保持自己的 CFIR PSI 供结构层级展示；树节点导航目标取自同一快照 registry 中的宏调用 source。
 */
internal class CjMacroGeneratedStructureViewExtension : StructureViewExtension {
    override fun getType(): Class<out PsiElement> = CjElement::class.java

    override fun getChildren(parent: PsiElement): Array<StructureViewTreeElement>? {
        val file = when (parent) {
            is CjFile -> parent
            else -> parent.containingFile as? CjFile ?: return null
        }
        val snapshot = macroSnapshot(file) ?: return null
        val declarations = when (parent) {
            is CjFile -> snapshot.fileForSource(file)?.declarations.orEmpty()
            is CjExtend -> snapshot.declarationsForSource(parent).flatMap { it.structureViewDeclarations() }
            is CjClassLikeDeclaration -> snapshot.classifiersForSource(parent).flatMap { it.structureViewDeclarations() }

            else -> return null
        }

        val generated = declarations.mapNotNull { declaration ->
            declaration.toGeneratedTreeElement(snapshot.registry)
        }
        return generated.takeIf { it.isNotEmpty() }?.toTypedArray()
    }

    override fun getCurrentEditorElement(editor: Editor, parent: PsiElement): Any? = null

    private fun macroSnapshot(file: CjFile) =
        (org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
            .getModule(file.project, file, useSiteModule = null) as? CaSourceModule)
            ?.let { module ->
                (LLCfirSessionCache.getInstance(file.project).getSession(module) as? LLCfirResolvableModuleSession)
                    ?.macroSemanticSnapshot
            }

    private fun CfirDeclaration.toGeneratedTreeElement(
        registry: org.cangnova.cangjie.cfir.resolve.providers.macro.MacroExpansionRegistry,
    ): StructureViewTreeElement? {
        val source = source ?: return null
        val origin = registry.originSourceForGeneratedSource(source)?.psiOrNull?.navigationElement ?: return null
        val generatedPsi = psi ?: return null
        if (!generatedPsi.isValid || !origin.isValid) return null
        return CjMacroGeneratedStructureTreeElement(this, generatedPsi, origin, registry)
    }
}

/**
 * 按 CFIR 声明的真实容器能力读取大纲子节点。
 * class/interface/struct/enum 与 extend 拥有子声明，typealias 等声明是叶子节点。
 */
private fun CfirDeclaration.structureViewDeclarations(): List<CfirDeclaration> = when (this) {
    is CfirClassDeclaration -> declarations
    is CfirExtend -> declarations
    else -> emptyList()
}

/** 展示宏生成声明的结构树项；点击时跳回生成来源的宏调用。 */
private class CjMacroGeneratedStructureTreeElement(
    private val declaration: CfirDeclaration,
    private val generatedPsi: PsiElement,
    private val navigationElement: PsiElement,
    private val registry: org.cangnova.cangjie.cfir.resolve.providers.macro.MacroExpansionRegistry,
) : StructureViewTreeElement {
    override fun getValue(): Any = generatedPsi

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String =
            (generatedPsi as? com.intellij.psi.PsiNamedElement)?.name
                ?: generatedPsi.text.takeWhile { !it.isWhitespace() }

        override fun getLocationString(): String = "由宏生成"

        override fun getIcon(open: Boolean) = (generatedPsi as? com.intellij.openapi.util.Iconable)
            ?.getIcon(com.intellij.openapi.util.Iconable.ICON_FLAG_READ_STATUS)
    }

    override fun getChildren(): Array<TreeElement> =
        declaration.structureViewDeclarations()
            .mapNotNull { child -> child.toGeneratedTreeElement(registry) }
            .toTypedArray()

    override fun canNavigate(): Boolean =
        navigationElement.isValid && navigationElement.containingFile?.virtualFile != null

    override fun canNavigateToSource(): Boolean = canNavigate()

    override fun navigate(requestFocus: Boolean) {
        if (!canNavigate()) return
        val file = navigationElement.containingFile?.virtualFile ?: return
        OpenFileDescriptor(navigationElement.project, file, navigationElement.textOffset).navigate(requestFocus)
    }

    private fun CfirDeclaration.toGeneratedTreeElement(
        currentRegistry: org.cangnova.cangjie.cfir.resolve.providers.macro.MacroExpansionRegistry,
    ): StructureViewTreeElement? {
        val source = source ?: return null
        val origin = currentRegistry.originSourceForGeneratedSource(source)?.psiOrNull?.navigationElement ?: return null
        val childPsi = psi ?: return null
        if (!childPsi.isValid || !origin.isValid) return null
        return CjMacroGeneratedStructureTreeElement(this, childPsi, origin, currentRegistry)
    }
}
