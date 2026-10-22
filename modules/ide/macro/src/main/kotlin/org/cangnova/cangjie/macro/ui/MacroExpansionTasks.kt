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

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle

/**
 * 在 IntelliJ 后台任务中执行一次宏展开。
 *
 * 进度与取消**完全由平台负责**：状态栏 / 进度窗口由 [Task.Backgroundable] 自己呈现，
 * 插件不自绘任何加载态或进度条。任务成功后才把结果交给调用方创建预览弹窗，
 * 因此用户看到的第一个界面就是最终结果面板。
 *
 * 协程操作本身不感知 [ProgressIndicator]，这里用一个轻量观察协程把平台取消
 * 传播到操作协程；它只做取消传播，不产生任何 UI。
 */
internal fun <T : Any> runMacroExpansionTask(
    project: Project,
    title: String,
    detail: String? = null,
    operation: suspend () -> T,
    onSuccess: (T) -> Unit,
    onFailure: (Throwable) -> Unit = { showUnexpectedExpansionFailure(project, it) },
) {
    var result: T? = null
    var failure: Throwable? = null

    ProgressManager.getInstance().run(object : Task.Backgroundable(project, title, true) {
        override fun run(indicator: ProgressIndicator) {
            indicator.isIndeterminate = true
            indicator.text = title
            detail?.let { indicator.text2 = it }
            try {
                result = runBlocking {
                    coroutineScope {
                        val operationJob = currentCoroutineContext().job
                        val cancellationWatcher = launch(Dispatchers.IO) {
                            while (isActive && !indicator.isCanceled) {
                                delay(25)
                            }
                            if (indicator.isCanceled) {
                                operationJob.cancel(CancellationException("Macro expansion task canceled"))
                            }
                        }
                        try {
                            operation()
                        } finally {
                            cancellationWatcher.cancelAndJoin()
                        }
                    }
                }
                indicator.checkCanceled()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                failure = throwable
            }
        }

        override fun onSuccess() {
            val error = failure
            if (error != null) {
                onFailure(error)
                return
            }
            result?.let(onSuccess)
        }
    })
}

/** 展开抛出未分类异常时的兜底提示：走通知而不是静默失败。 */
internal fun showUnexpectedExpansionFailure(project: Project, throwable: Throwable) {
    val reason = throwable.message?.takeIf(String::isNotBlank) ?: throwable.javaClass.simpleName
    NotificationGroupManager.getInstance()
        .getNotificationGroup("CangJie Macro")
        .createNotification(
            CangJieMacroBundle.message("macro.expansion.failed"),
            CangJieMacroBundle.message("macro.expansion.popup.unexpected.failure", reason),
            NotificationType.ERROR,
        )
        .notify(project)
}
