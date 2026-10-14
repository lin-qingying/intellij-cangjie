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

package org.cangnova.cangjie.run

import com.intellij.execution.configuration.EnvironmentVariablesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import org.cangnova.cangjie.project.CjProjectBundle
import org.cangnova.cangjie.project.model.CjModule
import org.cangnova.cangjie.project.service.CjProjectsService
import javax.swing.JComponent

/**
 * 仓颉程序运行配置编辑器
 *
 * 提供选择模块和配置程序执行的用户界面
 */
class CangJieProgramRunConfigurationEditor(private val project: Project) : SettingsEditor<CangJieProgramRunConfiguration>() {

    // UI 组件
    private val moduleComboBox = ComboBox<String>()
    private val macroDebugModeComboBox = ComboBox<MacroDebugMode>()
    private val programArgsField = JBTextField()
    private val workingDirectoryField = com.intellij.openapi.ui.TextFieldWithBrowseButton()
    private val envVarsComponent = EnvironmentVariablesComponent()

    private var mainPanel: JComponent? = null

    /** 后台计算出的模块快照（名称 -> 模块），仅在 EDT 上读写，用于 O(1) 查表 */
    private var moduleSnapshot: Map<String, CjModule> = emptyMap()

    /** [resetEditorFrom] 传入的期望选中模块名；模块列表异步就绪后补选 */
    private var pendingSelection: String? = null

    /** 程序化填充列表/恢复选中项期间抑制“自动更新工作目录”，避免覆盖配置自身的 workingDirectory */
    private var restoringSelection = false

    /** 刷新代次：仅最新一次后台刷新的结果生效，避免旧结果覆盖新选中状态 */
    private var moduleRefreshGeneration: Int = 0

    /** 模块列表是否已完成一次异步应用；未就绪时不改写既有配置中的模块名 */
    private var moduleListApplied = false

    init {
        setupUI()
        refreshModules()
    }

    /**
     * 初始化 UI 组件
     */
    private fun setupUI() {
        // 模块选择监听器 - 自动更新工作目录
        moduleComboBox.addActionListener { refreshWorkingDirectory() }

        // 工作目录浏览器配置
        workingDirectoryField.addBrowseFolderListener(
            CjProjectBundle.message("run.configuration.editor.select.working.directory.title"),
            CjProjectBundle.message("run.configuration.editor.select.working.directory.description"),
            project,
            FileChooserDescriptorFactory.createSingleFolderDescriptor()
        )
    }

    /**
     * 创建主面板
     *
     * @return 包含所有配置项的主面板组件
     */
    private fun createMainPanel(): JComponent = panel {
        // 模块选择下拉框
        row(CjProjectBundle.message("run.configuration.editor.module.label")) {
            cell(moduleComboBox)
                .align(AlignX.FILL)
        }

        // 程序参数输入框
        row(CjProjectBundle.message("run.configuration.editor.program.arguments.label")) {
            cell(programArgsField)
                .align(AlignX.FILL)
        }

        // 工作目录选择器
        row(CjProjectBundle.message("run.configuration.editor.working.directory.label")) {
            cell(workingDirectoryField)
                .align(AlignX.FILL)
        }

        // 环境变量配置
        row(envVarsComponent.label) {
            cell(envVarsComponent.component)
                .align(AlignX.FILL)
        }

        row(CjProjectBundle.message("run.configuration.editor.macro.debug.label")) {
            cell(macroDebugModeComboBox)
                .align(AlignX.FILL)
        }
    }

    /**
     * 刷新可用模块列表
     *
     * 项目模型读取（可能触发 cjpm.toml 解析 / workspace 构建）在后台线程执行，
     * 完成后回到 EDT 填充下拉框，避免在 UI 线程执行重活。
     */
    private fun refreshModules() {
        val generation = ++moduleRefreshGeneration
        moduleListApplied = false

        ApplicationManager.getApplication().executeOnPooledThread {
            val cjProject = CjProjectsService.getInstance(project).cjProject
            val hasValidProject = cjProject.isValid
            val modules: List<CjModule> = when {
                !hasValidProject -> emptyList()
                // 工作区模式：获取所有子模块
                cjProject.isWorkspace -> cjProject.workspace?.modules ?: emptyList()
                // 单模块模式
                else -> cjProject.module?.let { listOf(it) } ?: emptyList()
            }

            invokeLater {
                if (project.isDisposed || generation != moduleRefreshGeneration) return@invokeLater
                moduleSnapshot = modules.associateBy { it.name }
                moduleListApplied = true
                applyModuleList(hasValidProject, modules.map { it.name })
            }
        }
    }

