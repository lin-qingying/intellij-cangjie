package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import java.util.concurrent.atomic.AtomicReference

/** 从公开平台 API 查询所选编辑器状态，禁止修改 Document、光标或窗口。 */
internal object UiTestEditorStateProbe {
    fun project(): Project = ProjectManager.getInstance().openProjects.filterNot(Project::isDisposed).single()
    fun <T> read(action: (Project, Editor) -> T): T {
        val result = AtomicReference<T>()
        ApplicationManager.getApplication().invokeAndWait {
            ReadAction.run<RuntimeException> {
                val project = project()
                val editor = checkNotNull(FileEditorManager.getInstance(project).selectedTextEditor)
                result.set(action(project, editor))
            }
        }
        return result.get()
    }
    fun state(): Array<String>? {
        val result = AtomicReference<Array<String>?>()
        ApplicationManager.getApplication().invokeAndWait {
            ReadAction.run<RuntimeException> {
                val editor = FileEditorManager.getInstance(project()).selectedTextEditor ?: return@run
                val file = checkNotNull(FileDocumentManager.getInstance().getFile(editor.document))
                result.set(arrayOf(file.path, editor.caretModel.offset.toString(), editor.selectionModel.selectionStart.toString(),
                    editor.selectionModel.selectionEnd.toString(), editor.document.textLength.toString()))
            }
        }
        return result.get()
    }
    fun isCodeAnalysisRunning(): Boolean = read { project, _ -> DaemonCodeAnalyzer.getInstance(project).isRunning }
    fun macroState(): Array<String> {
        val (project, editor) = read { project, editor -> project to editor }
        return MacroAnalysisProbe.semanticAnalysisState(project, editor)
    }
}
