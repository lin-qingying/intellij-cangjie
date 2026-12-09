package org.cangnova.cangjie.macro.analysis

import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.util.Iconable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjDeclarationContainer
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedDeclaration

/**
 * CFIR 模式下将 LL-CFIR 宏生成成员并入 IntelliJ PSI 文档大纲。
 * LSP 模式返回 null，让 IntelliJ 原生 LSP 的 documentSymbol 结构视图接管。
 */
internal class CjMacroGeneratedStructureViewFactory : PsiStructureViewFactory {
    override fun getStructureViewBuilder(psiFile: PsiFile): StructureViewBuilder? {
        val cjFile = psiFile as? CjFile ?: return null
        if (CangJieSemanticEngineService.getInstance(cjFile.project).engine == CangJieSemanticEngine.LSP) return null

        return object : TreeBasedStructureViewBuilder() {
            override fun createStructureViewModel(editor: Editor?): StructureViewModel {
                val root = CjPsiStructureViewTreeElement(cjFile)
                return CjMacroStructureViewModel(
                    cjFile,
                    editor,
                    CjMacroAwareStructureViewTreeElement(
                        root,
                        cjFile,
                        CjMacroGeneratedStructureViewExtension(),
                    ),
                )
            }
        }
    }
}

private class CjMacroStructureViewModel(
    file: PsiFile,
    editor: Editor?,
    root: StructureViewTreeElement,
) : StructureViewModelBase(file, editor, root), StructureViewModel.ElementInfoProvider {
    override fun getSuitableClasses(): Array<Class<*>> = arrayOf(PsiElement::class.java)

    override fun isAlwaysShowsPlus(element: StructureViewTreeElement): Boolean =
        element.children.isNotEmpty()

    override fun isAlwaysLeaf(element: StructureViewTreeElement): Boolean =
        element.children.isEmpty()
}

private class CjMacroAwareStructureViewTreeElement(
    private val delegate: StructureViewTreeElement,
    private val file: CjFile,
    private val macroExtension: CjMacroGeneratedStructureViewExtension,
) : StructureViewTreeElement {
    override fun getValue(): Any = delegate.value

    override fun getPresentation(): ItemPresentation = delegate.presentation

    override fun getChildren(): Array<TreeElement> {
        val sourceParent = sourceDeclarationFor(delegate.value)
        val modelChildren = delegate.children
        val sourceChildren = if (modelChildren.isEmpty()) {
            (sourceParent as? CjDeclarationContainer)
                ?.declarations
                ?.map(::CjPsiStructureViewTreeElement)
                .orEmpty()
        } else {
            emptyList()
        }
        val existingChildren = (modelChildren.asList().ifEmpty { sourceChildren }).map { child ->
            if (child is StructureViewTreeElement) {
                CjMacroAwareStructureViewTreeElement(child, file, macroExtension)
            } else {
                child
            }
        }
        val generatedChildren = sourceParent
            ?.let(macroExtension::getChildren)
            .orEmpty()
        return (existingChildren + generatedChildren).toTypedArray()
    }

    override fun canNavigate(): Boolean = delegate.canNavigate()

    override fun canNavigateToSource(): Boolean = delegate.canNavigateToSource()

    override fun navigate(requestFocus: Boolean) = delegate.navigate(requestFocus)

    private fun sourceDeclarationFor(value: Any): PsiElement? = when (value) {
        file -> file
        is CjDeclaration -> value
        else -> null
    }
}

/** 按仓颉 PSI 声明树构造 CFIR 模式的大纲。 */
private class CjPsiStructureViewTreeElement(
    private val element: PsiElement,
) : StructureViewTreeElement {
    override fun getValue(): Any = element

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String = when (element) {
            is PsiFile -> element.name
            is CjNamedDeclaration -> element.name ?: element.text.takeWhile { !it.isWhitespace() }
            else -> element.text.takeWhile { !it.isWhitespace() }
        }

        override fun getLocationString(): String? =
            (element.containingFile as? PsiFile)?.virtualFile?.presentableUrl

        override fun getIcon(open: Boolean) =
            (element as? Iconable)?.getIcon(Iconable.ICON_FLAG_READ_STATUS)
                ?: (element as? PsiFile)?.fileType?.icon
    }

    override fun getChildren(): Array<TreeElement> =
        ((element as? CjDeclarationContainer)?.declarations.orEmpty())
            .map { declaration -> CjPsiStructureViewTreeElement(declaration) }
            .toTypedArray()

    override fun canNavigate(): Boolean = element.isValid && element.containingFile?.virtualFile != null

    override fun canNavigateToSource(): Boolean = canNavigate()

    override fun navigate(requestFocus: Boolean) {
        if (!canNavigate()) return
        val virtualFile = element.containingFile?.virtualFile ?: return
        OpenFileDescriptor(element.project, virtualFile, element.textOffset).navigate(requestFocus)
    }
}
