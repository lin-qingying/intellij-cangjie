@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.provider

import com.intellij.openapi.application.ApplicationManager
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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertTrue

/** 从真实 WorkspaceModel 写入外部实体，验证公开事件流仍驱动源码和库的完整分析失效。 */
class CaIdeWorkspaceChangeTest : CangJieLightCodeInsightFixtureTestCase() {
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
