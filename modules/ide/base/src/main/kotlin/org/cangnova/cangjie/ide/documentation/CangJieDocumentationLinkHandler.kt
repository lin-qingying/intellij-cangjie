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
 * provided they adhere to the terms of the License.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 */

package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerProtocol
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.platform.backend.documentation.DocumentationLinkHandler
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.LinkResolveResult
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.builtins.PrimitiveType
import org.cangnova.cangjie.idea.references.CDocReference
import org.cangnova.cangjie.idea.references.CjSimpleNameReference
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocName
import org.cangnova.cangjie.psi.CangJiePsiFacade
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjLightElement
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.CjReferenceExpression
import org.cangnova.cangjie.psi.packgae.CangJiePackage

/** K2 documentation target 的 CDoc 链接处理器，对位 Kotlin `KotlinDocumentationLinkHandler`。 */
class CangJieDocumentationLinkHandler : DocumentationLinkHandler {
    override fun resolveLink(target: DocumentationTarget, url: String): LinkResolveResult? {
        val cangJieTarget = target as? CangJieDocumentationTarget ?: return null
        if (!url.startsWith(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL)) return null

        val rawTarget = cangJieTarget.element
        val project = rawTarget.project
        val linkText = url.substring(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL.length)
        val names = linkText.split('.').filter(String::isNotBlank)
        if (names.isEmpty()) return null

        val contextElement = resolveLinkContextElement(rawTarget)
        val resolvedElement = contextElement?.let { resolveCDocLink(names, it) }
            ?: CangJiePsiFacade.getInstance(project).findPackage(linkText)
            ?: resolveBasicTypeTarget(linkText, project)
            ?: return null
        // 保留扩展顺序与跨语言现代 provider；未提供现代 target 的语言走公开 legacy 文档适配协议。
        val documentationTarget = PsiDocumentationTargetProvider.EP_NAME.extensionList.firstNotNullOfOrNull { provider ->
            provider.documentationTargets(resolvedElement, resolvedElement).firstOrNull()
        } ?: LegacyPsiDocumentationTarget(resolvedElement, resolvedElement)
        return LinkResolveResult.resolvedTarget(documentationTarget)
    }

    /**
     * 当文档 target 来自使用点引用（如 `main.cj` 中的 `Meter(42)`）时，先解析到声明点 PSI，
     * 避免跨包点击 CDoc 短名链接（如 `[Holder]`）时误用调用文件作用域导致跳转失败。
     */
    private fun resolveLinkContextElement(element: PsiElement): CjElement? {
        val unwrapped = (element as? CjLightElement<*, *>)?.cangjieOrigin ?: element
        return when (unwrapped) {
            is CjReferenceExpression -> {
                val resolved = unwrapped.references
                    .filterIsInstance<CjSimpleNameReference>()
                    .firstOrNull()
                    ?.resolve()
                when (resolved) {
                    is CjElement -> resolved
                    is CangJiePackage -> resolved.getPackageFiles().firstOrNull() ?: unwrapped
                    else -> unwrapped
                }
            }

            is CangJiePackage -> unwrapped.getPackageFiles().firstOrNull()
            is CjElement -> unwrapped
            else -> null
        }
    }

    private fun resolveBasicTypeTarget(linkText: String, project: com.intellij.openapi.project.Project): PsiElement? {
        if ('.' in linkText) return null
        if (linkText !in PRIMITIVE_TYPE_NAMES) return null
        return CjPsiFactory(project).createType(linkText).typeElement
    }

    private companion object {
        val PRIMITIVE_TYPE_NAMES: Set<String> =
            PrimitiveType.entries.map { it.typeName.asString() }.toSet()
    }
}

private fun resolveCDocLink(names: List<String>, element: CjElement): PsiElement? {
    val fragment = CjPsiFactory(element.project)
        .createBlockCodeFragment("/**[${names.joinToString(".")}]*/ let __p = 42", element)
    val cdocName = PsiTreeUtil.findChildOfType(fragment, CDocName::class.java) ?: return null
    return cdocName.references
        .filterIsInstance<CDocReference>()
        .firstOrNull()
        ?.multiResolve(incompleteCode = false)
        ?.firstOrNull()
        ?.element
}
