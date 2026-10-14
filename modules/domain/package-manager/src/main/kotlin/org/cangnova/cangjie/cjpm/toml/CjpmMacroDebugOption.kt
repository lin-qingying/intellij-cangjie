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

package org.cangnova.cangjie.cjpm.toml

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import org.cangnova.cangjie.cjpm.CjpmConstants
import org.cangnova.cangjie.utils.invokeAndWaitIfNeeded
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlPsiFactory
import org.toml.lang.psi.TomlTable
import java.nio.file.Path

/** CJPM 的宏调试编译选项；负责合并 `package.compile-option`，避免覆盖项目已有编译参数。 */
object CjpmMacroDebugOption {
    const val OPTION = "--debug-macro"

    private val optionToken = Regex("(?<!\\S)--debug-macro(?!\\S)")
    private val optionWithTrailingWhitespace = Regex("(?<!\\S)--debug-macro(?:\\s+|$)")

    fun isEnabled(options: String): Boolean = optionToken.containsMatchIn(options)

    fun updateOptions(options: String, enabled: Boolean): String = when {
        enabled && !isEnabled(options) -> "${options.trimEnd().takeIf(String::isNotEmpty)?.plus(" ").orEmpty()}$OPTION"
        !enabled && isEnabled(options) -> optionWithTrailingWhitespace.replace(options, "").trimEnd()
        else -> options
    }

    fun updateTomlLiteralForToggle(literalText: String): String? {
        val quote = literalText.firstOrNull() ?: return null
        if (quote != '\'' && quote != '"') return null
        if (literalText.length < 2 || literalText.last() != quote) return null
        if (literalText.startsWith("$quote$quote$quote")) return null
        val options = literalText.substring(1, literalText.lastIndex)
        return "$quote${updateOptions(options, !isEnabled(options))}$quote"
    }

    /**
     * 按运行配置要求更新工作目录下的 CJPM 宏调试开关。
     *
     * 更新通过 TOML PSI 与文档写命令完成，保留其它选项、注释和未保存的编辑器内容。
     */
    fun apply(project: Project, workingDirectory: Path, enabled: Boolean) {
        val manifestPath = workingDirectory.resolve(CjpmConstants.MANIFEST_FILE)
        val manifest = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(manifestPath)
            ?: error("CJPM manifest not found: $manifestPath")
        apply(project, manifest, enabled)
    }

    fun apply(project: Project, manifest: VirtualFile, enabled: Boolean) {
        val manifestPath = manifest.path
        invokeAndWaitIfNeeded {
            val file = PsiManager.getInstance(project).findFile(manifest) as? TomlFile
                ?: error("CJPM manifest is not a TOML file: $manifestPath")
            WriteCommandAction.runWriteCommandAction(project, "Configure CangJie macro debug", null, {
                val document = PsiDocumentManager.getInstance(project).getDocument(file)
                    ?: error("CJPM manifest has no document: $manifestPath")
                PsiDocumentManager.getInstance(project).commitDocument(document)

                val packageTable = file.children.filterIsInstance<TomlTable>()
                    .firstOrNull { it.header.key?.text == "package" }
                val compileOption = packageTable?.entries
                    ?.firstOrNull { it.key?.text == "compile-option" }

                when {
                    compileOption?.value is TomlLiteral -> {
                        val literal = compileOption.value as TomlLiteral
                        val replacementText = updateTomlLiteral(literal.text, enabled)
                        if (replacementText != literal.text) {
                            literal.replace(TomlPsiFactory(project).createLiteral(replacementText))
                        }
                    }

                    compileOption != null -> error("package.compile-option must be a TOML string: $manifestPath")
                    enabled -> insertCompileOption(project, file, document, packageTable)
                    else -> Unit
                }

                PsiDocumentManager.getInstance(project).commitDocument(document)
                FileDocumentManager.getInstance().saveDocument(document)
            }, file)
        }
    }

    private fun updateTomlLiteral(literalText: String, enabled: Boolean): String {
        val quote = literalText.firstOrNull() ?: error("Invalid CJPM compile-option literal")
        require(quote == '\'' || quote == '"') { "package.compile-option must be a TOML string" }
        require(literalText.length >= 2 && literalText.last() == quote) { "Invalid CJPM compile-option literal" }
        require(!literalText.startsWith("$quote$quote$quote")) { "Multiline compile-option literals are unsupported" }

        val options = literalText.substring(1, literalText.lastIndex)
        return "$quote${updateOptions(options, enabled)}$quote"
    }

    private fun insertCompileOption(
        project: Project,
        file: TomlFile,
        document: com.intellij.openapi.editor.Document,
        packageTable: TomlTable?,
    ) {
        val tomlTables = file.children.filterIsInstance<TomlTable>()
        val insertionOffset = packageTable?.let { table ->
            tomlTables.firstOrNull { it.textRange.startOffset > table.textRange.startOffset }
                ?.textRange?.startOffset ?: document.textLength
        } ?: document.textLength

        val line = "compile-option = \"$OPTION\"\n"
        if (packageTable == null) {
            val separator = when {
                document.text.isEmpty() || document.text.endsWith("\n\n") -> ""
                document.text.endsWith("\n") -> "\n"
                else -> "\n\n"
            }
            document.insertString(document.textLength, "${separator}[package]\n$line")
            return
        }

        val prefix = if (insertionOffset > 0 && document.text[insertionOffset - 1] != '\n') "\n" else ""
        document.insertString(insertionOffset, "$prefix$line")
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }
}