    /**
     * 在 EDT 上根据后台快照填充下拉框，并恢复待选中项
     */
    private fun applyModuleList(hasValidProject: Boolean, moduleNames: List<String>) {
        // 程序化填充与补选期间抑制“自动更新工作目录”，避免覆盖配置自身的 workingDirectory
        restoringSelection = true
        try {
            moduleComboBox.removeAllItems()
            when {
                !hasValidProject ->
                    moduleComboBox.addItem(CjProjectBundle.message("run.configuration.editor.no.valid.project"))

                moduleNames.isEmpty() ->
                    moduleComboBox.addItem(CjProjectBundle.message("run.configuration.editor.no.modules.found"))

                else -> moduleNames.forEach(moduleComboBox::addItem)
            }

            pendingSelection?.let { name ->
                val index = (0 until moduleComboBox.itemCount).find { moduleComboBox.getItemAt(it) == name }
                if (index != null) {
                    moduleComboBox.selectedIndex = index
                }
            }
        } finally {
            restoringSelection = false
            pendingSelection = null
        }
    }

    /**
     * 根据选中的模块刷新工作目录
     */
    private fun refreshWorkingDirectory() {
        if (restoringSelection) return
        val selectedModule = getSelectedModule()
        if (selectedModule != null) {
            workingDirectoryField.text = selectedModule.rootDir.path
        }
    }

    /**
     * 获取当前选中的模块
     *
     * @return 选中的模块实例，如果未选中或选中无效项则返回 null
     */
    private fun getSelectedModule(): CjModule? {
        val selectedModuleName = moduleComboBox.selectedItem as? String ?: return null

        // 忽略占位符项（支持中英文）
        val invalidProjectText = CjProjectBundle.message("run.configuration.editor.no.valid.project")
        val noModulesText = CjProjectBundle.message("run.configuration.editor.no.modules.found")

        if (selectedModuleName == invalidProjectText || selectedModuleName == noModulesText) {
            return null
        }

        // 向后兼容：忽略旧式占位符项
        if (selectedModuleName.startsWith("<") && selectedModuleName.endsWith(">")) {
            return null
        }

        return moduleSnapshot[selectedModuleName]
    }

    /**
     * 从配置重置编辑器状态
     *
     * @param configuration 运行配置实例
     */
    override fun resetEditorFrom(configuration: CangJieProgramRunConfiguration) {
        // 模块列表在后台刷新，选中项待列表就绪后由 applyModuleList 补选
        pendingSelection = configuration.moduleName
        refreshModules()

        // 恢复其他配置项
        programArgsField.text = configuration.programArgs.orEmpty()
        workingDirectoryField.text = configuration.workingDirectory?.toString().orEmpty()
        envVarsComponent.envData = configuration.env
        macroDebugModeComboBox.selectedItem = MacroDebugMode.from(configuration.macroDebugOverride)
    }

    /**
     * 将编辑器状态应用到配置
     *
     * @param configuration 运行配置实例
     */
    override fun applyEditorTo(configuration: CangJieProgramRunConfiguration) {
        val selectedModuleName = moduleComboBox.selectedItem as? String

        // 只有在非占位符项时才保存模块名
        val invalidProjectText = CjProjectBundle.message("run.configuration.editor.no.valid.project")
        val noModulesText = CjProjectBundle.message("run.configuration.editor.no.modules.found")

        configuration.moduleName = when {
            // 模块列表尚未异步就绪：不改写，避免误清空既有配置
            !moduleListApplied -> configuration.moduleName
            selectedModuleName == invalidProjectText || selectedModuleName == noModulesText -> null
            selectedModuleName?.startsWith("<") == true -> null // 向后兼容
            else -> selectedModuleName
        }

        // 保存其他配置项
        configuration.programArgs = programArgsField.text.takeIf { it.isNotBlank() }
        configuration.workingDirectory = workingDirectoryField.text
            .takeIf { it.isNotBlank() }?.let { java.nio.file.Paths.get(it) }
        configuration.env = envVarsComponent.envData
        configuration.macroDebugOverride = (macroDebugModeComboBox.selectedItem as? MacroDebugMode)?.enabled
    }

    /**
     * 创建编辑器组件
     *
     * @return 编辑器的主面板组件
     */
    override fun createEditor(): JComponent {
        return mainPanel ?: createMainPanel().also {
            mainPanel = it
        }
    }

    private enum class MacroDebugMode(val enabled: Boolean?) {
        PROJECT_DEFAULT(null),
        ENABLE(true),
        DISABLE(false);

        override fun toString(): String = CjProjectBundle.message(
            when (this) {
                PROJECT_DEFAULT -> "run.configuration.editor.macro.debug.project.default"
                ENABLE -> "run.configuration.editor.macro.debug.enable"
                DISABLE -> "run.configuration.editor.macro.debug.disable"
            }
        )

        companion object {
            fun from(enabled: Boolean?): MacroDebugMode = when (enabled) {
                true -> ENABLE
                false -> DISABLE
                null -> PROJECT_DEFAULT
            }
        }
    }

    init {
        macroDebugModeComboBox.addItem(MacroDebugMode.PROJECT_DEFAULT)
        macroDebugModeComboBox.addItem(MacroDebugMode.ENABLE)
        macroDebugModeComboBox.addItem(MacroDebugMode.DISABLE)
    }
}
