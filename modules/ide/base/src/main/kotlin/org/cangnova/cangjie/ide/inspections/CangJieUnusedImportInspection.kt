package org.cangnova.cangjie.ide.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.IntentionWrapper
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.analysis.api.CaExperimentalApi
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.cfir.diagnostics.CaCfirDiagnostic
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixService
import org.cangnova.cangjie.highlighter.visitor.CangJieDiagnosticHighlightVisitor
import org.cangnova.cangjie.psi.CjFile

/**
 * 全文件未使用导入检查：在独立 inspection 阶段消费完整正文的扩展诊断。
 *
 * 常规高亮只检查导入自身错误；这里由平台在整文件修改后重新执行，保证视口外正文的使用
 * 参与判定，并沿用 Analysis API 的导入删除修复与诊断失效机制。
 */
class CangJieUnusedImportInspection : LocalInspectionTool() {
    override fun getShortName(): String = SHORT_NAME

    override fun runForWholeFile(): Boolean = true

    @OptIn(CaExperimentalApi::class)
    override fun checkFile(
        file: PsiFile,
        manager: InspectionManager,
        isOnTheFly: Boolean,
    ): Array<ProblemDescriptor>? {
        if (file !is CjFile || !CangJieDiagnosticHighlightVisitor.shouldHighlightDiagnostics(file)) return null
        return analyze(file) {
            val session = this
            val quickFixService = CangJieQuickFixService.getInstance()
            file.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_EXTENDED_CHECKERS)
                .filterIsInstance<CaCfirDiagnostic.UnusedImport>()
                .map { diagnostic ->
                    ProgressManager.checkCanceled()
                    val fixes = IntentionWrapper.wrapToQuickFixes(
                        with(quickFixService) { session.getQuickFixesFor(diagnostic) }, file,
                    ).toTypedArray()
                    manager.createProblemDescriptor(
                        diagnostic.psi,
                        diagnostic.defaultMessage,
                        isOnTheFly,
                        fixes,
                        ProblemHighlightType.LIKE_UNUSED_SYMBOL,
                    )
                }.toTypedArray()
        }
    }

    companion object {
        const val SHORT_NAME: String = "CangJieUnusedImport"
    }
}
