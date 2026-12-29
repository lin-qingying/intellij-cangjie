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

package org.cangnova.cangjie.highlighter

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterProvider
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.psi.tree.IElementType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.lang.declarations.CangJieBuiltInFileType

internal class CangJieSyntaxHighlighterFactory :
    SyntaxHighlighterFactory(),
    SyntaxHighlighterProvider {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter =
        if (project != null &&
            CangJieSemanticEngineService.getInstance(project).engine == CangJieSemanticEngine.LSP
        ) {
            LspModeSyntaxHighlighter
        } else {
            CangJieHighlighter()
        }

    override fun create(fileType: FileType, project: Project?, file: VirtualFile?): SyntaxHighlighter? =
        when (fileType) {
            CangJieBuiltInFileType -> getSyntaxHighlighter(project, file)
            else -> null
        }

    /** LSP owns all visible tokens in LSP mode; keep the lexer for PSI tokenization. */
    private object LspModeSyntaxHighlighter : SyntaxHighlighter {
        override fun getHighlightingLexer() = CangJieHighlighter().highlightingLexer

        override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = emptyArray()
    }
}
