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
import com.redhat.devtools.lsp4ij.features.documentSymbol.DocumentSymbolData
import com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolStructureViewFactory
import org.cangnova.cangjie.psi.CjClassLikeDeclaration
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjDeclarationContainer
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedDeclaration
import com.intellij.psi.util.PsiTreeUtil

/**
 * 将 LL-CFIR 中的宏生成成员并入现有文档大纲，同时保留 LSP4IJ 提供的普通符号树。
 *
 * LSP4IJ 的模型把 PSI 文件根与服务器符号节点分开构造，因此这里显式装饰其根和 class 节点，
 * 让宏结构不依赖另一个 PSI 树模型是否会消费 StructureViewExtension。
 */
internal class CjMacroGeneratedStructureViewFactory : PsiStructureViewFactory {
    override fun getStructureViewBuilder(psiFile: PsiFile): StructureViewBuilder? {
        val cjFile = psiFile as? CjFile ?: return null
        val lspBuilder = LSPDocumentSymbolStructureViewFactory()
            .getStructureViewBuilder(psiFile) as? TreeBasedStructureViewBuilder

        return object : TreeBasedStructureViewBuilder() {
            override fun createStructureViewModel(editor: Editor?): StructureViewModel {
                val delegateRoot = lspBuilder
                    ?.createStructureViewModel(editor)
                    ?.root as? StructureViewTreeElement
                val root = delegateRoot ?: CjPsiStructureViewTreeElement(cjFile)
                val classDeclarationsByNameRange = PsiTreeUtil
                    .findChildrenOfType(cjFile, CjClassLikeDeclaration::class.java)
                    .mapNotNull { declaration ->
                        declaration.nameIdentifier?.textRange?.let { it to declaration }
                    }
                    .toMap()
                return CjMacroStructureViewModel(
                    cjFile,
                    editor,
                    CjMacroAwareStructureViewTreeElement(
                        root,
                        cjFile,
                        classDeclarationsByNameRange,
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
    private val classDeclarationsByNameRange: Map<com.intellij.openapi.util.TextRange, CjClassLikeDeclaration>,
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
                CjMacroAwareStructureViewTreeElement(child, file, classDeclarationsByNameRange, macroExtension)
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
        is DocumentSymbolData -> {
            val selectionRange = value.selectionTextRange
            val symbol = value.documentSymbol
            if (selectionRange == null || symbol.name == null) {
                null
            } else {
                classDeclarationsByNameRange[selectionRange]
                    ?.takeIf { declaration -> declaration.name == symbol.name }
            }
        }

        else -> null
    }
}

/** 语言服务器没有可用文档符号时，仍按仓颉 PSI 声明树提供大纲。 */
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
