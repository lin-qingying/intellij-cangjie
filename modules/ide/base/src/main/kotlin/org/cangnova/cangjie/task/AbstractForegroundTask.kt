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

package org.cangnova.cangjie.task



import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import java.util.concurrent.CancellationException

/**
 * 用于在 IntelliJ IDEA 中运行前台任务的抽象类。
 * 通过扩展此类，可以实现自定义的前台任务逻辑。
 *
 * @param T 任务执行结果的类型。
 * @param project 任务所属的项目，可以为 null。
 * @param title 任务的标题，会显示在 UI 中。
 */
abstract class AbstractForegroundTask<T>(
    private val project: Project?,
    private val title: String
) : Task.Modal(project, title, true) {

    @Volatile
    private var result: T? = null // 任务执行结果

    @Volatile
    private var error: Throwable? = null // 任务执行过程中捕获的错误

    /**
     * 任务的主要逻辑。
     * @param indicator 进度指示器，用于更新任务的状态。
     */
    override fun run(indicator: ProgressIndicator) {
        indicator.isIndeterminate = true // 设置进度为不确定状态
        try {
            result = execute(indicator) // 执行任务逻辑
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e // 记录异常并交由平台 Task.Modal 路由到 onThrowable
            throw e
        }
    }

    /**
     * 任务成功完成时的回调。
     */
    override fun onSuccess() {
        result?.let { handleSuccess(it) }
    }

    /**
     * 任务执行过程中发生异常时的回调。
     * @param error 捕获的异常。
     */
    override fun onThrowable(error: Throwable) {
        this.error = error
        handleError(error)
    }

    /**
     * 任务完成（无论成功、失败还是取消）后的回调。
     */
    override fun onFinished() {
        if (result == null && error == null) {
            handleCancelled()
        }
    }

    /**
     * 执行任务的核心逻辑。
     * 需要子类实现此方法以定义任务的实际操作。
     *
     * @param indicator 进度指示器。
     * @return 返回任务执行的结果。
     */
    protected abstract fun execute(indicator: ProgressIndicator): T

    /**
     * 任务成功完成后处理结果的逻辑。
     * 需要子类实现此方法以定义成功处理逻辑。
     *
     * @param result 任务执行的结果。
     */
    protected abstract fun handleSuccess(result: T)

    /**
     * 处理任务执行过程中发生的异常。
     * 子类可重写此方法以提供自定义的错误处理逻辑。
     *
     * @param error 捕获的异常。
     */
    protected open fun handleError(error: Throwable) {
        LOG.warn("Foreground task '$title' failed", error)
    }

    /**
     * 处理任务被取消的情况。
     * 子类可重写此方法以定义取消任务时的逻辑。
     */
    protected open fun handleCancelled() {
        // 默认情况下不执行任何操作
    }

    companion object {
        private val LOG = Logger.getInstance(AbstractForegroundTask::class.java)
    }
}
