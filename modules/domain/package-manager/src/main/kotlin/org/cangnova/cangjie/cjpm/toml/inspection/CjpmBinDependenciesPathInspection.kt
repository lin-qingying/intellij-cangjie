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

package org.cangnova.cangjie.cjpm.toml.inspection

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.cjpm.CJPMConfigInspectionBundle
import org.cangnova.cangjie.cjpm.path.CjpmPathResolver
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlTable
import org.toml.lang.psi.TomlVisitor

/**
 * 检查 `[target.<triple>.bin-dependencies]` 中 `path-option` 条目引用的 `${VAR}` 环境变量
 * 是否已在当前环境中定义；未定义的条目在依赖解析时会被静默忽略，这里在编辑期直接提示。
 */
class CjpmBinDependenciesPathInspection : LocalInspectionTool() {

    override fun isAvailableForFile(file: PsiFile): Boolean =
        StringUtil.equalsIgnoreCase("cjpm.toml", file.name)

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): TomlVisitor =
        object : TomlVisitor() {
            override fun visitLiteral(element: TomlLiteral) {
                val file = element.containingFile as? TomlFile ?: return
                if (file.name != "cjpm.toml") return

                val kv = element.parent as? TomlKeyValue ?: return
                if (kv.key?.segments?.lastOrNull()?.name != PATH_OPTION_KEY) return

                val table = kv.parent as? TomlTable ?: return
                val headerText = table.header.key?.text ?: return
                if (!headerText.endsWith(BIN_DEPENDENCIES_SUFFIX)) return

                val raw = unwrapString(element.text) ?: return
                val missing = CjpmPathResolver.undefinedVariables(raw)
                if (missing.isNotEmpty()) {
                    holder.registerProblem(
                        element,
                        CJPMConfigInspectionBundle.message(
                            "problem.cjpm.path.undefined.env",
                            missing.joinToString(", ")
                        )
                    )
                }
            }
        }

    private fun unwrapString(text: String): String? = when {
        text.length >= 2 && text.startsWith("\"") && text.endsWith("\"") ->
            text.substring(1, text.length - 1)
        text.length >= 2 && text.startsWith("'") && text.endsWith("'") ->
            text.substring(1, text.length - 1)
        else -> null
    }

    override fun getShortName(): String = "CJPMBinDependenciesPathCheck"

    private companion object {
        const val PATH_OPTION_KEY = "path-option"
        const val BIN_DEPENDENCIES_SUFFIX = "bin-dependencies"
    }
}
