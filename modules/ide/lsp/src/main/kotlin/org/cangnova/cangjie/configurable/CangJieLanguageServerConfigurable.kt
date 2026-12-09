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

package org.cangnova.cangjie.configurable

import org.cangnova.cangjie.messages.CangJieBundle
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.lsp.CangJieLspEngineController
import org.cangnova.cangjie.messages.CangJieUiBundle
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.MutableProperty
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.panel


class CangJieLanguageServerConfigurable(override val project: Project) :
    CjConfigurableBase(project, CangJieBundle.message("CangJie.languageServer")), Configurable.NoScroll {

    private val engineSettings = CangJieSemanticEngineService.getInstance(project)
    private var selectedEngine = engineSettings.engine

    override fun createPanel(): DialogPanel = panel {
        group(CangJieUiBundle.message("cangJie.languageServer.engine.group")) {
            buttonsGroup {
                row {
                    radioButton(
                        CangJieUiBundle.message("cangJie.languageServer.engine.cfir"),
                        CangJieSemanticEngine.CFIR,
                    ).comment(CangJieUiBundle.message("cangJie.languageServer.engine.cfir.description"))
                }
                row {
                    radioButton(
                        CangJieUiBundle.message("cangJie.languageServer.engine.lsp"),
                        CangJieSemanticEngine.LSP,
                    ).comment(CangJieUiBundle.message("cangJie.languageServer.engine.lsp.description"))
                }
            }
                .bind(
                    object : MutableProperty<CangJieSemanticEngine> {
                        override fun get(): CangJieSemanticEngine = selectedEngine

                        override fun set(value: CangJieSemanticEngine) {
                            selectedEngine = value
                        }
                    },
                )
            row {
                comment(CangJieUiBundle.message("cangJie.languageServer.engine.status"))
                }
            }
        }

    override fun isModified(): Boolean = super.isModified()

    override fun reset() {
        selectedEngine = engineSettings.engine
        super.reset()
    }

    override fun apply() {
        super.apply()
        if (selectedEngine == engineSettings.engine) return

        CangJieLspEngineController.getInstance(project)
        engineSettings.select(selectedEngine)
        DaemonCodeAnalyzer.getInstance(project).restart()
    }

}
