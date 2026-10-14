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

package org.cangnova.cangjie.debugger.macro

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.xdebugger.XSourcePosition
import java.nio.file.Path

/**
 * 在调试器停在编译器生成的 `.macrocall` 展开代码时，维护展开文件与原始源码之间的双向光标映射。
 *
 * 调试器仍以展开文件作为真实执行位置；本服务只同步两个编辑器的光标，不改写栈帧、断点或调试协议位置。
 */
class MacroDebugPositionSynchronizer(private val project: Project) : Disposable {
    private data class EditorPair(
        val expansionFile: VirtualFile,
        val sourceFile: VirtualFile,
        var sourceFileName: String,
        var blocks: List<MacroCallSourceMapping.Block>,
        val sourceEditor: Editor,
        val expansionEditor: Editor,
        val disposable: Disposable,
        var updatingCaret: Boolean = false,
    )

    private var editorPair: EditorPair? = null

    /** 从当前暂停栈帧的位置建立映射，并让另一侧编辑器跟随。 */
    fun updateFromDebugPosition(position: XSourcePosition?) {
        val application = ApplicationManager.getApplication()
        val update = Runnable {
            if (project.isDisposed) return@Runnable
            val file = position?.file
            if (file == null) {
                clearEditorPair()
                return@Runnable
            }

            when (file.extension?.lowercase()) {
                MACRO_CALL_EXTENSION -> connectFromExpansion(file, position)
                CANGJIE_EXTENSION -> connectFromSource(file, position)
                else -> clearEditorPair()
            }
        }
        if (application.isDispatchThread) {
            update.run()
        } else {
            application.invokeLater(update, ModalityState.any())
        }
    }

    override fun dispose() {
        clearEditorPair()
    }

    private fun connectFromExpansion(expansionFile: VirtualFile, position: XSourcePosition) {
        val text = FileDocumentManager.getInstance().getDocument(expansionFile)?.text ?: return
        val blocks = MacroCallSourceMapping.parse(text)
        val anchor = MacroCallSourceMapping.mapExpansionPosition(
            blocks,
            line = position.line + 1,
            column = position.offset.coerceAtLeast(0) - expansionFileLineStart(expansionFile, position) + 1,
        ) ?: return
        val sourceFile = resolveSourceFile(expansionFile, anchor.sourceFileName) ?: return
        val pair = openEditorPair(expansionFile, sourceFile, anchor.sourceFileName, blocks) ?: return
        moveCaret(pair.sourceEditor, anchor.sourceLine, anchor.sourceColumn)
    }

    private fun connectFromSource(sourceFile: VirtualFile, position: XSourcePosition) {
        val pair = editorPair ?: return
        if (pair.sourceFile != sourceFile) {
            clearEditorPair()
            return
        }
        val sourceLine = position.line.coerceIn(0, pair.sourceEditor.document.lineCount - 1)
        val sourceColumn = position.offset - pair.sourceEditor.document.getLineStartOffset(sourceLine) + 1
        val mapped = mapSourcePosition(pair, sourceLine + 1, sourceColumn) ?: return
        moveCaret(pair.expansionEditor, mapped.expansionLine, mapped.expansionColumn)
    }

