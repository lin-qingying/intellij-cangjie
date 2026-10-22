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

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.ui.awt.RelativePoint
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroExpansionOptions
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.result.CjResult
import java.awt.Point

/**
 * 显示宏展开结果的动作。
 *
 * 当用户将光标放在宏表达式上时，可以通过此动作查看宏展开后的代码。
 *
 * ## 使用方式
 *
 * - 快捷键: `Ctrl+Alt+M`
 * - 右键菜单: "Show Macro Expansion"
 * - 工具菜单: "Tools > CangJie > Show Macro Expansion"
 *
 * 展开本身在平台后台任务中执行；进度条与取消由 IntelliJ 自行呈现。
 */
class ShowMacroExpansionAction : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val file = e.getData(CommonDataKeys.PSI_FILE)

        val isCjFile = file is CjFile
        val hasEditor = editor != null && project != null
        val serviceAvailable = project?.let {
            MacroExpansionService.getInstance(it).isAvailable()
        } ?: false

        e.presentation.isEnabled = isCjFile && hasEditor && serviceAvailable
        e.presentation.isVisible = isCjFile
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        if (psiFile !is CjFile) return

        val offset = editor.caretModel.offset
        val macroExpression = findMacroExpressionAtOffset(psiFile, offset)

        if (macroExpression != null) {
            expandAndShowMacro(project, editor, macroExpression)
        } else {
            expandAndShowAllMacros(project, editor, psiFile)
        }
    }

    private fun findMacroExpressionAtOffset(psiFile: CjFile, offset: Int): CjMacroExpression? {
        val element = psiFile.findElementAt(offset) ?: return null
        return PsiTreeUtil.getParentOfType(element, CjMacroExpression::class.java)
    }

    private fun expandAndShowMacro(
        project: Project,
        editor: Editor,
        macroExpression: CjMacroExpression,
    ) {
        val file = macroExpression.containingFile?.virtualFile ?: return
        expandAndShowAtOffset(project, editor, file, macroExpression.textOffset, macroExpression)
    }

    /**
     * 按偏移量展开并显示；失败时交出可重试的入口。
     *
     * 失败走 [MacroFailureNotification]（分类 + quick fix），不再只弹一句 message：
     * 「宏包未编译」「动态库缺失」「超时」需要的是不同的下一步动作。
     */
    private fun expandAndShowAtOffset(
        project: Project,
        editor: Editor,
        file: VirtualFile,
        offset: Int,
        sourceContext: CjMacroExpression,
        forceRefresh: Boolean = false,
    ) {
        val service = MacroExpansionService.getInstance(project)
        val macroPointer = SmartPointerManager.getInstance(project)
            .createSmartPsiElementPointer(sourceContext)
        val macroName = sourceContext.shortName?.asString().orEmpty()
        val options = if (forceRefresh) {
            MacroExpansionOptions(forceRefresh = true)
        } else {
            MacroExpansionOptions.DEFAULT
        }

        runMacroExpansionTask(
            project = project,
            title = CangJieMacroBundle.message("macro.expansion.progress.single"),
            detail = macroName.takeIf(String::isNotBlank)?.let { "@$it" },
            operation = { service.expandMacroAtOffset(file, offset, options) },
            onSuccess = { result ->
                when (result) {
                    is CjResult.Ok -> showExpansionPopup(
                        project,
                        editor,
                        result.ok,
                        macroPointer.element ?: sourceContext,
                    ) { reexpandMacro(project, editor, file, macroPointer) }

                    is CjResult.Err -> MacroFailureNotification.report(project, result.err, file) {
                        reexpandMacro(project, editor, file, macroPointer)
                    }
                }
            },
        )
    }

    /** 使用 PSI 智能指针跟随编辑后的宏调用位置，避免重展开时沿用过期文本偏移。 */
    private fun reexpandMacro(
        project: Project,
        editor: Editor,
        fallbackFile: VirtualFile,
        macroPointer: SmartPsiElementPointer<CjMacroExpression>,
    ) {
        val currentMacro = macroPointer.element?.takeIf { it.isValid } ?: return
        val currentFile = currentMacro.containingFile?.virtualFile ?: fallbackFile
        expandAndShowAtOffset(
            project,
            editor,
            currentFile,
            currentMacro.textOffset,
            currentMacro,
            forceRefresh = true,
        )
    }

    private fun expandAndShowAllMacros(
        project: Project,
        editor: Editor,
        psiFile: CjFile,
    ) {
        val virtualFile = psiFile.virtualFile ?: return
        expandAndShowAllMacrosInFile(project, editor, virtualFile)
    }

    /**
     * 按文件展开全部宏。
     *
     * 与单宏展开同理：失败分类后再给动作，重试只依赖文件（不持有 PSI，
     * 重试发生在通知按钮里，此时 PSI 可能已经失效）。
     */
    private fun expandAndShowAllMacrosInFile(
        project: Project,
        editor: Editor,
        virtualFile: VirtualFile,
    ) {
        val service = MacroExpansionService.getInstance(project)

        runMacroExpansionTask(
            project = project,
            title = CangJieMacroBundle.message("macro.expansion.progress.file"),
            detail = virtualFile.name,
            operation = { service.expandAllMacrosInFile(virtualFile) },
            onSuccess = { result ->
                when (result) {
                    is CjResult.Ok -> {
                        if (result.ok.isEmpty()) {
                            showInfoPopup(editor, CangJieMacroBundle.message("macro.expansion.no.macros.in.file"))
                        } else {
                            showAllExpansionsPopup(project, editor, result.ok)
                        }
                    }

                    is CjResult.Err -> MacroFailureNotification.report(project, result.err, virtualFile) {
                        expandAndShowAllMacrosInFile(project, editor, virtualFile)
                    }
                }
            },
        )
    }

    /** 显示单个宏的展开面板；重新展开时先关闭旧弹窗。 */
    private fun showExpansionPopup(
        project: Project,
        editor: Editor,
        result: MacroExpansionResult,
        sourceContext: CjMacroExpression,
        onReexpand: () -> Unit,
    ) {
        var popup: JBPopup? = null
        val panel = MacroExpansionPanel(
            project,
            result,
            sourceContext = sourceContext,
            onReexpand = {
                popup?.cancel()
                onReexpand()
            },
        )

        val createdPopup = createMacroExpansionPopup(panel)
        popup = createdPopup
        createdPopup.disposeExpansionPanelOnClose(panel::dispose)

        val point = editor.visualPositionToXY(editor.caretModel.visualPosition)
        val locationOnScreen = editor.contentComponent.locationOnScreen
        createdPopup.show(
            RelativePoint(
                Point(
                    locationOnScreen.x + point.x,
                    locationOnScreen.y + point.y + editor.lineHeight,
                )
            )
        )
    }

    /** 显示所有宏展开结果弹窗。 */
    private fun showAllExpansionsPopup(
        project: Project,
        editor: Editor,
        results: List<MacroExpansionResult>,
    ) {
        val panel = MacroExpansionListPanel(project, results)

        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(panel, panel.getPreferredFocusableComponent())
            .setTitle(CangJieMacroBundle.message("macro.expansion.all.popup.title", results.size))
            .setTitleIcon(com.intellij.openapi.ui.popup.ActiveIcon(MacroExpansionStyle.pluginIcon))
            .setResizable(true)
            .setMovable(true)
            .setFocusable(true)
            .setRequestFocus(true)
            .createPopup()

        popup.disposeExpansionPanelOnClose(panel::dispose)
        popup.showCenteredInCurrentWindow(project)
    }

    private fun showInfoPopup(editor: Editor, message: String) {
        JBPopupFactory.getInstance()
            .createMessage(message)
            .showInBestPositionFor(editor)
    }
}
