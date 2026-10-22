package org.cangnova.cangjie.ide.base.analysis.builtins

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.FileContentUtilCore
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider

/**
 * 刷新当前项目 builtins `.cjo` 的 PSI 与 editor document。
 *
 * 标准库 toolchain 从“不可用/不可反编译”切到“可用”时，
 * binary decompiler 可能已经把旧的失败占位文本缓存进 document。
 * 这里只走真实项目刷新链统一重建：
 * 1. 让 `.cjo` 文件重新走 filetype decompiler / view provider；
 * 2. 若 document 已存在，再强制从当前 file 文本重载，避免继续保留旧占位文本。
 */
object BuiltinsDecompiledDocumentRefresher {
    fun refresh(project: Project) {
        if (project.isDisposed) return

        val builtinsFiles = BuiltinsVirtualFileProvider.getInstance().getBuiltinVirtualFiles(project)
        if (builtinsFiles.isEmpty()) return

        PsiManager.getInstance(project).dropPsiCaches()
        FileContentUtilCore.reparseFiles(builtinsFiles)

        val fileDocumentManager = FileDocumentManager.getInstance()
        builtinsFiles.forEach { virtualFile ->
            reloadCachedDocument(project, virtualFile, fileDocumentManager)
        }
    }

    /**
     * 把 [refresh] 排到当前事件处理之后、且没有模态对话框时执行。
     *
     * SDK 变更消息由设置对话框的 Apply 同步派发，而 Apply 自身运行在 write-intent read 中；
     * 此时 [PsiManager.dropPsiCaches] 只能“升级”成写锁，会一直等待后台正在执行的长读动作
     * （例如宏语义快照的整模块 raw CFIR 构建），导致 EDT 冻结。
     * 延后到对话框关闭后再刷新，避免与 Apply 的锁升级路径叠加。
     */
    fun scheduleRefresh(project: Project) {
        if (project.isDisposed) return

        ApplicationManager.getApplication().invokeLater(
            {
                if (!project.isDisposed) {
                    refresh(project)
                }
            },
            ModalityState.nonModal(),
        )
    }

    private fun reloadCachedDocument(
        project: Project,
        virtualFile: VirtualFile,
        fileDocumentManager: FileDocumentManager,
    ) {
        val document = fileDocumentManager.getCachedDocument(virtualFile) ?: return
        fileDocumentManager.reloadFromDisk(document, project)
    }
}
