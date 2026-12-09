package org.cangnova.cangjie.test.ui.hooks

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import org.cangnova.cangjie.macro.analysis.MacroSemanticAnalysisStatusProvider
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.psi.CjFile
import java.util.concurrent.atomic.AtomicReference

/** 宏语义快照与请求历史的公开只读探针，不直接依赖编译器 LL-CFIR 内部会话实现。 */
internal object MacroAnalysisProbe {
    fun requestHistory(project: Project): Array<String> {
        val result = AtomicReference<Array<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val diagnostics = MacroExpansionService.getInstance(project).getDiagnostics()
            result.set(
                arrayOf(
                    "processId=${ProcessHandle.current().pid()}",
                    "capturedAt=${diagnostics.capturedAt}",
                    "engines=${diagnostics.engines}",
                    "cache=${diagnostics.cacheStats}",
                    "requestCount=${diagnostics.recentRequests.size}",
                ) + diagnostics.recentRequests.map { it.toString() },
            )
        }
        return checkNotNull(result.get())
    }

    fun semanticAnalysisState(project: Project, editor: Editor): Array<String> {
        val fileRef = AtomicReference<CjFile>()
        ApplicationManager.getApplication().invokeAndWait {
            val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) as? CjFile
                ?: error("The selected editor is not a CangJie source file")
            fileRef.set(file)
        }
        val status = MacroSemanticAnalysisStatusProvider.getInstance(project)
            .queryFileStatus(checkNotNull(fileRef.get()))
        val analysisRunning = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            analysisRunning.set(DaemonCodeAnalyzer.getInstance(project).isRunning)
        }
        return arrayOf(
            status.snapshotPublished.toString(),
            status.refreshCompleted.toString(),
            status.refreshFailed.toString(),
            checkNotNull(analysisRunning.get()).toString(),
        )
    }
}
