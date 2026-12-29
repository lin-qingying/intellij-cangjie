package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.project.Project
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCompleteness

/** 文件所属模块的宏发布与高亮刷新状态；刷新完成不代表下一轮 daemon pass 已结束。 */
data class MacroSemanticAnalysisStatus(
    val snapshotPublished: Boolean,
    val refreshCompleted: Boolean,
    val refreshFailed: Boolean,
    val semanticCompleteness: CaDiagnosticCompleteness,
    val dependencyToken: Long?,
)

/** 宏语义快照及高亮刷新状态的公开只读接口，不向调用方泄露 LL-CFIR 会话或 Future。 */
interface MacroSemanticAnalysisStatusProvider {
    fun queryFileStatus(file: CjFile): MacroSemanticAnalysisStatus

    companion object {
        fun getInstance(project: Project): MacroSemanticAnalysisStatusProvider =
            MacroSemanticHighlightingRefreshService.getInstance(project)
    }
}
