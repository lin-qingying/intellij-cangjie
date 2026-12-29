@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import org.cangnova.cangjie.analysis.api.platform.analysisMessageBus
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinGlobalSourceModuleStateModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEvent
import org.cangnova.cangjie.analysis.api.platform.modification.KotlinModificationEventListener
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 从真实 WorkspaceModel 写入外部实体，验证公开事件流仍驱动源码和库的完整分析失效。 */
class CaIdeWorkspaceChangeTest : CangJieLightCodeInsightFixtureTestCase() {
    /** 新装配的观察者必须以当前 WorkspaceModel 为基线，不能重放历史并失效已有的当前会话。 */
    @OptIn(LLCfirInternals::class)
    fun testInitialWorkspaceReplayPreservesCurrentSourceSession() {
        val file = myFixture.addFileToProject("workspaceBaseline.cj", "package baseline\nfunc value(): Int64 { return 1 }")
        com.intellij.testFramework.IndexingTestUtil.waitUntilIndexesAreReady(project)
        UIUtil.dispatchAllInvocationEvents()
        fun currentSession() = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            project.runReadActionInSmartMode {
                val module = CaModuleProvider.getModule(project, file, useSiteModule = null)
                LLCfirSessionCache.getInstance(project).getSession(module)
            }
        }).let { PlatformTestUtil.waitForFuture(it, TimeUnit.SECONDS.toMillis(30)) }

        val session = currentSession()
        val events = CopyOnWriteArrayList<KotlinModificationEvent>()
        project.analysisMessageBus.connect(testRootDisposable).subscribe(
            KotlinModificationEvent.TOPIC,
            KotlinModificationEventListener(events::add),
        )
        val observerJob = SupervisorJob()
        Disposer.register(testRootDisposable, Disposable { observerJob.cancel() })
        val observer = CaIdeProjectStructureState(project, CoroutineScope(observerJob + Dispatchers.Default))
        Disposer.register(testRootDisposable, observer)
        observer.snapshot
        UIUtil.dispatchAllInvocationEvents()

        assertTrue(events.isEmpty(), "初始快照重放不得发布新失效事件，实际：$events")
        assertTrue(session.isValid, "新观察者的历史重放不得取消当前源码会话")
        assertSame(session, currentSession(), "稳定 WorkspaceModel 必须保持同一个 LL-CFIR 会话")
    }

    fun testForeignLibraryChangeInvalidatesAllModules() {
        val events = observeModificationEvents()
        val id = LibraryId("foreign-api-library", LibraryTableId.ProjectLibraryTableId)
        try {
            ApplicationManager.getApplication().runWriteAction {
                project.workspaceModel.updateProjectModel("测试外部库变更") { storage ->
                    storage.addEntity(LibraryEntity(id.name, id.tableId, emptyList(), ForeignEntitySource))
                }
            }
            awaitEvent(events, KotlinGlobalModuleStateModificationEvent)
        } finally {
            ApplicationManager.getApplication().runWriteAction {
                project.workspaceModel.updateProjectModel("清理外部库测试实体") { storage ->
                    id.resolve(storage)?.let(storage::removeEntity)
                }
            }
        }
    }

    fun testForeignModuleDependencyChangeInvalidatesSourceModules() {
        val events = observeModificationEvents()
        try {
            ModuleRootModificationUtil.updateModel(myFixture.module) { model ->
                model.addInvalidModuleEntry("foreign-api-dependency")
            }
            awaitEvent(events, KotlinGlobalSourceModuleStateModificationEvent)
        } finally {
            ModuleRootModificationUtil.updateModel(myFixture.module) { model ->
                model.orderEntries.filterIsInstance<ModuleOrderEntry>()
                    .filter { it.moduleName == "foreign-api-dependency" }.forEach(model::removeOrderEntry)
            }
        }
    }

    private fun observeModificationEvents(): CopyOnWriteArrayList<KotlinModificationEvent> {
        project.getService(CaIdeProjectStructureState::class.java).snapshot
        UIUtil.dispatchAllInvocationEvents()
        val events = CopyOnWriteArrayList<KotlinModificationEvent>()
        project.analysisMessageBus.connect(testRootDisposable).subscribe(
            KotlinModificationEvent.TOPIC,
            KotlinModificationEventListener { event ->
                assertTrue(ApplicationManager.getApplication().isWriteAccessAllowed, "分析失效必须在写动作中发布")
                events.add(event)
            },
        )
        return events
    }

    private fun awaitEvent(events: List<KotlinModificationEvent>, expected: KotlinModificationEvent) {
        PlatformTestUtil.waitWithEventsDispatching("等待外部 WorkspaceModel 的分析失效", { expected in events }, 10)
        assertTrue(expected in events, "外部实体变更必须发布 $expected，实际：$events")
    }

    private object ForeignEntitySource : EntitySource
}
