package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Path

/** 通过真实 IDEA 的文件编辑器打开 UI 测试指定的工程文件。 */
class OpenProjectFileHook : UiTestHook {
    override val id: String = "open-project-file"

    override fun invoke(payload: String): String {
        val requestedPath = Path.of(payload).toAbsolutePath().normalize()
        var openedPath: String? = null
        ApplicationManager.getApplication().invokeAndWait {
            val project = ProjectManager.getInstance().openProjects.singleOrNull { !it.isDisposed }
                ?: error("Expected exactly one open project to open $requestedPath")
            val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(requestedPath.toString())
                ?: error("IDE virtual file system cannot find $requestedPath")
            FileEditorManager.getInstance(project).openFile(file, true)
            openedPath = file.path
        }
        return checkNotNull(openedPath)
    }
}
