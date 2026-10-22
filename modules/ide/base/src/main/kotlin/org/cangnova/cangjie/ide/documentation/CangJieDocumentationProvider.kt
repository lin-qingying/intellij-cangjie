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

import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.lang.CangJieLanguage
import org.jetbrains.annotations.Nls

/**
 * 接入 IntelliJ 传统 Quick Documentation/hover 管线，并与新式 DocumentationTarget 共用语义渲染。
 *
 * 平台的 hover、QuickJavaDoc action 和文档链接分别经过不同入口；此 provider 负责传统 hover，
 * 不另行解析仓颉符号，宏生成声明仍由 CFIR Analysis API 统一解析。
 */
class CangJieDocumentationProvider : AbstractDocumentationProvider() {
    @Nls
    override fun getQuickNavigateInfo(element: PsiElement?, originalElement: PsiElement?): String? =
        element?.takeIf { it.language.`is`(CangJieLanguage) }
            ?.let { computeCangJieDocumentation(it, originalElement, quickNavigation = true) }

    @Nls
    override fun generateDoc(element: PsiElement, originalElement: PsiElement?): String? =
        element.takeIf { it.language.`is`(CangJieLanguage) }
            ?.let { computeCangJieDocumentation(it, originalElement, quickNavigation = false) }

    override fun getCustomDocumentationElement(
        editor: Editor,
        file: PsiFile,
        contextElement: PsiElement?,
        targetOffset: Int,
    ): PsiElement? = contextElement?.takeIf {
        it.language.`is`(CangJieLanguage) && it.isModifier()
    }
}