    private fun openEditorPair(
        expansionFile: VirtualFile,
        sourceFile: VirtualFile,
        sourceFileName: String,
        blocks: List<MacroCallSourceMapping.Block>,
    ): EditorPair? {
        val fileEditorManager = FileEditorManager.getInstance(project)
        fileEditorManager.openFile(sourceFile, false)
        fileEditorManager.openFile(expansionFile, false)
        val sourceEditor = fileEditorManager.getEditors(sourceFile).filterIsInstance<TextEditor>().firstOrNull()?.editor
            ?: return null
        val expansionEditor = fileEditorManager.getEditors(expansionFile).filterIsInstance<TextEditor>().firstOrNull()?.editor
            ?: return null

        val previous = editorPair
        if (previous?.sourceFile == sourceFile && previous.expansionFile == expansionFile &&
            previous.sourceEditor === sourceEditor && previous.expansionEditor === expansionEditor
        ) {
            previous.sourceFileName = sourceFileName
            previous.blocks = blocks
            return previous
        }

        clearEditorPair()
        val pair = EditorPair(
            expansionFile = expansionFile,
            sourceFile = sourceFile,
            sourceFileName = sourceFileName,
            blocks = blocks,
            sourceEditor = sourceEditor,
            expansionEditor = expansionEditor,
            disposable = Disposer.newDisposable("CangJie macro debug editor synchronization"),
        )
        pair.sourceEditor.caretModel.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                if (editorPair !== pair || pair.updatingCaret) return
                mapSourcePosition(pair, event.newPosition.line + 1, event.newPosition.column + 1)
                    ?.let { moveCaret(pair.expansionEditor, it.expansionLine, it.expansionColumn) }
            }
        }, pair.disposable)
        pair.expansionEditor.caretModel.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                if (editorPair !== pair || pair.updatingCaret) return
                MacroCallSourceMapping.mapExpansionPosition(
                    pair.blocks,
                    line = event.newPosition.line + 1,
                    column = event.newPosition.column + 1,
                )?.let { moveCaret(pair.sourceEditor, it.sourceLine, it.sourceColumn) }
            }
        }, pair.disposable)
        editorPair = pair
        return pair
    }

    private fun mapSourcePosition(
        pair: EditorPair,
        sourceLine: Int,
        sourceColumn: Int,
    ): MacroCallSourceMapping.Position? {
        val relevantBlocks = pair.blocks.filter { block ->
            sameSourceFileName(block.sourceFileName, pair.sourceFileName)
        }
        return MacroCallSourceMapping.mapSourcePosition(
            relevantBlocks,
            sourceFileName = pair.sourceFileName,
            line = sourceLine,
            column = sourceColumn,
            preferredExpansionLine = pair.expansionEditor.caretModel.logicalPosition.line + 1,
        )
    }

    private fun resolveSourceFile(expansionFile: VirtualFile, sourceFileName: String): VirtualFile? {
        val pathText = sourceFileName.replace('\\', '/')
        val path = runCatching { Path.of(pathText) }.getOrNull()
        val candidates = linkedSetOf<VirtualFile>()
        if (path?.isAbsolute == true) {
            LocalFileSystem.getInstance().findFileByPath(path.normalize().toString())?.let(candidates::add)
        } else {
            project.basePath?.let { basePath ->
                val projectRelative = runCatching { Path.of(basePath).resolve(pathText).normalize().toString() }.getOrNull()
                projectRelative?.let { LocalFileSystem.getInstance().findFileByPath(it) }?.let(candidates::add)
            }
            expansionFile.parent?.findFileByRelativePath(pathText)?.let(candidates::add)
        }
        if (candidates.size > 1) {
            LOG.warn("Macro source path '$sourceFileName' resolves to multiple files; position synchronization is skipped")
            return null
        }
        return candidates.singleOrNull()
    }

    private fun moveCaret(editor: Editor, line: Int, column: Int) {
        if (editor.isDisposed) return
        val document = editor.document
        if (document.lineCount == 0) return
        val lineIndex = (line - 1).coerceIn(0, document.lineCount - 1)
        val lineStart = document.getLineStartOffset(lineIndex)
        val columnOffset = (column - 1).coerceIn(0, document.getLineEndOffset(lineIndex) - lineStart)
        val pair = editorPair ?: return
        pair.updatingCaret = true
        try {
            editor.caretModel.moveToLogicalPosition(LogicalPosition(lineIndex, columnOffset))
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        } finally {
            pair.updatingCaret = false
        }
    }

    private fun clearEditorPair() {
        val previous = editorPair ?: return
        editorPair = null
        Disposer.dispose(previous.disposable)
    }

    private fun expansionFileLineStart(file: VirtualFile, position: XSourcePosition): Int {
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return 0
        val line = position.line.coerceIn(0, document.lineCount - 1)
        return document.getLineStartOffset(line)
    }

    private fun sameSourceFileName(left: String, right: String): Boolean =
        normalizePath(left).equals(normalizePath(right), ignoreCase = true)

    private fun normalizePath(path: String): String = path.replace('\\', '/').trimEnd('/').lowercase()

    companion object {
        private const val MACRO_CALL_EXTENSION = "macrocall"
        private const val CANGJIE_EXTENSION = "cj"
        private val LOG = Logger.getInstance(MacroDebugPositionSynchronizer::class.java)

        @JvmStatic
        fun getInstance(project: Project): MacroDebugPositionSynchronizer =
            project.getService(MacroDebugPositionSynchronizer::class.java)
    }
}
