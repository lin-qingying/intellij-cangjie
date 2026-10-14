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

package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.cjpm.toml.CjpmMacroDebugOption
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlPsiFactory
import org.toml.lang.psi.TomlTable

/** 在当前 CJPM 包配置中切换 `--debug-macro`，供后续 CJPM 构建使用。 */
class ToggleMacroDebugBuildOptionAction : DumbAwareAction(
    CangJieMacroBundle.message("macro.debug.build.enable")
) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val literal = packageCompileOption(event.getData(CommonDataKeys.PSI_FILE))
        val options = literal?.text?.let(::literalContents)
        event.presentation.isVisible = options != null
        event.presentation.isEnabled = options != null
        if (options != null) {
        event.presentation.text = CangJieMacroBundle.message(
                if (CjpmMacroDebugOption.isEnabled(options)) {
                    "macro.debug.build.disable"
                } else {
                    "macro.debug.build.enable"
                }
            )
        }
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val literal = packageCompileOption(event.getData(CommonDataKeys.PSI_FILE)) ?: return
        val replacementText = CjpmMacroDebugOption.updateTomlLiteralForToggle(literal.text) ?: return
        val replacement = TomlPsiFactory(project).createLiteral(replacementText)
        WriteCommandAction.runWriteCommandAction(project, "Toggle CangJie macro debug build option", null, {
            literal.replace(replacement)
        }, literal.containingFile)
    }

    private fun packageCompileOption(file: PsiFile?): TomlLiteral? {
        if (file !is TomlFile || file.name != "cjpm.toml") return null

        val packageTable = file.children.filterIsInstance<TomlTable>()
            .firstOrNull { it.header.key?.text == "package" }
            ?: return null
        val keyValue = packageTable.entries.firstOrNull { it.key?.text == "compile-option" }
            ?: return null
        return keyValue.value as? TomlLiteral
    }

    private fun literalContents(text: String): String? {
        val quote = text.firstOrNull() ?: return null
        if (quote != '\'' && quote != '"') return null
        if (text.length < 2 || text.last() != quote || text.startsWith("$quote$quote$quote")) return null
        return text.substring(1, text.lastIndex)
    }
}
