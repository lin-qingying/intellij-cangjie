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
 * The use of this software is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroLineAnchor
import org.cangnova.cangjie.macro.service.MacroSourcePosition
import org.cangnova.cangjie.macro.service.MacroSourceSnapshotValidity
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import java.awt.Dimension
import java.awt.Font
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.SwingConstants

/** Popup 关闭后释放编辑器与源文档监听器，避免预览窗口泄漏宿主资源。 */
internal fun JBPopup.disposeExpansionPanelOnClose(dispose: () -> Unit) {
    addListener(object : JBPopupListener {
        override fun onClosed(event: LightweightWindowEvent) {
            dispose()
        }
    })
}

/**
 * 展开结果过期提示。
 *
 * 源文档修改后立即把「展开结果已过期」标签变为可见，提示用户重新展开。
 * 标签使用平台警告图标与主题警告前景色，不额外绘制徽标背景。
 */
internal class MacroExpansionStaleIndicator(
    project: Project,
    filePath: String,
    expectedDocumentModificationStamp: Long?,
    private val onVisibilityChanged: () -> Unit = {},
) {
    val label: JBLabel = JBLabel(
        CangJieMacroBundle.message("macro.expansion.panel.stale"),
        MacroExpansionStyle.warningIcon,
        SwingConstants.LEADING,
    ).apply {
        iconTextGap = JBUI.scale(MacroExpansionStyle.ICON_TEXT_GAP)
        foreground = MacroExpansionStyle.warningForeground
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.stale.tooltip")
        isVisible = false
    }

    private var disposed = false
    private val sourceFile = ReadAction.compute<VirtualFile?, RuntimeException> {
        LocalFileSystem.getInstance().findFileByPath(filePath)
    }
    private val document: Document? = ReadAction.compute<Document?, RuntimeException> {
        sourceFile?.let(FileDocumentManager.getInstance()::getDocument)
    }
    private val validity = MacroSourceSnapshotValidity(
        expectedDocumentModificationStamp ?: currentDocumentModificationStamp(),
    )

    val isStale: Boolean
        get() = validity.isStale

    private fun currentDocumentModificationStamp(): Long? =
        document?.modificationStamp ?: sourceFile?.modificationStamp

    private val listener = object : DocumentListener {
        override fun beforeDocumentChange(event: DocumentEvent) = Unit

        override fun documentChanged(event: DocumentEvent) {
            validity.markStale()
            ApplicationManager.getApplication().invokeLater({
                if (!disposed) {
                    label.isVisible = true
                    onVisibilityChanged()
                }
            }, ModalityState.any())
        }
    }

    init {
        document?.addDocumentListener(listener)
        validity.observe(currentDocumentModificationStamp())
        label.isVisible = validity.isStale
        if (label.isVisible) {
            ApplicationManager.getApplication().invokeLater(onVisibilityChanged, ModalityState.any())
        }
    }

    fun dispose() {
        disposed = true
        document?.removeDocumentListener(listener)
    }
}

/**
 * 展开结果 → 源文件的定位器。
 *
 * 只做两件事：把展开结果对回源文件，并把「源文件行列号 / 偏移量」互相换算。
 * 位置换算统一走 [FileDocumentManager] 的文档（与编辑器同一份文本），
 * 不自行读盘——否则未保存的改动会让跳转落到错误位置。
 */
