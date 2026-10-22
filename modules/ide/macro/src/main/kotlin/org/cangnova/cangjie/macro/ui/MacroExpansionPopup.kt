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
 * The use of this software is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ActiveIcon
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle

/**
 * 创建宏展开预览弹窗（平台 popup）。
 *
 * 标题、标题图标、拖拽 / 缩放 / 焦点行为全部交给 [JBPopupFactory]；
 * 插件不自定义窗口装饰，保证与 IDE 其它 popup 一致。
 */
internal fun createMacroExpansionPopup(panel: MacroExpansionPanel): JBPopup =
    JBPopupFactory.getInstance()
        .createComponentPopupBuilder(panel, panel.getPreferredFocusableComponent())
        .setTitle(CangJieMacroBundle.message("macro.expansion.popup.title"))
        .setTitleIcon(ActiveIcon(MacroExpansionStyle.pluginIcon))
        .setResizable(true)
        .setMovable(true)
        .setFocusable(true)
        .setRequestFocus(true)
        .createPopup()

/** 项目内居中显示预览弹窗（用于没有鼠标锚点的入口，例如诊断修复动作）。 */
internal fun showMacroExpansionPopup(project: Project, panel: MacroExpansionPanel) {
    val popup = createMacroExpansionPopup(panel)
    popup.disposeExpansionPanelOnClose(panel::dispose)
    popup.showCenteredInCurrentWindow(project)
}
