package org.cangnova.cangjie.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.psi.CjFile

/** 对齐 Kotlin 现行解析前 HighlightVisitor：平台负责遍历，扩展只处理当前元素。 */
internal class CangJieBeforeResolveHighlightingVisitor : HighlightVisitor, DumbAware {
    private var visitors: List<PsiElementVisitor>? = null

    override fun suitableForFile(file: PsiFile): Boolean =
        file is CjFile &&
            CangJieSemanticEngineService.getInstance(file.project).engine == CangJieSemanticEngine.CFIR &&
            HighlightingLevelManager.getInstance(file.project).shouldHighlight(file)

    override fun visit(element: PsiElement) {
        visitors?.forEach(element::accept)
    }

    override fun analyze(file: PsiFile, updateWholeFile: Boolean, holder: HighlightInfoHolder, action: Runnable): Boolean {
        try {
            visitors = BeforeResolveHighlightingExtension.EP_NAME.extensionList.map { it.createVisitor(holder) }
            action.run()
        } finally {
            visitors = null
        }
        return true
    }

    override fun clone(): HighlightVisitor = CangJieBeforeResolveHighlightingVisitor()
}
