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

package org.cangnova.cangjie.ide.documentation

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.documentation.InlineDocumentation
import com.intellij.platform.backend.documentation.InlineDocumentationProvider
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.psi.PsiDocCommentBase
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.lexer.cdoc.psi.CDoc
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjQualifiedExpression
import org.cangnova.cangjie.psi.CjSimpleNameExpression

/**
 * 仓颉 PSI 到文档 target 的主入口。
 *
 * 该入口与 Kotlin K2 一样走 `platform.backend.documentation.*`，
 * 让 IDE 文档系统统一基于 target 工作，而不是继续挂接旧式
 * `lang.documentationProvider` 单点接口。
 */
class CangJiePsiDocumentationTargetProvider : PsiDocumentationTargetProvider {
    override fun documentationTarget(element: PsiElement, originalElement: PsiElement?): DocumentationTarget? {
        if (!element.language.`is`(CangJieLanguage)) return null

        val elementCall = callAtSourceElement(element)
        val originalCall = originalElement?.let(::callAtSourceElement)
        // DocumentationTargetProvider may pass the call as the element while its original
        // PSI belongs to an enclosing declaration. Keep the call supplied by this request;
        // using an unrelated original call can redirect QuickDoc to the enclosing constructor.
        val sourceCall = elementCall
            ?: originalCall
            ?: caretCall(element, originalElement)
        DOCUMENTATION_PROVIDER_TRACE.info(
            "element=${element.javaClass.simpleName}:${element.text.take(60)} " +
                "original=${originalElement?.javaClass?.simpleName}:${originalElement?.text?.take(60)} " +
                "originalCall=${originalCall?.call?.text} caretCall=${sourceCall?.call?.text}",
        )
        if (sourceCall != null) {
            return CangJieDocumentationTarget(sourceCall.call, sourceCall.element)
        }

        return CangJieDocumentationTarget(element, originalElement)
    }

    /** IntelliJ 可把鼠标下引用提升为其 enclosing declaration；保留调用点语义 target。 */
    private fun callAtSourceElement(element: PsiElement): HoveredCall? {
        val offset = element.textRange.startOffset
        val call = PsiTreeUtil.getParentOfType(element, CjCallExpression::class.java, false)
            ?.takeIf { it.hasCalleeAt(offset) }
            ?: return null
        return HoveredCall(call, element)
    }

    /** caret 与鼠标悬停在同一调用时，平台提升的 enclosing declaration 仍保留调用语义。 */
    private fun caretCall(element: PsiElement, originalElement: PsiElement?): HoveredCall? {
        val project = element.project
        val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return null
        val offset = editor.caretModel.offset
        val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) ?: return null
        val leaf = file.findElementAt(offset.coerceAtMost((editor.document.textLength - 1).coerceAtLeast(0)))
            ?: return null
        val hoveredCall = callAtSourceElement(leaf) ?: return null
        val elementOwnsCall = element === hoveredCall.call || PsiTreeUtil.isAncestor(element, hoveredCall.call, false)
        val originalSharesQualifiedCall = originalElement?.let { source ->
            val qualifiedExpression = PsiTreeUtil.getParentOfType(source, CjQualifiedExpression::class.java, true)
            qualifiedExpression != null && PsiTreeUtil.isAncestor(qualifiedExpression, hoveredCall.call, false)
        } == true
        return hoveredCall.takeIf {
            elementOwnsCall || originalSharesQualifiedCall
        }
    }

    private data class HoveredCall(val call: CjCallExpression, val element: PsiElement)
}

private val DOCUMENTATION_PROVIDER_TRACE =
    Logger.getInstance("org.cangnova.cangjie.ide.documentation.CangJiePsiDocumentationTargetProvider")

/**
 * `DocumentationTargetProvider` 负责 file/offset 侧无法安全依赖引用解析的入口。
 *
 * 常规声明由 `PsiDocumentationTargetProvider` 处理。调用表达式则从 caret PSI 直接建 target，
 * 避免 IntelliJ 为 Quick Documentation 在 EDT 同步调用仓颉引用解析；修饰符也由该入口补齐。
 */
class CangJieDocumentationTargetProvider : DocumentationTargetProvider {
    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        val element = file.findElementAt(offset) ?: return emptyList()
        if (element.isModifier()) return arrayListOf(CangJieDocumentationTarget(element, element))

        val call = PsiTreeUtil.getParentOfType(element, CjCallExpression::class.java, false)
            ?.takeIf { it.hasCalleeAt(offset) }
            ?: return emptyList()
        return arrayListOf(CangJieDocumentationTarget(call, element))
    }
}

private fun CjCallExpression.hasCalleeAt(offset: Int): Boolean {
    val callee = referenceExpression
        ?: (calleeExpression as? CjQualifiedExpression)?.selectorExpression as? CjSimpleNameExpression
        ?: return false
    return callee.textRange.containsOffset(offset)
}

private class CangJieInlineDocumentation(
    private val comment: CDoc,
    private val declaration: CjDeclaration,
) : InlineDocumentation {
    override fun getDocumentationRange(): TextRange = comment.textRange

    override fun getDocumentationOwnerRange(): TextRange? = declaration.textRange

    override fun renderText(): String? = renderDocumentation(declaration)?.body

    override fun getOwnerTarget(): DocumentationTarget = CangJieDocumentationTarget(declaration, declaration)
}

/**
 * inline documentation 与 Quick Documentation 共用同一条声明恢复与 Analysis API 文档主线，
 * 避免“悬浮文档”和“行内文档”各自维护一套渲染规则。
 */
class CangJieInlineDocumentationProvider : InlineDocumentationProvider {
    override fun inlineDocumentationItems(file: PsiFile?): Collection<InlineDocumentation> {
        if (file?.language?.`is`(CangJieLanguage) != true) {
            return emptyList()
        }

        val items = mutableListOf<InlineDocumentation>()
        PsiTreeUtil.processElements(file) { element ->
            val declaration = element as? CjDeclaration ?: return@processElements true
            val comment = declaration.docComment ?: return@processElements true
            items += CangJieInlineDocumentation(comment, declaration)
            true
        }
        return items
    }

    override fun findInlineDocumentation(file: PsiFile, textRange: TextRange): InlineDocumentation? {
        if (!file.language.`is`(CangJieLanguage)) {
            return null
        }

        val comment = PsiTreeUtil.getParentOfType(
            file.findElementAt(textRange.startOffset),
            PsiDocCommentBase::class.java,
            false,
        ) as? CDoc ?: return null

        if (comment.textRange != textRange) {
            return null
        }

        val declaration = comment.owner ?: return null
        return CangJieInlineDocumentation(comment, declaration)
    }
}
