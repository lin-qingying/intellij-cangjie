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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacroExpansionRequestDeduplicatorTest {

    @Test
    fun `concurrent equal requests share one provider execution`() = runBlocking {
        val deduplicator = MacroExpansionRequestDeduplicator<String, Int>()
        val executionStarted = CompletableDeferred<Unit>()
        val finishExecution = CompletableDeferred<Int>()
        var executions = 0

        val owner = async {
            deduplicator.execute("file-version", action = {
                executions++
                executionStarted.complete(Unit)
                finishExecution.await()
            })
        }
        executionStarted.await()

        val joined = async(start = CoroutineStart.UNDISPATCHED) {
            deduplicator.execute("file-version", action = {
                executions++
                0
            })
        }

        finishExecution.complete(42)
        assertEquals(42, owner.await().value)
        assertEquals(42, joined.await().value)
        assertTrue(joined.await().joinedExistingRequest)
        assertEquals(1, executions)
        assertEquals(0, deduplicator.inFlightCount)
    }

    @Test
    fun `active waiter retries when the executing caller is canceled`() = runBlocking {
        val deduplicator = MacroExpansionRequestDeduplicator<String, Int>()
        val executionStarted = CompletableDeferred<Unit>()
        var executions = 0

        val owner = launch {
            deduplicator.execute("file-version") {
                executions++
                executionStarted.complete(Unit)
                CompletableDeferred<Int>().await()
            }
        }
        executionStarted.await()

        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            deduplicator.execute("file-version") {
                executions++
                42
            }
        }

        owner.cancelAndJoin()

        val result = waiter.await()
        assertEquals(42, result.value)
        assertFalse(result.joinedExistingRequest)
        assertEquals(2, executions)
        assertEquals(0, deduplicator.inFlightCount)
    }
}
