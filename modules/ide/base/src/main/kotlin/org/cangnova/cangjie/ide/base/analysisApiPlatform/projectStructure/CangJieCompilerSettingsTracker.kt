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

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SimpleModificationTracker
import org.cangnova.cangjie.project.CANGJIE_SETTINGS_TOPIC
import org.cangnova.cangjie.project.CjProjectSettingsBase
import org.cangnova.cangjie.project.CjSettingsListener
import org.cangnova.cangjie.project.SettingsChangedEventBase
import org.cangnova.cangjie.toolchain.api.CANGJIE_PROJECT_SDK_CONFIG_TOPIC
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfigChangedEvent
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfigListener

/**
 * 仓颉编译器设置修改跟踪器。
 *
 * 对位 Kotlin `KotlinCompilerSettingsTracker`：
 * 语言版本设置（以及其缓存）在项目级设置或项目 SDK 变更后必须失效，
 * 这里以统一 tracker 承接两类变更来源。
 */
@Service(Service.Level.PROJECT)
class CangJieCompilerSettingsTracker(project: Project) : SimpleModificationTracker(), Disposable {
    init {
        project.messageBus.connect(this).apply {
            subscribe(
                CANGJIE_SETTINGS_TOPIC,
                object : CjSettingsListener {
                    override fun <T : CjProjectSettingsBase<T>> settingsChanged(e: SettingsChangedEventBase<T>) {
                        incModificationCount()
                    }
                }
            )
            subscribe(
                CANGJIE_PROJECT_SDK_CONFIG_TOPIC,
                object : CjProjectSdkConfigListener {
                    override fun projectSdkChanged(event: CjProjectSdkConfigChangedEvent) {
                        incModificationCount()
                    }
                }
            )
        }
    }

    override fun dispose() {}

    companion object {
        @JvmStatic
        fun getInstance(project: Project): CangJieCompilerSettingsTracker = project.service()
    }
}
