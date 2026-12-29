/*
 * Copyright 2025 LinQingYing. and contributors.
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

package org.cangnova.cangjie.run.compat

import com.intellij.build.FilePosition
import com.intellij.build.events.FinishEvent
import com.intellij.build.events.FileMessageEvent
import com.intellij.build.events.OutputBuildEvent
import com.intellij.build.events.BuildEventsNls
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.StartEvent
import com.intellij.execution.process.ProcessOutputType
import org.jetbrains.annotations.Nls

/**
 * IntelliJ Platform 261 的构建事件创建适配层。
 *
 * 261 将必需字段移至工厂方法参数，其余可选字段仍由 Builder 设置。
 */

/**
 * 创建 StartEvent
 */
fun createStartEvent(
    id: Any,
    parentId: Any?,
    eventTime: Long,
    @BuildEventsNls.Message message: String
): StartEvent {
    return StartEvent.builder(id, message)
        .withParentId(parentId)
        .withTime(eventTime)
        .build()
}

/**
 * 创建 FinishEvent
 */
fun createFinishEvent(
    id: Any,
    parentId: Any?,
    eventTime: Long,
    @BuildEventsNls.Message message: String,
    result: com.intellij.build.events.EventResult
): com.intellij.build.events.FinishEvent {
    return FinishEvent.builder(id, message, result)
        .withParentId(parentId)
        .withTime(eventTime)
        .build()
}

/**
 * 创建 FileMessageEvent
 */
fun createFileMessageEvent(
    parentId: Any,
    kind: MessageEvent.Kind,
    @BuildEventsNls.Title group: String,
    @BuildEventsNls.Message message: String,
    @Nls detailedMessage: String?,
    filePosition: FilePosition
): MessageEvent {
    return FileMessageEvent.builder(message, kind, filePosition)
        .withParentId(parentId)
        .withGroup(group)
        .withDescription(detailedMessage)
        .build()
}

/**
 * 创建 OutputBuildEvent
 */
fun createOutputBuildEvent(
    parentId: Any,
    @BuildEventsNls.Message message: String,
    stdOut: Boolean
): com.intellij.build.events.BuildEvent {
    return OutputBuildEvent.builder(message)
        .withParentId(parentId)
        .withOutputType(if (stdOut) ProcessOutputType.STDOUT else ProcessOutputType.STDERR)
        .build()
}
