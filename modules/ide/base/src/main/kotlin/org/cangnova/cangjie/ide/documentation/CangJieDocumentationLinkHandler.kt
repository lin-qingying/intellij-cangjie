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
import com.intellij.lang.documentation.psi.psiDocumentationTargets
import com.intellij.platform.backend.documentation.DocumentationLinkHandler
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.LinkResolveResult
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.idea.references.CDocReference
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocName
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjLightElement
import org.cangnova.cangjie.psi.CjPsiFactory

/** K2 documentation target 的 CDoc 链接处理器，对位 Kotlin `KotlinDocumentationLinkHandler`。 */
class CangJieDocumentationLinkHandler : DocumentationLinkHandler {
    override fun resolveLink(target: DocumentationTarget, url: String): LinkResolveResult? {
        val cangJieTarget = target as? CangJieDocumentationTarget ?: return null
        if (!url.startsWith(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL)) return null

        val element = (cangJieTarget.element as? CjLightElement<*, *>)?.cangjieOrigin
            ?: cangJieTarget.element as? CjElement
            ?: return null
        val names = url.substring(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL.length).split('.')
        val resolvedElement = resolveCDocLink(names, element) ?: return null
        val documentationTarget = psiDocumentationTargets(resolvedElement, resolvedElement).firstOrNull() ?: return null
        return LinkResolveResult.resolvedTarget(documentationTarget)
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