internal class MacroSourceNavigator private constructor(
    private val project: Project,
    private val file: VirtualFile,
    val displayName: String,
    private val sourceContext: PsiElement?,
    private val sourceDocumentModificationStamp: Long,
) {

    private fun document(): Document? = ReadAction.compute<Document?, RuntimeException> {
        FileDocumentManager.getInstance().getDocument(file)
    }

    /** 展开结果必须仍对应当前源文档版本，旧 source anchor 不能映到已编辑文本。 */
    private fun isSourceSnapshotCurrent(): Boolean =
        (document()?.modificationStamp ?: file.modificationStamp) == sourceDocumentModificationStamp

    /** 选择本次展开的宏调用 PSI；编辑结果过期时仍保留源文件上下文，保证模块/包作用域可用。 */
    fun expansionContext(result: MacroExpansionResult): PsiElement? =
        ReadAction.compute<PsiElement?, RuntimeException> {
            val sourceFile = PsiManager.getInstance(project).findFile(file) as? CjFile ?: return@compute null
            val exactCall = PsiTreeUtil.findChildrenOfType(sourceFile, CjMacroExpression::class.java)
                .singleOrNull { expression ->
                    expression.textRange.startOffset == result.startOffset &&
                        expression.textRange.endOffset == result.endOffset
                }
            if (exactCall != null) return@compute exactCall

            val suppliedContext = sourceContext?.takeIf(PsiElement::isValid)
            if (suppliedContext is CjMacroExpression &&
                suppliedContext.textRange.startOffset == result.startOffset &&
                suppliedContext.textRange.endOffset == result.endOffset
            ) {
                return@compute suppliedContext
            }
            suppliedContext?.containingFile ?: sourceFile
        }

    /** 返回 source anchor 落入当前宏调用范围的展开文本行。 */
    fun expandedLinesMappedToCallSite(
        result: MacroExpansionResult,
        lineAnchors: List<MacroLineAnchor> = result.lineAnchors,
    ): List<Int> {
        if (!isSourceSnapshotCurrent()) return emptyList()
        val sourceDocument = document() ?: return emptyList()
        return lineAnchors.mapIndexedNotNull { expandedLine, anchor ->
            if (anchor.sourceLine !in 1..sourceDocument.lineCount || anchor.sourceColumn < 1) {
                return@mapIndexedNotNull null
            }
            val sourceLine = anchor.sourceLine - 1
            val lineStart = sourceDocument.getLineStartOffset(sourceLine)
            val lineEnd = sourceDocument.getLineEndOffset(sourceLine)
            val lineText = sourceDocument.getText(TextRange(lineStart, lineEnd))
            val utf16Column = MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(lineText, anchor.sourceColumn)
            val sourceOffset = lineStart + utf16Column - 1
            if (sourceOffset !in lineStart..lineEnd) return@mapIndexedNotNull null
            expandedLine.takeIf { sourceOffset in result.startOffset..result.endOffset }
        }
    }

    /** 偏移量 → 行号（1-based）；文档不可得时回落到 0。 */
    fun lineOf(offset: Int): Int {
        val document = document() ?: return 0
        return document.getLineNumber(offset.coerceIn(0, document.textLength)) + 1
    }

    /** UTF-16 文档偏移 → UTF-8 字节列（1-based）；文档不可得时回落到 0。 */
    fun columnOf(offset: Int): Int {
        val document = document() ?: return 0
        val safeOffset = offset.coerceIn(0, document.textLength)
        val lineStart = document.getLineStartOffset(document.getLineNumber(safeOffset))
        val lineText = document.getText(TextRange(lineStart, safeOffset))
        return MacroSourcePosition.utf8ByteColumnFromUtf16Column(lineText, lineText.length + 1)
    }

    /**
     * 跳到源文件的指定行列（1-based）。
     *
     * 越界列夹到行尾；文档版本与展开输入不符时拒绝使用旧锚点。
     */
    fun navigateTo(line: Int, column: Int) {
        if (!isSourceSnapshotCurrent()) return
        val document = document() ?: return
        if (document.lineCount == 0) return
        val targetLine = (line - 1).coerceIn(0, document.lineCount - 1)
        val lineStart = document.getLineStartOffset(targetLine)
        val lineEnd = document.getLineEndOffset(targetLine)
        val lineText = document.getText(TextRange(lineStart, lineEnd))
        val utf16Column = MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(lineText, column.coerceAtLeast(1))
        val offset = (lineStart + utf16Column - 1).coerceAtMost(lineEnd)
        OpenFileDescriptor(project, file, offset).navigate(true)
    }

    companion object {
        fun forResult(
            project: Project,
            result: MacroExpansionResult,
            sourceContext: PsiElement? = null,
        ): MacroSourceNavigator? {
            return ReadAction.compute<MacroSourceNavigator?, RuntimeException> {
                val context = sourceContext?.takeIf(PsiElement::isValid)
                val file = context?.containingFile?.virtualFile
                    ?: LocalFileSystem.getInstance().findFileByPath(result.filePath)
                    ?: return@compute null
                val sourceDocumentModificationStamp = result.sourceDocumentModificationStamp
                    ?: FileDocumentManager.getInstance().getDocument(file)?.modificationStamp
                    ?: file.modificationStamp
                MacroSourceNavigator(project, file, file.name, context, sourceDocumentModificationStamp)
            }
        }
    }
}

/** 以可选择、只读文本显示宏函数在编译期写入 stdout 的内容。 */
internal class MacroExecutionLogDialog(
    project: Project,
    private val output: String,
) : DialogWrapper(project, true) {
    init {
        title = CangJieMacroBundle.message("macro.expansion.panel.execution.log.title")
        init()
    }

    override fun createCenterPanel(): JComponent = JBScrollPane(
        JTextArea(output).apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
            caretPosition = 0
        }
    ).apply {
        preferredSize = Dimension(760, 420)
    }
}

internal fun showMacroExecutionLog(project: Project, output: String) {
    MacroExecutionLogDialog(project, output).show()
}
