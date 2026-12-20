/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.project.ui.toolwindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import org.cangnova.cangjie.project.event.CjProjectEvent
import org.cangnova.cangjie.project.event.CjProjectListener
import org.cangnova.cangjie.project.service.CjProjectsService

/**
 * 仓颉项目工具窗口工厂
 *
 * 创建显示项目模型（Workspace/Project/Module）的工具窗口
 */
internal class CjProjectToolWindowFactory : ToolWindowFactory, DumbAware {

    companion object {
        const val TOOL_WINDOW_ID = "CangJie Projects"
    }

    override fun init(toolWindow: ToolWindow) {
        val project = toolWindow.project
        // 在 init 阶段即订阅项目事件，避免启动阶段 shouldBeAvailable=false 时永不触发 createToolWindowContent 导致窗口无法出现
        project.messageBus.connect(toolWindow.disposable)
            .subscribe(CjProjectListener.TOPIC, object : CjProjectListener {
                override fun projectCreated(event: CjProjectEvent) {
                    updateToolWindowAvailability(project, true)
                }

                override fun projectOpened(event: CjProjectEvent) {
                    updateToolWindowAvailability(project, true)
                }

                override fun projectUpdated(event: CjProjectEvent) {
                    updateToolWindowAvailability(project, true)
                }

                override fun projectRemoved(event: CjProjectEvent) {
                    updateToolWindowAvailability(project, false)
                }

                override fun projectSynced(event: CjProjectEvent) {
                    updateToolWindowAvailability(project, true)
                }
            })
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val toolwindowPanel = CjProjectToolWindowPanel(project)
        Disposer.register(toolWindow.disposable, toolwindowPanel)
        val tab = ContentFactory.getInstance()
            .createContent(toolwindowPanel, "", false)
        toolWindow.contentManager.addContent(tab)
    }

    /**
     * 更新工具窗口可用性
     *
     * 必须在 EDT（Event Dispatch Thread）上调用
     */
    private fun updateToolWindowAvailability(project: Project, available: Boolean) {
        invokeLater {
            if (project.isDisposed) return@invokeLater
            val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
            toolWindow?.setAvailable(available)
        }
    }

    override suspend fun isApplicableAsync(project: Project): Boolean {
        // 始终返回 true，让工具窗口注册
        // 实际可见性通过 shouldBeAvailable 控制
        return true
    }

    override fun shouldBeAvailable(project: Project): Boolean {
        // 初始可见性：只要有仓颉项目就显示，不管是否有效
        // 注意：cjProject 恒非 null（无项目时返回 noProjectMarker），需用恒等比较判断是否存在真实项目
        val service = CjProjectsService.getInstance(project)
        return service.cjProject !== service.noProjectMarker
    }

    @Deprecated("Use isApplicableAsync")
    override fun isApplicable(project: Project): Boolean {
        return true
    }
}

/**
 * 工具窗口面板
 */
private class CjProjectToolWindowPanel(project: Project) : SimpleToolWindowPanel(true, false), Disposable {

    private val cjProjectWindow = CjProjectToolWindow(project)

    init {
        Disposer.register(this, cjProjectWindow)
        toolbar = cjProjectWindow.toolbar.component
        cjProjectWindow.toolbar.targetComponent = this
        setContent(cjProjectWindow.content)
    }

    override fun uiDataSnapshot(sink: com.intellij.openapi.actionSystem.DataSink) {
        super.uiDataSnapshot(sink)
        sink[PlatformDataKeys.TREE_EXPANDER] = cjProjectWindow.treeExpander
    }

    override fun dispose() = Unit
}