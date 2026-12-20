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

package org.cangnova.cangjie.macro.analysis

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.AnnotationBuilder
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.psi.MacroPsiExpansionService
import org.cangnova.cangjie.macro.service.DiagnosticLevel
import org.cangnova.cangjie.macro.service.MacroDiagnostic
import org.cangnova.cangjie.macro.service.MacroSourcePosition
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.ui.MacroExpansionPanel
import org.cangnova.cangjie.macro.ui.showMacroExpansionPopup
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression

/**
 * 宏诊断落在调用点（规格 §4：`#18` / `#19`）
 *
 * 宏内 `diagReport` 的行列号直接指向调用点；展开代码语义错误则先由 `.macrocall` 逐行锚点
 * 映回调用点，同时保留展开文本偏移供「查看展开」动作定位。
 *
 * ## 数据来源：只读缓存，不触发展开
 *
 * 诊断取自 [MacroPsiExpansionService] 的展开结果缓存（由
 * [MacroExpansionBackgroundTask] 在 `cangjie.macro.expansion.analysis.enabled` 打开时预填充）。
 * annotator **绝不**主动执行展开：daemon 线程上跑编译器进程会把编辑器拖死，
 * 缓存未命中时本 annotator 就是空操作——这与「宏展开不注入语义分析」的既有边界一致。
 *
 * ## 位置判定
 *
 * 1. 展开代码诊断通过 source anchor 标记调用点上的对应 token；
 * 2. `diagReport` 诊断使用编译器给出的调用点行列和 caret 长度；
 * 3. 位置缺失或源代码已变化时高亮整个宏调用表达式。
 *
 * 每处诊断都带一个「查看展开」的修复动作：这就是 `#19` 的「跳到展开位置」。
 */
class MacroCallSiteAnnotator : Annotator {

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val macroExpression = element as? CjMacroExpression ?: return
        val project = macroExpression.project ?: return
        if (org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService.getInstance(project).engine ==
            org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine.LSP
        ) {
            return
        }

        val result = MacroPsiExpansionService.getInstance(project).getExpansionResult(macroExpression)
            ?: return
        if (result.diagnostics.isEmpty()) return

        val expansionService = MacroPsiExpansionService.getInstance(project)

        val document = PsiDocumentManager.getInstance(project).getDocument(macroExpression.containingFile)

        for (diagnostic in result.diagnostics) {
            val relatedCalls = relatedCalls(macroExpression, result, diagnostic, expansionService, holder)
            if (relatedCalls.size > 1 && relatedCalls.first() !== macroExpression) continue

            val range = resolveRange(macroExpression, diagnostic, document)
            val message = if (relatedCalls.size > 1) {
                CangJieMacroBundle.message("macro.diagnostic.aggregate.message", diagnostic.message, relatedCalls.size)
            } else {
                messageOf(diagnostic)
            }
            val builder = holder.newAnnotation(severityOf(diagnostic.level), message)
                .range(range)

            val tooltipParts = buildList {
                diagnostic.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                    add(CangJieMacroBundle.message("macro.diagnostic.tooltip", diagnostic.message, hint))
                }
                if (relatedCalls.size > 1) {
                    val locations = relatedCalls.joinToString { call -> locationOf(call, document) }
                    add(CangJieMacroBundle.message("macro.diagnostic.aggregate.locations", locations))
                }
            }
            if (tooltipParts.isNotEmpty()) {
                builder.tooltip(tooltipParts.joinToString("\n"))
            }

