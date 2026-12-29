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

package org.cangnova.cangjie.ide.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.analysis.isInjectedFileShouldBeAnalyzed
import org.cangnova.cangjie.highlighter.CangJieUnusedHighlightingProcessor
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.psi.CjFile

/**
 * 仓颉未使用声明检查（`CangJieUnusedSymbol`）。
 *
 * 作为仓颉自有的整文件 `LocalInspectionTool` 运行，同时驱动：
 * 1. 编辑器中的灰显样式（`LIKE_UNUSED_SYMBOL` / `NOT_USED_ELEMENT_ATTRIBUTES`）与悬停提示；
 * 2. Problems 面板与 `Inspect Code` 批处理报告；
 * 3. 安全删除（Safe Delete）等快捷修复。
 *
 * 不依赖 Kotlin 等第三方语言插件的 `UnusedSymbol` 检查注册。
 */
class CangJieUnusedSymbolInspection : LocalInspectionTool() {
    override fun getShortName(): String = SHORT_NAME

    override fun runForWholeFile(): Boolean = true

    override fun checkFile(
        file: PsiFile,
        manager: InspectionManager,
        isOnTheFly: Boolean,
    ): Array<ProblemDescriptor>? {
        if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return null
        if (file !is CjFile || file.isCompiled) return null
        if (file.sourceKind == org.cangnova.cangjie.CjSourceKind.MACRO_CALL ||
            org.cangnova.cangjie.CjSourceKind.isMacroCallOutputFileName(file.name)
        ) {
            return null
        }

        val viewProvider = file.viewProvider
        val isInjection = InjectedLanguageManager.getInstance(file.project).isInjectedViewProvider(viewProvider)
        if (isInjection && !viewProvider.isInjectedFileShouldBeAnalyzed) {
            return null
        }

        val problems = CangJieUnusedHighlightingProcessor(file, this).collectUnusedDeclarations()
        if (problems.isEmpty()) return ProblemDescriptor.EMPTY_ARRAY

        return problems.map { problem ->
            manager.createProblemDescriptor(
                problem.element,
                problem.message,
                isOnTheFly,
                problem.quickFixes.toTypedArray(),
                ProblemHighlightType.LIKE_UNUSED_SYMBOL,
            )
        }.toTypedArray()
    }

    companion object {
        const val SHORT_NAME: String = "CangJieUnusedSymbol"
    }
}
