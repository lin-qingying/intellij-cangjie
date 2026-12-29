@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
)

package org.cangnova.cangjie.ide.references

import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.IndexingTestUtil
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.macro.analysis.MacroSemanticHighlightingRefreshService
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionService
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * 高亮夹具的 pass 禁止修改 dirty scope，宏快照的异步发布与刷新应先越过正式屏障。
 * 不关闭宏分析、不放宽 FileStatusMap 的约束，随后仍由真实产品 pass 校验全部诊断。
 */
internal fun awaitMacroSnapshotRefresh(file: CjFile) {
    val project = file.project
    // 根索引完成会失效源码 session；必须先完成索引，再取得本次实际高亮使用的 session。
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    val sessionFuture = ApplicationManager.getApplication().executeOnPooledThread(
        Callable {
            project.runReadActionInSmartMode {
                val module = CaModuleProvider.getModule(project, file, useSiteModule = null) as CaSourceModule
                LLCfirSessionCache.getInstance(project).getSession(module) as LLCfirResolvableModuleSession
            }
        },
    )
    val session = PlatformTestUtil.waitForFuture(sessionFuture, TimeUnit.SECONDS.toMillis(30))
    val completion = MacroSemanticHighlightingRefreshService.getInstance(project).refreshCompletion(session)
    PlatformTestUtil.waitForFuture(completion, TimeUnit.SECONDS.toMillis(30))
    val idle = ApplicationManager.getApplication().executeOnPooledThread(Callable {
        MacroSemanticExpansionService.getInstance(project).awaitIdle(session.caModule as CaSourceModule)
    })
    PlatformTestUtil.waitForFuture(idle, TimeUnit.SECONDS.toMillis(30))
}
