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
 */

package org.cangnova.cangjie.macro.references

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroCompilationOptions
import org.cangnova.cangjie.macro.service.MacroCompilationService
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.references.mainReference
import org.cangnova.cangjie.result.CjResult

/** 对已解析但宏产物缺失或过期的调用，直接编译对应宏包。 */
internal class CompileMacroPackageIntentionAction private constructor(
    expression: CjMacroExpression,
    declaration: CjMacroDeclaration,
) : IntentionAction {
    private val expressionPointer = SmartPointerManager.getInstance(expression.project)
        .createSmartPsiElementPointer(expression)
    private val declarationPointer = SmartPointerManager.getInstance(expression.project)
        .createSmartPsiElementPointer(declaration)
    private val packageName = declaration.containingCjFile.packageFqName.asString()

    override fun getText(): String = CangJieMacroBundle.message("macro.quickfix.compile.package", packageName)

    override fun getFamilyName(): String = CangJieMacroBundle.message("macro.quickfix.family")

    override fun startInWriteAction(): Boolean = false

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        val expression = expressionPointer.element ?: return false
        val declaration = declarationPointer.element ?: return false
        val sourceFile = declaration.containingFile.virtualFile ?: return false
        val service = MacroCompilationService.getInstance(project)
        return expression.isValid && declaration.isValid && sourceFile.isValid &&
            expression.referenceExpression?.mainReference?.multiResolve(false).orEmpty().any { it.element == declaration } &&
            service.isAvailable() && service.needsRecompilation(sourceFile)
    }

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val declaration = declarationPointer.element ?: return
        val sourceFile = declaration.containingFile.virtualFile ?: return
        val compilationService = MacroCompilationService.getInstance(project)
        com.intellij.openapi.progress.ProgressManager.getInstance().run(
            object : com.intellij.openapi.progress.Task.Backgroundable(
                project,
                text,
                true,
            ) {
                override fun run(indicator: com.intellij.openapi.progress.ProgressIndicator) {
                    val result = try {
                        kotlinx.coroutines.runBlocking {
                            compilationService.compileMacros(sourceFile, MacroCompilationOptions(forceRecompile = true))
                        }
                    } catch (e: com.intellij.openapi.progress.ProcessCanceledException) {
                        throw e
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (throwable: Throwable) {
                        notifyOnEdt(
                            project,
                            CangJieMacroBundle.message("macro.quickfix.compile.failed", throwable.message.orEmpty()),
                        )
                        return
                    }

                    if (project.isDisposed) return
                    val message = if (result is CjResult.Ok) {
                        MacroExpansionService.getInstance(project).clearCache()
                        CangJieMacroBundle.message("macro.quickfix.compile.succeeded", packageName)
                    } else {
                        CangJieMacroBundle.message(
                            "macro.quickfix.compile.failed",
                            (result as CjResult.Err).err.message,
                        )
                    }
                    notifyOnEdt(project, message)
                }
            },
        )
    }

    private fun notifyOnEdt(project: Project, message: String) {
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
            if (!project.isDisposed) {
                notify(project, message)
            }
        }
    }

    private fun notify(project: Project, message: String) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("CangJie Macro")
            .createNotification(message, NotificationType.INFORMATION)
            .notify(project)
    }

    companion object {
        fun createIfNeeded(
            expression: CjMacroExpression,
            declaration: CjMacroDeclaration,
        ): CompileMacroPackageIntentionAction? {
            val sourceFile = declaration.containingFile.virtualFile ?: return null
            val service = MacroCompilationService.getInstance(expression.project)
            if (!sourceFile.isValid || !service.isAvailable() || !service.needsRecompilation(sourceFile)) return null
            return CompileMacroPackageIntentionAction(expression, declaration)
        }
    }
}
