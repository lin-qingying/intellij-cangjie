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

package org.cangnova.cangjie.ide.completion

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiDocumentManager
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * 撤销：宿主 light fixture 内的**夹具事实**（任务 14.2① 与 14.5 的 undo 项）。
 *
 * 实测结论（2026-10-11，磁盘真实文件 + 真编辑器）：这个夹具里**任何**命令内文档改动都撤不回来——
 * 对照组（普通 `WriteCommandAction` 编辑）与补全插入一样，经编辑器动作 `ACTION_UNDO` 与
 * `UndoManager.undo(FileEditor)` 两种触发都不回退。此前只在内存 light 文档上观测到同一现象
 * （见 14.2① 的探针记录），换成物理文件后结论不变。
 *
 * 因此「撤销不回退」**既不能当作补全的缺陷证据，也不能当作通过证据**；真机撤销验收归 14.5。
 * 本类把这条夹具事实钉死：哪天平台或夹具把撤销修好了，这两条会失败，届时把它翻成真正的验收用例
 * （判据应为「撤销后文档逐字回到补全前」）。逐条证据见
 * `openspec/changes/align-cangjie-completion-with-kotlin-k2/verification-14.5-plugin-verifier.md`。
 */
class CangJieCompletionUndoOnFileTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    /** 经编辑器动作 `ACTION_UNDO`（用户按 Ctrl+Z 走的那条）：普通编辑与补全插入都不回退。 */
    fun testUndoViaEditorActionIsInertForPlainEditAndCompletion() {
        val (plainBefore, plainAfter) = plainEdit()
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertUndoWasInert("普通命令编辑 + ACTION_UNDO", plainBefore, plainAfter)

        val (completionBefore, completionAfter) = acceptCompletion()
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertUndoWasInert("补全插入 + ACTION_UNDO", completionBefore, completionAfter)
    }

    /** 经 `UndoManager` + 文件管理器里真实的 `FileEditor` 触发：同样不回退。 */
    fun testUndoViaUndoManagerIsInertForPlainEditAndCompletion() {
        val (plainBefore, plainAfter) = plainEdit()
        undoViaManager()
        assertUndoWasInert("普通命令编辑 + UndoManager", plainBefore, plainAfter)

        val (completionBefore, completionAfter) = acceptCompletion()
        undoViaManager()
        assertUndoWasInert("补全插入 + UndoManager", completionBefore, completionAfter)
    }

    /** 断言撤销触发之后文本仍停在编辑后（即撤销未生效）。 */
    private fun assertUndoWasInert(label: String, before: String, after: String) {
        assertNotEquals(illegal = before, actual = after, message = "前置条件（$label）：编辑必须真的写入文档")
        assertEquals(
            expected = after,
            actual = myFixture.file.text,
            message = "夹具事实（$label）：撤销在本夹具内不生效，文本仍停在编辑后——不是补全的缺陷证据，真机验收归 14.5",
        )
    }

    /** 经 `UndoManager` 触发撤销（`EditorImpl` 不是 `FileEditor`，须从文件管理器取）。 */
    private fun undoViaManager() {
        val editors = FileEditorManager.getInstance(project).getAllEditors(myFixture.file.virtualFile)
        assertTrue(editors.isNotEmpty(), "夹具必须为被测文件提供 FileEditor")
        UndoManager.getInstance(project).undo(editors[0])
    }

    /** 在物理文件上做一次普通写命令编辑；返回（编辑前, 编辑后）。 */
    private fun plainEdit(): Pair<String, String> {
        val source = """
            package undo.control

            let value = 1
        """.trimIndent()
        val file = myFixture.tempDirFixture.createFile("undo/Control.cj", source)
        myFixture.configureFromExistingVirtualFile(file)
        val before = myFixture.file.text

        WriteCommandAction.runWriteCommandAction(project) {
            val document = myFixture.editor.document
            document.insertString(document.textLength, """let other = 2
""")
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
        return before to myFixture.file.text
    }

    /** 在物理文件上接受一次补全候选；返回（补全前, 补全后）。 */
    private fun acceptCompletion(): Pair<String, String> {
        val source = """
            package undo.sample

            func compute(limit: Int64): Int64 {
                let total = limit
                return 
            }
        """.trimIndent()
        val file = myFixture.tempDirFixture.createFile("undo/Undo.cj", source)
        myFixture.configureFromExistingVirtualFile(file)

        // 把光标放到 `return ` 之后（空前缀，多候选 → 弹 lookup）。
        val offset = myFixture.file.text.indexOf("return ") + "return ".length
        myFixture.editor.caretModel.moveToOffset(offset)
        val before = myFixture.file.text

        myFixture.completeAfterAnalysisReady()
        if (myFixture.lookup != null) {
            myFixture.finishLookup('\n')
        }
        return before to myFixture.file.text
    }
}
