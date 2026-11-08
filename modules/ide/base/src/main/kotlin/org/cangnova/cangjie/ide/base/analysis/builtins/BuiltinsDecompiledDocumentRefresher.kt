package org.cangnova.cangjie.ide.base.analysis.builtins

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.FileContentUtilCore
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider
import java.util.concurrent.CancellationException

/**
 * 刷新当前项目 builtins `.cjo` 的 PSI 与 editor document。
 *
 * 标准库 toolchain 从“不可用/不可反编译”切到“可用”时，
 * binary decompiler 可能已经把旧的失败占位文本缓存进 document。
 * 这里只走真实项目刷新链统一重建：
 * 1. 让 `.cjo` 文件重新走 filetype decompiler / view provider；
 * 2. 若 document 已存在，再强制从当前 file 文本重载，避免继续保留旧占位文本。
 *
 * ## 为什么必须分“后台枚举 + EDT 应用”两段
 *
 * 三步工作的线程约束并不相同：
 *
 * - `getBuiltinVirtualFiles(project)` 要递归遍历整棵 SDK 标准库目录
 *   （`VfsUtilCore.iterateChildrenRecursively` → `PersistentFSImpl.listAll` → `FSRecordsImpl.update`），
 *   平台在 `FSRecordsImpl.update` 入口就断言“EDT 上禁止慢操作”。
 * - `PsiManager.dropPsiCaches` 要求 EDT 或写动作。
 * - `FileDocumentManager.reloadFromDisk` 内部是 `ThreadingAssertions.assertEventDispatchThread`。
 *
 * 所以枚举放在后台线程池，只有“应用”落在 EDT。**不要**用
 * `SlowOperations.allowSlowOperations` 把 EDT 上的遍历包起来：写意图读动作
 * （`runWriteIntentReadAction`）不会设置 `myWriteAcquired`，`isWriteAccessAllowed()` 仍为 false，
 * 断言只会在开发模式下被迫关掉，卡 EDT 的事实不变。
 */
object BuiltinsDecompiledDocumentRefresher {
    private val LOG = logger<BuiltinsDecompiledDocumentRefresher>()

    /**
     * 刷新 builtins 的 PSI 与 document。
     *
     * 兼容入口：与 [scheduleRefresh] 等价，**异步**完成（后台枚举 + EDT 应用）。
     * 调用方可以在任意线程调用，包括 EDT 与写动作内部，都不会触发慢操作断言。
     */
    fun refresh(project: Project) {
        scheduleRefresh(project)
    }

    /**
     * 把刷新排到后台枚举 + 当前事件处理之后、且没有模态对话框时应用。
     *
     * SDK 变更消息由设置对话框的 Apply 同步派发，而 Apply 自身运行在 write-intent read 中；
     * 此时 [PsiManager.dropPsiCaches] 只能“升级”成写锁，会一直等待后台正在执行的长读动作
     * （例如宏语义快照的整模块 raw CFIR 构建），导致 EDT 冻结。延后到对话框关闭后再刷新，
     * 避免与 Apply 的锁升级路径叠加。
     *
     * 枚举本身是 VFS 慢操作，必须先下后台；[ModalityState.nonModal] 只作用于最后的 EDT 应用段。
     */
    fun scheduleRefresh(project: Project) {
        if (project.isDisposed) return

        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val builtinsFiles = enumerateBuiltinsFiles(project) ?: return@executeOnPooledThread
            if (builtinsFiles.isEmpty()) return@executeOnPooledThread

            application.invokeLater(
                {
                    if (!project.isDisposed) {
                        applyRefresh(project, builtinsFiles)
                    }
                },
                ModalityState.nonModal(),
            )
        }
    }

    /**
     * 在后台线程枚举 builtins `.cjo`；失败与取消都收敛为 null，不向线程池抛出。
     *
     * 枚举期间 SDK 可能被换掉，因此这里只负责取集合，有效性在 [applyRefresh] 落到 EDT 时再过滤。
     */
    private fun enumerateBuiltinsFiles(project: Project): Set<VirtualFile>? {
        return try {
            ApplicationManager.getApplication().runReadAction<Set<VirtualFile>> {
                BuiltinsVirtualFileProvider.getInstance().getBuiltinVirtualFiles(project)
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LOG.warn("Failed to enumerate builtins `.cjo` files for project `${project.name}`", e)
            null
        }
    }

    /**
     * 在 EDT 上应用刷新。
     *
     * 必须由 [scheduleRefresh] 通过 `invokeLater` 调用：`dropPsiCaches` 与 `reloadFromDisk` 都要求
     * EDT（或写动作），而枚举已经在后台完成，这里不再产生 VFS 遍历。
     */
    private fun applyRefresh(project: Project, builtinsFiles: Set<VirtualFile>) {
        if (project.isDisposed) return

        // SDK 切换与枚举之间存在窗口期：已失效的 `.cjo` 不能再喂给 reparse / reload。
        val validFiles = builtinsFiles.filter { virtualFile -> virtualFile.isValid }
        if (validFiles.isEmpty()) return

        PsiManager.getInstance(project).dropPsiCaches()
        FileContentUtilCore.reparseFiles(validFiles)

        val fileDocumentManager = FileDocumentManager.getInstance()
        validFiles.forEach { virtualFile ->
            reloadCachedDocument(project, virtualFile, fileDocumentManager)
        }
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
