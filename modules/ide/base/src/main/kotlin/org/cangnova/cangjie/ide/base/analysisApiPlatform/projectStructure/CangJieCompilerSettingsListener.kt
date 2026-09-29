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
package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure

import com.intellij.util.messages.Topic
import com.intellij.util.messages.Topic.BroadcastDirection

/**
 * 仓颉编译器设置变更监听器。
 *
 * 对位 Kotlin `KotlinCompilerSettingsListener`：
 * 编译器设置（语言版本、API 版本、附加参数等）变更时发布，
 * 语言版本设置缓存监听该 TOPIC 后自行失效。
 */
interface CangJieCompilerSettingsListener {
    fun <T> settingsChanged(oldSettings: T?, newSettings: T?)

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<CangJieCompilerSettingsListener> = Topic.create(
            "CangJie compiler settings change",
            CangJieCompilerSettingsListener::class.java,
            BroadcastDirection.TO_CHILDREN,
        )
    }
}
