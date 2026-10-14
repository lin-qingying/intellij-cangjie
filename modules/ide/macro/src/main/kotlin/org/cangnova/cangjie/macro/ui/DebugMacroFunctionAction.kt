/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.util.PsiTreeUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroExpansionError
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.result.CjResult

/** 在调用点启动宏函数级调试；断点和单步使用正常的仓颉调试器 UI。 */
class DebugMacroFunctionAction : DumbAwareAction(
    CangJieMacroBundle.message("macro.action.debug.function"),
    CangJieMacroBundle.message("macro.action.debug.function.description"),
    null,
) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val file = e.getData(CommonDataKeys.PSI_FILE) as? CjFile
        val hasMacroCall = project != null && editor != null && file != null &&
            findMacroExpression(file, editor.caretModel.offset) != null
        e.presentation.isEnabled = hasMacroCall && MacroExpansionService.getInstance(project!!).isMacroFunctionDebugAvailable()
        e.presentation.isVisible = file != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = (e.getData(CommonDataKeys.PSI_FILE) as? CjFile)?.virtualFile ?: return
        val expression = findMacroExpression(e.getData(CommonDataKeys.PSI_FILE) as? CjFile ?: return, editor.caretModel.offset)
            ?: return
        val offset = expression.textOffset
        runDebug(project, file, offset)
    }

    private fun runDebug(project: Project, file: VirtualFile, offset: Int) {
        var result: CjResult<Unit, MacroExpansionError>? = null
        ProgressManager.getInstance().run(object : Task.Backgroundable(
            project,
            CangJieMacroBundle.message("macro.debug.progress"),
            true,
        ) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                result = runBlocking {
                    coroutineScope {
                        val operationJob = currentCoroutineContext().job
                        val cancellationWatcher = launch(Dispatchers.IO) {
                            while (isActive && !indicator.isCanceled) delay(25)
                            if (indicator.isCanceled) {
                                operationJob.cancel(CancellationException("Macro function debugging canceled"))
                            }
                        }
                        try {
                            MacroExpansionService.getInstance(project).debugMacroAtOffset(file, offset)
                        } finally {
                            cancellationWatcher.cancel()
                        }
                    }
                }
            }

            override fun onSuccess() {
                when (val debugResult = result) {
                    is CjResult.Err -> MacroFailureNotification.report(project, debugResult.err, file) {
                        runDebug(project, file, offset)
                    }
                    is CjResult.Ok, null -> Unit
                }
            }
        })
    }

    private fun findMacroExpression(file: CjFile, offset: Int): CjMacroExpression? {
        val element = file.findElementAt(offset) ?: return null
        return PsiTreeUtil.getParentOfType(element, CjMacroExpression::class.java)
    }
}
