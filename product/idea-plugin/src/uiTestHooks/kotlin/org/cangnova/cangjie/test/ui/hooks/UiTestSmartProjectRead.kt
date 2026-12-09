package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.smartReadActionBlocking
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.observation.Observation
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * 真实 SDK261 配置完成与 Smart 读阶段；等待只发生在无读锁的后台调用作用域中。
 * snapshot/请求列表会累积证据，因此采用不因待写操作重跑 action 的 smartReadActionBlocking。
 * FULL 的异步计算仍由 caller 在读锁外执行，不得把它放入这里。
 */
internal object UiTestSmartProjectRead {
    const val READY_TIMEOUT_MILLIS: Long = 20_000L

    fun <T> compute(project: Project, timeoutMillis: Long, operation: String,
                    binding: UiTestProjectReadEvidence.Binding, action: () -> T): T =
        runBounded(project, timeoutMillis, operation, binding) { record -> readOnce(project, record, action) }

    fun <T> computeAfterConfiguration(project: Project, timeoutMillis: Long, operation: String,
                                      binding: UiTestProjectReadEvidence.Binding, action: () -> T): T =
        runBounded(project, timeoutMillis, operation, binding) { record ->
            record.mark("configuration.enter")
            // 返回值表示是否观察到活动；完成等待本身才是阶段屏障，不能把 false 当作未 Ready。
            val observedActivity = Observation.awaitConfiguration(project, record::tracker)
            record.configurationReturned(observedActivity)
            readOnce(project, record, action)
        }

    private suspend fun <T> readOnce(project: Project, record: UiTestProjectReadEvidence.Record, action: () -> T): T {
        record.mark("smartRead.requested")
        val result = smartReadActionBlocking(project) {
            record.mark("smartRead.entered")
            ProgressManager.checkCanceled()
            check(!project.isDisposed) { "The documentation project was disposed during readiness" }
            check(!DumbService.isDumb(project)) { "Documentation read requires the actual smart project" }
            record.mark("body.started")
            val value = action()
            record.mark("body.done")
            ProgressManager.checkCanceled()
            value
        }
        record.mark("smartRead.returned")
        return result
    }

    private fun <T> runBounded(project: Project, timeoutMillis: Long, operation: String,
                               binding: UiTestProjectReadEvidence.Binding,
                               action: suspend (UiTestProjectReadEvidence.Record) -> T): T {
        require(timeoutMillis > 0) { "Project readiness timeout must be positive" }
        ThreadingAssertions.assertBackgroundThread()
        ThreadingAssertions.assertNoReadAccess()
        check(!project.isDisposed) { "The documentation project is disposed" }
        check(binding.project === project) { "Project-read evidence belongs to another project" }
        require(operation.isNotBlank())
        val record = UiTestProjectReadEvidence.begin(operation, binding)
        record.timeout(timeoutMillis)
        // 同步 RPC 拥有并等待整个协程作用域；超时/取消原样传播，不留下脱离 caller 的采样任务。
        try {
            val result = runBlocking {
                // 两个witness是原runBlocking的子协程，与action的withTimeout互为兄弟。
                // 因此VM dump的结束等待不进入原configuration + Smart的20秒预算。
                val actionReady = CompletableDeferred<Job>(parent = coroutineContext.job)
                val actionCompletion = CompletableDeferred<Throwable?>(parent = coroutineContext.job)
                var completionHandle: DisposableHandle? = null
                val beforeDeadline = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    val actionJob = actionReady.await()
                    delay((timeoutMillis - timeoutMillis / 4).milliseconds)
                    if (!actionJob.isCompleted) record.captureThreads("scheduled-before-deadline")
                }
                val cancellationWitness = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    val cause = actionCompletion.await()
                    if (cause != null) record.captureThreads("action-job-completion-failure-observed", cause)
                }
                try {
                    val value = withTimeout(timeoutMillis.milliseconds) {
                        val actionJob = currentCoroutineContext().job
                        // 正式Job完成回调只发内存信号，绝不在action完成线程采集dump。
                        completionHandle = actionJob.invokeOnCompletion { cause -> actionCompletion.complete(cause) }
                        record.mark("scope.enter")
                        actionReady.complete(actionJob)
                        action(record)
                    }
                    record.mark("scope.returned")
                    value
                } catch (failure: Throwable) {
                    try { record.failed(failure) } catch (recordingFailure: Throwable) {
                        if (recordingFailure !== failure) failure.addSuppressed(recordingFailure)
                    }
                    throw failure
                } finally {
                    beforeDeadline.cancel()
                    actionReady.cancel()
                    if (!actionCompletion.isCompleted || actionCompletion.isCancelled) {
                        actionCompletion.cancel()
                        cancellationWitness.cancel()
                    }
                    try {
                        // Join位于withTimeout之外；正常/失败都在原caller内收齐子协程后才允许SDK rollback。
                        beforeDeadline.join()
                        cancellationWitness.join()
                    } catch (closureFailure: Throwable) {
                        record.recordingFailed("witness.close", closureFailure)
                    } finally {
                        cancellationWitness.cancel()
                        actionCompletion.cancel()
                        try { completionHandle?.dispose() } catch (closureFailure: Throwable) {
                            record.recordingFailed("completion-handler.close", closureFailure)
                        }
                    }
                }
            }
            return result
        } catch (failure: Throwable) {
            // 仍在 helper 内，JavaEnv 的 catch 尚未开始 SDK rollback；本次失败与当前dump原样保留。
            try {
                record.captureThreads("failure-observed-before-rollback", failure)
                record.attachEvidenceFailures(failure)
            } catch (evidenceFailure: Throwable) {
                if (evidenceFailure !== failure) failure.addSuppressed(evidenceFailure)
            }
            throw failure
        } finally {
            record.seal()
        }
    }
}
