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

package org.cangnova.cangjie.ide.navigation

import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.lang.LanguageCodeInsightActionHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyNavigationService
import org.cangnova.cangjie.messages.CangJieBundle
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjProperty
import org.cangnova.cangjie.psi.CjPropertyAccessor
import org.cangnova.cangjie.psi.CjTypeStatement

/**
 * 仓颉“转到父类 / 超方法声明”（`Ctrl+U` / Go to Super Method or Class）处理器。
 *
 * 光标定位按最近声明优先：函数 / 属性 / 访问器 -> 类 / 接口 / 结构体 / 枚举 / `extend`。
 * 语义计算委托给上游共享的 [CangJieHierarchyNavigationService]。
 */
class CangJieGotoSuperActionHandler : LanguageCodeInsightActionHandler {

    override fun isValidFor(editor: Editor, file: PsiFile): Boolean = file is CjFile

    override fun startInWriteAction(): Boolean = false

    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        if (DumbService.isDumb(project)) return
        val declaration = findTargetDeclaration(editor, file) ?: return
        val targets = findSuperNavigationTargets(project, declaration)
        if (targets.isEmpty()) return

        val title = chooserTitle(declaration)
        PsiTargetNavigator(targets).navigate(editor, title)
    }

    /**
     * 解析指定声明的直接父级导航目标列表，供动作执行与测试共用。
     */
    fun findSuperNavigationTargets(project: Project, declaration: CjDeclaration): List<PsiElement> {
        val service = CangJieHierarchyNavigationService.getInstanceOrNull(project) ?: return emptyList()
        return service.findDirectSuperTargets(declaration)
            .map { it.declaration.navigationElement }
            .distinct()
    }

    private fun findTargetDeclaration(editor: Editor, file: PsiFile): CjDeclaration? {
        val offset = editor.caretModel.offset
        val elementAtCaret = file.findElementAt(offset)
            ?: (if (offset > 0) file.findElementAt(offset - 1) else null)
            ?: return null

        return PsiTreeUtil.getParentOfType(
            elementAtCaret,
            CjNamedFunction::class.java,
            CjPropertyAccessor::class.java,
            CjProperty::class.java,
            CjTypeStatement::class.java,
        )
    }

    private fun chooserTitle(declaration: CjDeclaration): String = when (declaration) {
        is CjNamedFunction -> CangJieBundle.message("goto.super.chooser.function.title")
        is CjProperty, is CjPropertyAccessor -> CangJieBundle.message("goto.super.chooser.property.title")
        else -> CangJieBundle.message("goto.super.chooser.class.title")
    }
}