            addShowExpansionFix(builder, result, diagnostic.expandedOffset, diagnostic.expandedLength, macroExpression)
            builder.create()
        }
    }

    /**
     * 诊断落到源码上的范围。
     *
     * 编译器给的是 1-based 行号和 UTF-8 字节列；映射到 IntelliJ 文档前先换算为 UTF-16 列。
     * 只在该行内取「从列开始到行尾」——与宏调用
     * 表达式相交时用交集，避免把无关代码也标成错误；交集为空（例如源码已被编辑过、
     * 行号落在宏调用之外）时退回整个调用表达式：**宁可标得大一点，也不要标错位置**。
     */
    private fun resolveRange(
        macroExpression: CjMacroExpression,
        diagnostic: MacroDiagnostic,
        document: Document?
    ): TextRange {
        val callSiteRange = macroExpression.textRange
        if (document == null) return callSiteRange

        val generatedFile = diagnostic.fileName?.endsWith(".macrocall", ignoreCase = true) == true
        val line = diagnostic.callSiteLine ?: diagnostic.line?.takeUnless { generatedFile } ?: return callSiteRange
        val column = diagnostic.callSiteColumn ?: diagnostic.column?.takeUnless { generatedFile } ?: return callSiteRange
        if (line < 1 || line > document.lineCount) return callSiteRange

        val lineIndex = line - 1
        val lineStart = document.getLineStartOffset(lineIndex)
        val lineEnd = document.getLineEndOffset(lineIndex)
        val lineText = document.getText(TextRange(lineStart, lineEnd))
        val utf16Column = MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(lineText, column.coerceAtLeast(1))
        val start = maxOf(callSiteRange.startOffset, (lineStart + utf16Column - 1).coerceAtMost(lineEnd))
        val sourceLength = diagnostic.callSiteLength ?: diagnostic.length
        val requestedEnd = sourceLength?.let { start + it.coerceAtLeast(1) } ?: lineEnd
        val end = minOf(callSiteRange.endOffset, lineEnd, requestedEnd)

        return if (start < end) TextRange(start, end) else callSiteRange
    }

    private fun severityOf(level: DiagnosticLevel): HighlightSeverity = when (level) {
        DiagnosticLevel.ERROR -> HighlightSeverity.ERROR
        DiagnosticLevel.WARNING -> HighlightSeverity.WARNING
        DiagnosticLevel.INFO -> HighlightSeverity.INFORMATION
    }

    private fun messageOf(diagnostic: MacroDiagnostic): String = diagnostic.message

    /** 相同宏和相同诊断只标注在首次调用点，其余位置汇入同一条提示；按 AnnotationSession 复用文件级宏调用索引。 */
    private fun relatedCalls(
        currentExpression: CjMacroExpression,
        currentResult: MacroExpansionResult,
        diagnostic: MacroDiagnostic,
        expansionService: MacroPsiExpansionService,
        holder: AnnotationHolder,
    ): List<CjMacroExpression> {
        val file = currentExpression.containingFile as? CjFile
            ?: return listOf(currentExpression)
        val macroIdentity = currentResult.macroName ?: currentExpression.shortName?.asString()
            ?: return listOf(currentExpression)
        val session = holder.currentAnnotationSession
        val fileCache = session.getUserData(FILE_MACRO_CALLS_CACHE_KEY)
            ?: FileMacroCallsCache(
                resultsByRange = expansionService.getExpansionResults(file)
                    .associateBy { it.startOffset to it.endOffset },
                macroExpressions = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                    .distinctBy { it.textRange.startOffset }
                    .sortedBy { it.textRange.startOffset },
            ).also { session.putUserData(FILE_MACRO_CALLS_CACHE_KEY, it) }
        return fileCache.macroExpressions
            .asSequence()
            .filter { call ->
                val result = fileCache.resultsByRange[call.textRange.startOffset to call.textRange.endOffset]
                    ?: return@filter false
                val callIdentity = result.macroName ?: call.shortName?.asString()
                callIdentity == macroIdentity && result.diagnostics.any { sameCause(it, diagnostic) }
            }
            .toList()
            .ifEmpty { listOf(currentExpression) }
    }

    private class FileMacroCallsCache(
        val resultsByRange: Map<Pair<Int, Int>, MacroExpansionResult>,
        val macroExpressions: List<CjMacroExpression>,
    )

    private companion object {
        val FILE_MACRO_CALLS_CACHE_KEY =
            com.intellij.openapi.util.Key.create<FileMacroCallsCache>("cangjie.macro.callSite.fileCache")
    }

    private fun sameCause(left: MacroDiagnostic, right: MacroDiagnostic): Boolean =
        left.level == right.level && left.message == right.message && left.hint == right.hint

    private fun locationOf(call: CjMacroExpression, document: Document?): String {
        val line = document?.getLineNumber(call.textRange.startOffset)?.plus(1)
        return line?.let { "${call.containingFile.name}:$it" } ?: call.containingFile.name
    }

    /**
     * 「查看展开」修复动作：直接弹出该宏的展开面板（`#19` 的「跳到展开位置」）。
     *
     * 用内联 `IntentionAction` 而不是注册型 intention：它只对「这条诊断」有意义，
     * 没有独立的用户入口，注册到 Intentions 列表里反而会变成一个点了没用的条目。
     */
    private fun addShowExpansionFix(
        builder: AnnotationBuilder,
        result: MacroExpansionResult,
        expandedOffset: Int?,
        expandedLength: Int?,
        sourceContext: CjMacroExpression,
    ) {
        builder.newFix(object : IntentionAction {
            override fun getText(): String = CangJieMacroBundle.message("macro.diagnostic.show.expansion")

            override fun getFamilyName(): String = CangJieMacroBundle.message("macro.diagnostic.family")

            override fun startInWriteAction(): Boolean = false

            override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = true

            override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
                val panel = MacroExpansionPanel(
                    project,
                    result,
                    expandedOffset,
                    expandedLength,
                    sourceContext,
                )
                showMacroExpansionPopup(project, panel)
            }
        })
    }
}
