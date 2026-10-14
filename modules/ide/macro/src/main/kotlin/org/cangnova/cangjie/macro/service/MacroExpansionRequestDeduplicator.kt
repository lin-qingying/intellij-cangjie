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

package org.cangnova.cangjie.macro.service

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap

/** 同一文件版本、位置与选项组合的并发展开共享一个执行结果。 */
internal class MacroExpansionRequestDeduplicator<K, V> {

    private val inFlight = ConcurrentHashMap<K, CompletableDeferred<V>>()

    /** 正在执行或等待的唯一请求数，用于服务诊断快照。 */
    val inFlightCount: Int
        get() = inFlight.size

    /**
     * 等待已有请求时，调用方取消只结束它自己的等待；执行方取消后，仍活动的等待者会竞争重试。
     */
    suspend fun execute(key: K, action: suspend () -> V): SharedRequestResult<V> {
        while (true) {
            currentCoroutineContext().ensureActive()
            ProgressManager.checkCanceled()

            val pending = CompletableDeferred<V>()
            val shared = inFlight.putIfAbsent(key, pending)
            if (shared != null) {
                try {
                    return SharedRequestResult(shared.await(), joinedExistingRequest = true)
                } catch (canceled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                } catch (canceled: ProcessCanceledException) {
                    currentCoroutineContext().ensureActive()
                    ProgressManager.checkCanceled()
                }
                continue
            }

            try {
                val value = action()
                pending.complete(value)
                return SharedRequestResult(value, joinedExistingRequest = false)
            } catch (failure: Throwable) {
                pending.completeExceptionally(failure)
                throw failure
            } finally {
                inFlight.remove(key, pending)
            }
        }
    }
}

/** 展开请求的共享结果，以及当前调用是否加入了已有执行。 */
internal data class SharedRequestResult<T>(
    val value: T,
    val joinedExistingRequest: Boolean,
)
