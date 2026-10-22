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

@file:OptIn(
    CaNonPublicApi::class,
    CjNonPublicApi::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerUtil
import com.intellij.codeInsight.navigation.targetPresentation
import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.model.Pointer
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.createSmartPointer
import org.cangnova.cangjie.analysis.api.CaNonPublicApi
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.containingDeclaration
import org.cangnova.cangjie.analysis.api.components.findCDoc
import org.cangnova.cangjie.analysis.api.components.render
import org.cangnova.cangjie.analysis.api.resolution.CaCall
import org.cangnova.cangjie.analysis.api.resolution.CaCallableMemberCall
import org.cangnova.cangjie.analysis.api.resolution.CaErrorCallInfo
import org.cangnova.cangjie.analysis.api.resolution.CaSuccessCallInfo
import org.cangnova.cangjie.analysis.api.symbols.CaClassLikeSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaDeclarationSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbol
import org.cangnova.cangjie.highlighter.CDocRenderer
import org.cangnova.cangjie.highlighter.CDocRenderer.createHighlightingManager
import org.cangnova.cangjie.highlighter.CDocRenderer.renderCDoc
import org.cangnova.cangjie.highlighter.CangJieIdeDeclarationRenderer
import org.cangnova.cangjie.highlighter.findCDocByPsi
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.lexer.cdoc.CDocContent
import org.cangnova.cangjie.lexer.cdoc.CDocTemplate
import org.cangnova.cangjie.lexer.cdoc.insert
import org.cangnova.cangjie.lexer.cdoc.psi.api.CDocCommentDescriptor
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocSection
import org.cangnova.cangjie.psi.*
import org.cangnova.cangjie.references.mainReference
import org.jetbrains.annotations.Nls
import org.cangnova.cangjie.analysis.api.symbols.symbol

/**
 * 对齐 CangJie K2 `DocumentationTarget` 的仓颉实现。
 *
 * 这里保持 IntelliJ 文档后端 target 的入口结构与 CangJie 一致，
 * 但只保留仓颉中真实存在的概念；已确认不存在的概念分支不引入、不兜底。
 *
 * 文档定义头和正文统一复用前端公开能力：
 * - `CaSymbol.render()`
 * - `CaDeclarationSymbol.findCDoc()`
 */
internal class CangJieDocumentationTarget(
    val element: PsiElement,
    private val originalElement: PsiElement?,
) : DocumentationTarget {
    override fun createPointer(): Pointer<out DocumentationTarget> {
        val elementPtr = element.createSmartPointer()
        val originalElementPtr = originalElement?.createSmartPointer()
        return Pointer {
            val element = elementPtr.dereference() ?: return@Pointer null
            CangJieDocumentationTarget(element, originalElementPtr?.dereference())
        }
    }

    override fun computePresentation(): TargetPresentation {
        return targetPresentation(element)
    }

    override fun computeDocumentationHint(): String? =
        computeLocalDocumentation(element, originalElement, true)

    override val navigatable: Navigatable?
        get() = element as? Navigatable

    override fun computeDocumentation(): DocumentationResult? {
        val html = computeLocalDocumentation(element, originalElement, false) ?: return null
        return DocumentationResult.documentation(html)
    }
}

/** 传统 Quick Documentation 入口与 DocumentationTarget 共用同一套仓颉语义渲染。 */
internal fun computeCangJieDocumentation(
    element: PsiElement,
    originalElement: PsiElement?,
    quickNavigation: Boolean,
): String? = computeLocalDocumentation(element, originalElement, quickNavigation)

private fun computeLocalDocumentation(
    element: PsiElement,
    originalElement: PsiElement?,
    quickNavigation: Boolean
): String? {
    // 宏生成声明的解析目标可能导航回物理宏调用；此时应从用户所在源码调用取得语义符号，
    // 不能把来源 PSI 当作文档对应的声明。
    val sourceCall = originalElement?.findEnclosingCalleeCall()
    QUICK_DOCUMENTATION_TRACE.info(
        "request element=${element.javaClass.simpleName}:${element.text.take(60)} " +
            "original=${originalElement?.javaClass?.simpleName}:${originalElement?.text?.take(60)} " +
            "sourceCall=${sourceCall?.text}",
    )
    if (sourceCall != null && element.navigationElement is CjMacroExpression) {
        return computeResolvedCallDocumentation(sourceCall, element, quickNavigation)
    }

    when {
        element is CjBindingPattern -> {
            return buildString {
                renderCangJieBindingPatternVariable(element, quickNavigation)
            }
        }

        element is CjMacroExpression -> {
            val declaration = element.references
                .mapNotNull { it.resolve() as? CjMacroDeclaration }
                .singleOrNull()
                ?: return null
            return computeLocalDocumentation(declaration, element, quickNavigation)
        }

        element is CjNameReferenceExpression -> {
            val macroExpression = (element.parent as? CjMacroExpression)
                ?.takeIf { it.referenceExpression == element }
            if (macroExpression != null) {
                val declaration = macroExpression.references
                    .mapNotNull { it.resolve() as? CjMacroDeclaration }
                    .singleOrNull()
                    ?: return null
                return computeLocalDocumentation(declaration, macroExpression, quickNavigation)
            }

            val callExpression = element.findEnclosingCallExpression() ?: return null
            // 生成声明的源码引用可能没有 PSI resolve 目标；调用 Analysis API 仍能从已发布的 CFIR 快照取得符号。
            val calledElement = element.mainReference.resolve() ?: element
            return computeResolvedCallDocumentation(callExpression, calledElement, quickNavigation)
        }

        element is CjDeclaration -> {
            return buildString {
                renderCangJieDeclaration(element, quickNavigation)
                if (element is CjMacroDeclaration) {
                    append(
                        HtmlChunk.fragment(
                            HtmlChunk.br(),
                            HtmlChunk.text("Expansion preview: available when a valid Cangjie SDK and expansion engine are configured."),
                            HtmlChunk.br(),
                            HtmlChunk.text("debugMacro launch configuration: unavailable."),
                            HtmlChunk.br(),
                            HtmlChunk.text(
                                "cjc debug-mode limits: newline-sensitive calls, macro calls inside macro definitions, and parenthesized macro calls are unsupported.",
                            ),
                        ).toString(),
                    )
                }
            }
        }

        element is CjValueArgumentList -> {
            val referenceExpression = element.prevSibling as? CjSimpleNameExpression ?: return null
            val calledElement = referenceExpression.mainReference.resolve()
            if (calledElement is CjNamedFunction || calledElement is CjConstructor<*>) {
                val callExpression = element.parent as? CjCallExpression ?: return null
                return computeResolvedCallDocumentation(callExpression, calledElement, quickNavigation)
            }
        }

        element is CjCallExpression -> {
            val referenceExpression = element.calleeReference() ?: return null
            // 宏生成声明可能没有可供 PSI 引用直接返回的物理目标；调用级 Analysis API
            // 仍可从已发布的 CFIR 快照解析它，必须继续把调用交给统一文档解析路径。
            val calledElement = referenceExpression.mainReference.resolve() ?: referenceExpression
            return computeResolvedCallDocumentation(element, calledElement, quickNavigation)
        }

        element.isModifier() -> {
            return null
        }
    }
    return null
}

private fun CjNameReferenceExpression.findEnclosingCallExpression(): CjCallExpression? {
    var ancestor = parent
    while (ancestor != null) {
        val callExpression = ancestor as? CjCallExpression
        if (callExpression?.calleeReference() == this) return callExpression
        ancestor = ancestor.parent
    }
    return null
}

private fun PsiElement.findEnclosingCalleeCall(): CjCallExpression? {
    if (this is CjCallExpression) return this

    var current: PsiElement? = this
    while (current != null) {
        if (current is CjNameReferenceExpression) {
            return current.findEnclosingCallExpression()
        }
        current = current.parent
    }
    return null
}

private fun CjCallExpression.calleeReference(): CjSimpleNameExpression? =
    referenceExpression
        ?: (calleeExpression as? CjQualifiedExpression)?.selectorExpression as? CjSimpleNameExpression

/**
 * 通过 Analysis API 解析调用并直接渲染其 CFIR-backed 声明符号，避免把宏生成 PSI
 * 当作普通源码声明重新建立 PSI→CFIR 映射。
 */
private fun computeResolvedCallDocumentation(
    callExpression: CjCallExpression,
    target: PsiElement,
    quickNavigation: Boolean,
): String? {
    val declaration = target as? CjElement ?: return null
    return analyze(callExpression) {
        val callInfo = callExpression.resolveToCall()
        val callSymbol = when (callInfo) {
            is CaSuccessCallInfo -> callInfo.call.toDeclarationSymbol()
            is CaErrorCallInfo -> {
                val candidates = callInfo.candidateCalls.mapNotNull(CaCall::toDeclarationSymbol)
                candidates.singleOrNull()
                    ?: candidates.singleOrNull { it.matchesTarget(target) }
                    ?: candidates.singleOrNull { it.matchesNavigationTarget(target) }
            }

            null -> null
        }
        // 调用级解析在宏生成的成员调用上可能返回接收者构造器；文档符号必须先取被调用名称的引用解析结果。
        val callReference = callExpression.calleeReference() as? CjReferenceExpression
        val referenceSymbol = (callReference ?: target as? CjReferenceExpression)
            ?.resolveToSymbol() as? CaDeclarationSymbol
        val symbol = referenceSymbol ?: callSymbol ?: if (declaration is CjDeclaration && declaration.isPhysical) {
            declaration.symbol as? CaDeclarationSymbol
        } else {
            null
        } ?: return@analyze null
        QUICK_DOCUMENTATION_TRACE.info(
            "resolve call=${callExpression.text} target=${target.javaClass.simpleName}:${target.text.take(60)} " +
                "callSymbol=${callSymbol?.javaClass?.simpleName} referenceSymbol=${referenceSymbol?.javaClass?.simpleName} " +
                "selected=${symbol.javaClass.simpleName}",
        )
        buildString {
            renderCangJieSymbol(symbol, declaration, quickNavigation)
        }
    }
}

private val QUICK_DOCUMENTATION_TRACE = Logger.getInstance("org.cangnova.cangjie.ide.documentation.CangJieDocumentationTarget")

/** 调用解析候选的声明符号是文档渲染所需的稳定语义来源。 */
private fun CaCall.toDeclarationSymbol(): CaDeclarationSymbol? =
    (this as? CaCallableMemberCall<*, *>)
        ?.partiallyAppliedSymbol
        ?.signature
        ?.symbol as? CaDeclarationSymbol

private fun CaDeclarationSymbol.matchesTarget(target: PsiElement): Boolean =
    psi?.isEquivalentTo(target) == true

private fun CaDeclarationSymbol.matchesNavigationTarget(target: PsiElement): Boolean =
    psi?.navigationElement?.isEquivalentTo(target.navigationElement) == true

internal fun PsiElement?.isModifier(): Boolean =
    this != null &&
            parent is CjModifierList &&
            CjTokens.MODIFIER_KEYWORDS_ARRAY.firstOrNull { it.value == text } != null

private fun @receiver:Nls StringBuilder.renderCangJieBindingPatternVariable(
    declaration: CjBindingPattern,
    onlyDefinition: Boolean,
    symbolFinder: CaSession.(CaSymbol) -> CaSymbol? = { it },
    preBuild: CDocTemplate.() -> Unit = {},
) {
    analyze(declaration) {
        val symbol = symbolFinder(declaration.symbol)
        if (symbol !is CaDeclarationSymbol) return

        renderCangJieSymbol(symbol, declaration, onlyDefinition, true, preBuild)
    }
}

private fun @receiver:Nls StringBuilder.renderCangJieDeclaration(
    declaration: CjDeclaration,
    onlyDefinition: Boolean,
    symbolFinder: CaSession.(CaSymbol) -> CaSymbol? = { it },
    preBuild: CDocTemplate.() -> Unit = {},
) {
    analyze(declaration) {
        val symbol = symbolFinder(declaration.symbol)
        if (symbol !is CaDeclarationSymbol) return

        renderCangJieSymbol(symbol, declaration, onlyDefinition, true, preBuild)
    }
}

context(_: CaSession)
private fun findCDoc(symbol: CaSymbol): CDocContent? {
    val declarationSymbol = symbol as? CaDeclarationSymbol ?: return null
    val descriptor = declarationSymbol.findCDoc() ?: return null
    return CDocContent(descriptor.primaryTag, descriptor.additionalSections)
}

context(_: CaSession)
private fun renderCDoc(
    symbol: CaSymbol,
    stringBuilder: StringBuilder,
) {
    val declaration = symbol.psi?.navigationElement as? CjElement
    val cDoc = findCDoc(symbol)
    if (cDoc != null) {
        stringBuilder.renderCDoc(cDoc.contentTag, cDoc.sections)
        return
    }
    if (declaration is CjSecondaryConstructor) {
        declaration.getContainingTypeStatement().findCDocByPsi()?.let {
            stringBuilder.renderCDoc(it.contentTag, it.sections)
        }
    }
}

context(_: CaSession)
private fun getContainerInfo(element: CjElement, symbol: CaSymbol): HtmlChunk {
    val classLikeSymbol = symbol as? CaClassLikeSymbol
        ?: symbol.containingDeclaration as? CaClassLikeSymbol
    val fqName = classLikeSymbol?.classId?.asFqNameString()
        ?: (element.containingFile as? CjFile)?.packageFqName?.takeIf { !it.isRoot }?.asString()

    val fqNameSection = fqName?.let {
        @Nls val link = StringBuilder()
        val highlighted = if (DocumentationSettings.isSemanticHighlightingOfLinksEnabled()) {
            CDocRenderer.highlight(it, element.project) { asClassName }
        } else {
            it
        }

        DocumentationManagerUtil.createHyperlink(link, it, highlighted, false)
        HtmlChunk.fragment(
            HtmlChunk.tag("icon").attr(
                "src",
                CangJieQuickDocumentationIcons.classIconSource(),
            ),
            HtmlChunk.nbsp(),
            HtmlChunk.raw(link.toString()),
            HtmlChunk.br()
        )
    } ?: HtmlChunk.empty()

    val fileNameSection = element.navigationElement.containingFile
        ?.name

        ?.let {
            HtmlChunk.fragment(
                HtmlChunk.tag("icon").attr(
                    "src",
                    CangJieQuickDocumentationIcons.fileIconSource(),
                ),
                HtmlChunk.nbsp(),
                HtmlChunk.text(it),
                HtmlChunk.br()
            )
        }
        ?: HtmlChunk.empty()

    return HtmlChunk.fragment(fqNameSection, fileNameSection)
}

context(_: CaSession)
private fun @receiver:Nls StringBuilder.renderCangJieSymbol(
    symbol: CaDeclarationSymbol,
    declaration: CjElement,
    onlyDefinition: Boolean,
    passContainerInfo: Boolean = true,
    preBuild: CDocTemplate.() -> Unit = {},
) {

    insert(CDocTemplate()) {
        definition {
            append(
                symbol.render(
                    CangJieIdeDeclarationRenderer(
                        createHighlightingManager(declaration.project),
                        symbol
                    ).renderer
                )
            )

        }

        if (!onlyDefinition) {
            description {
                renderCDoc(symbol, this)
            }
        }

        if (passContainerInfo) {
            getContainerInfo(declaration, symbol).toString().takeIf { it.isNotBlank() }?.let { info ->
                containerInfo {
                    append(info)
                }
            }
        }

        preBuild()
    }
}

internal data class CangJieRenderedDocumentation(
    val signature: String?,
    val body: String?,
)

internal fun renderDocumentation(declaration: CjDeclaration): CangJieRenderedDocumentation? {
    val rendered = analyze(declaration) {
        val symbol = declaration.symbol
        CangJieRenderedDocumentation(
            signature = symbol.render().takeIf { it.isNotBlank() },
            body = (symbol as? CaDeclarationSymbol)
                ?.findCDoc()
                ?.renderToDocumentationString()
                ?.takeIf { it.isNotBlank() },
        )
    }

    return rendered.takeIf { it.signature != null || it.body != null }
}

private fun String.asDocumentationHtml(): String {
    return StringUtil.escapeXmlEntities(this)
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace("\n", "<br/>")
}

private fun CDocCommentDescriptor.renderToDocumentationString(): String? {
    val rendered = buildString {
        val primaryContent = primaryTag.getContent().trim()
        if (primaryContent.isNotEmpty()) {
            append(primaryContent)
        }

        additionalSections
            .filterNot { section -> section == primaryTag }
            .forEach { section ->
                val renderedSection = section.renderSectionLine()
                if (renderedSection.isNotEmpty()) {
                    if (isNotEmpty()) appendLine()
                    append(renderedSection)
                }
            }
    }

    return rendered.ifBlank { null }
}

private fun CDocSection.renderSectionLine(): String {
    val tagName = name ?: return ""
    val content = getContent().trim()
    val subjectName = getSubjectName()

    return buildString {
        append("@")
        append(tagName)
        if (!subjectName.isNullOrBlank()) {
            append(" ")
            append(subjectName)
        }
        if (content.isNotEmpty()) {
            append(" ")
            append(content)
        }
    }
}
