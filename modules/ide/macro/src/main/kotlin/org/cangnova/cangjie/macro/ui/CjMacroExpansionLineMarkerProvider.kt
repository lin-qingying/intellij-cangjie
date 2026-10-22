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

import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.ui.awt.RelativePoint
import org.cangnova.cangjie.icon.CangJieBaseResourcesIcons
import org.cangnova.cangjie.ide.base.index.CangJieStubIndexKeys
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.psi.MacroPsiExpansionService
import org.cangnova.cangjie.macro.service.MacroExpansionOptions
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.result.CjResult
import java.awt.event.MouseEvent

/**
 * 宏展开行标提供者。
 *
 * 在编辑器左侧 gutter 为宏调用显示图标，点击后在 IntelliJ 后台任务里执行展开，
 * 完成后弹出预览面板。
 */
internal class CjMacroExpansionLineMarkerProvider : LineMarkerProvider {

    /**
     * 判断 CjMacroExpression 是否是宏调用（而非普通注解）。
     *
     * 判断依据（满足任一即为宏）：
     * 1. 宏展开服务已返回展开结果；
     * 2. 名字命中宿主符号索引中的顶层可调用声明，且该声明是 [CjMacroDeclaration]。
     *
     * 索引来自 [CangJieStubIndexKeys.TOP_LEVEL_CALLABLE]（写侧见
     * `CangJieStubIndexService.indexMacroFunction`）：宏、函数、顶层属性同键，
     * 因此必须再按元素类型收敛到宏声明，否则同名函数会让注解误判为宏。
     */
    private fun isRealMacro(macroExpr: CjMacroExpression): Boolean {
        val project = macroExpr.project ?: return false
        val expansionService = MacroPsiExpansionService.getInstance(project)
        if (expansionService.isEnabled() && expansionService.getExpansionResult(macroExpr) != null) {
            return true
        }

        val shortName = macroExpr.shortName?.asString() ?: return false
        if (DumbService.isDumb(project)) {
            // 索引不可读时保守返回 false：宁可少一个 gutter 图标，也不给注解挂上宏图标。
            return false
        }
        val scope = GlobalSearchScope.allScope(project)
        return StubIndex.getElements(
            CangJieStubIndexKeys.TOP_LEVEL_CALLABLE, shortName, project, scope, CjDeclaration::class.java
        ).any { it is CjMacroDeclaration }
    }

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        if (!Registry.`is`("cangjie.macro.expansion.line.marker.enabled", true)) {
            return null
        }

        // IntelliJ 要求行标锚定在叶子节点上，检查当前元素是否是 CjMacroExpression 的 '@' token。
        if (element.node?.elementType != CjTokens.AT) return null

        val macroExpression = element.parent as? CjMacroExpression ?: return null
        if (!isRealMacro(macroExpression)) return null

        val shortName = macroExpression.shortName?.asString() ?: "macro"

        return LineMarkerInfo(
            element,
            element.textRange,
            CangJieBaseResourcesIcons.MacroCangJie,
            { CangJieMacroBundle.message("macro.expansion.tooltip", shortName) },
            MacroExpansionNavigationHandler(),
            GutterIconRenderer.Alignment.LEFT,
            CangJieMacroBundle.lazyMessage("macro.expansion.tooltip", shortName),
        )
    }

    /** 点击行标图标：后台展开，成功后展示预览弹窗。 */
    private class MacroExpansionNavigationHandler : GutterIconNavigationHandler<PsiElement> {
        override fun navigate(e: MouseEvent, element: PsiElement) {
            val macroExpression = element.parent as? CjMacroExpression ?: return
            val project = element.project
            val service = MacroExpansionService.getInstance(project)

            if (!service.isAvailable()) {
                showErrorPopup(e, CangJieMacroBundle.message("macro.expansion.service.unavailable"))
                return
            }

            val file = macroExpression.containingFile.virtualFile ?: return
            expandAndShow(project, e, service, file, macroExpression.textOffset, macroExpression)
        }

        /**
         * 展开在 [runMacroExpansionTask]（平台 [com.intellij.openapi.progress.Task.Backgroundable]）
         * 中执行；进度条、取消按钮和状态栏动画都由平台呈现，插件不绘制任何加载态。
         */
        private fun expandAndShow(
            project: Project,
            e: MouseEvent,
            service: MacroExpansionService,
            file: VirtualFile,
            offset: Int,
            sourceContext: CjMacroExpression,
            forceRefresh: Boolean = false,
        ) {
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
                        is CjResult.Ok -> showFinishedExpansion(
                            project = project,
                            location = e,
                            result = result.ok,
                            sourceContext = macroPointer.element ?: sourceContext,
                            reexpand = { reexpandMacro(project, e, service, file, macroPointer) },
                        )

                        is CjResult.Err -> MacroFailureNotification.report(project, result.err, file) {
                            reexpandMacro(project, e, service, file, macroPointer)
                        }
                    }
                },
            )
        }

        /** 展开完成后创建弹窗：内容直接是成品面板，不存在中间加载态。 */
        private fun showFinishedExpansion(
            project: Project,
            location: MouseEvent,
            result: MacroExpansionResult,
            sourceContext: CjMacroExpression,
            reexpand: () -> Unit,
        ) {
            var popup: JBPopup? = null
            val panel = MacroExpansionPanel(
                project,
                result,
                sourceContext = sourceContext,
                onReexpand = {
                    popup?.cancel()
                    reexpand()
                },
            )
            val createdPopup = createMacroExpansionPopup(panel)
            createdPopup.disposeExpansionPanelOnClose(panel::dispose)
            popup = createdPopup
            createdPopup.show(RelativePoint(location))
        }

        /** 智能指针跟随编辑中的宏调用；调用已删除时不把旧偏移误当成新的宏目标。 */
        private fun reexpandMacro(
            project: Project,
            e: MouseEvent,
            service: MacroExpansionService,
            fallbackFile: VirtualFile,
            macroPointer: SmartPsiElementPointer<CjMacroExpression>,
        ) {
            val currentMacro = macroPointer.element?.takeIf { it.isValid } ?: return
            val currentFile = currentMacro.containingFile.virtualFile ?: fallbackFile
            expandAndShow(
                project,
                e,
                service,
                currentFile,
                currentMacro.textOffset,
                currentMacro,
                forceRefresh = true,
            )
        }

        private fun showErrorPopup(e: MouseEvent, message: String) {
            JBPopupFactory.getInstance()
                .createMessage(message)
                .show(RelativePoint(e))
        }
    }
}
