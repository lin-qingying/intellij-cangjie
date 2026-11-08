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
    CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerUtil
import com.intellij.codeInsight.navigation.targetPresentation
import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.model.Pointer
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.text.HtmlChunk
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
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.highlighter.CDocRenderer
import org.cangnova.cangjie.highlighter.CDocRenderer.createHighlightingManager
import org.cangnova.cangjie.highlighter.CangJieIdeDeclarationRenderer
import org.cangnova.cangjie.highlighter.findCDocByPsi
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.lexer.cdoc.CDocContent
import org.cangnova.cangjie.lexer.cdoc.CDocTemplate
import org.cangnova.cangjie.lexer.cdoc.insert
import org.cangnova.cangjie.lexer.cdoc.render.CDocRenderer.renderCDoc
import org.cangnova.cangjie.psi.*
import org.cangnova.cangjie.references.mainReference
import org.jetbrains.annotations.Nls
import org.cangnova.cangjie.analysis.api.symbols.symbol
import java.util.concurrent.CancellationException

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

    override fun computePresentation(): TargetPresentation =
        catchDocumentationFailure("presentation for ${element::class.simpleName}") {
            targetPresentation(element)
        } ?: TargetPresentation.builder(element.text).presentation()

    override fun computeDocumentationHint(): String? =
        catchDocumentationFailure("hint for ${element::class.simpleName}") {
            computeLocalDocumentation(element, originalElement, true)
        }

    override val navigatable: Navigatable?
        get() = element as? Navigatable

    override fun computeDocumentation(): DocumentationResult? {
        val html = catchDocumentationFailure("documentation for ${element::class.simpleName}") {
            computeLocalDocumentation(element, originalElement, false)
        } ?: return null
        return DocumentationResult.documentation(html)
    }
}

private val LOG: Logger = Logger.getInstance(CangJieDocumentationTarget::class.java)

/**
 * Quick Doc 是用户可见的只读界面，分析层的内部错误不能直接抛给 IntelliJ：
 * 平台会把未捕获异常记录为插件内部错误（SEVERE），并可能向用户展示错误提示。
 *
 * 这里统一把内部失败降级为“没有文档 / 没有容器信息”，只记录 WARN 日志；
 * 取消类异常必须原样抛出，否则会破坏平台的可取消性约定。
 */
private inline fun <T> catchDocumentationFailure(description: String, block: () -> T): T? =
    try {
        block()
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (e is Exception || e is AssertionError) {
            LOG.warn("CangJie quick doc failed: $description", e)
            null
        } else {
            throw e
        }
    }

private fun computeLocalDocumentation(
    element: PsiElement,
    originalElement: PsiElement?,
    quickNavigation: Boolean
): String? {
    // 宏生成声明的导航 PSI 可能回到物理宏调用；从用户所在源码调用解析实际被调符号。
    val sourceCall = originalElement?.findEnclosingCalleeCall()
    if (sourceCall != null && element.navigationElement is CjMacroExpression) {
        return computeResolvedCallDocumentation(sourceCall, element, quickNavigation)
    }

    /*
     * K2 Quick Doc 中以下分支依赖 Kotlin 专属 PSI / 名称逻辑，不能直接复用到仓颉：
     * - PsiWhiteSpace 上查找隐式 lambda 参数 `it`：仓颉 lambda 没有隐式参数名；
     * - KtCallableDeclaration.receiverTypeReference 上的 `this`：仓颉 extend 目标属于 CjExtend 声明，
     *   不是 callable receiver type；
     * - KtClass/KtLightMethod 的 enum 特例：K2 会解析 Kotlin 原生 enum 合成的 `values` / `valueOf`，
     *   再从 enum 超类型中查找对应 tag 文档。仓颉原生 enum 使用源码显式声明的 enum constructors，
     *   不合成这两个方法；Java enum mirror 是独立的 Java 互操作路径，不是该分支的仓颉原生 enum 对位；
     * - KtEnumEntry ordinal：对应的仓颉 CjEnumConstructor 源码序号在下方单独移植；
     * - `lateinit` / `tailrec` modifier help：仓颉没有对应 modifier token；
     * - Java PsiMethod 文档委派：K2 在 value-argument-list 分支直接委派 Java method 文档；本插件未引入
     *   `com.intellij.java`，仓颉 Analysis API 也没有 Java method call target，因此该平台集成目前没有承载物。
     * 仓颉已有对应语义时须依据 CFIR / Analysis API 承载实现，不能照搬 Kotlin PSI / 名称逻辑或猜测替代。
     */
    when {
        element is CjBindingPattern -> {
            return buildString {
                renderCangJieBindingPatternVariable(element, quickNavigation)
            }
        }

        element is CjMacroExpression -> {
            val declaration = element.referenceExpression?.resolveMacroDeclaration() ?: return null
            return computeLocalDocumentation(declaration, element, quickNavigation)
        }

        element is CjNameReferenceExpression -> {
            val macroExpression = (element.parent as? CjMacroExpression)
                ?.takeIf { it.referenceExpression == element }
            if (macroExpression != null) {
                val declaration = element.resolveMacroDeclaration() ?: return null
                return computeLocalDocumentation(declaration, macroExpression, quickNavigation)
            }
            return null
        }

        element is CjEnumConstructor && !quickNavigation -> {
            val ordinal = element.parentEnum
                ?.constructor
                ?.indexOf(element)

            return buildString {
                renderCangJieDeclaration(element, false) {
                    definition {
                        it.inherit()
                        ordinal?.let {
                            append("<br>")
                            append(CDocRenderer.highlight("// ", element.project) { asInfo })
                            append(
                                CDocRenderer.highlight(
                                    CjPsiBundle.message("quick.doc.text.enum.ordinal", it),
                                    element.project,
                                ) { asInfo },
                            )
                        }
                    }
                }
            }
        }

        element is CjDeclaration -> {
            return buildString {
                renderCangJieDeclaration(element, quickNavigation)
            }
        }

        element is CjLightElement<*, *> -> {
            val origin = element.cangjieOrigin ?: return null
            return computeLocalDocumentation(origin, element, quickNavigation)
        }

        element is CjValueArgumentList -> {
            val referenceExpression = element.prevSibling as? CjSimpleNameExpression ?: return null
            val calledElement = referenceExpression.mainReference.resolve()
            if (
                calledElement is CjNamedFunction ||
                calledElement is CjConstructor<*> ||
                calledElement is CjEnumConstructor
            ) {
                return computeLocalDocumentation(calledElement, element, quickNavigation)
            }
        }

        element is CjCallExpression -> {
            val referenceExpression = element.calleeReference() ?: return null
            val calledElement = referenceExpression.mainReference.resolve() ?: return null
            return computeLocalDocumentation(calledElement, originalElement, quickNavigation)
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

/** CjBindingPattern 不是 CjDeclaration；通过其 Analysis API 符号渲染绑定变量文档。 */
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

private fun CjCallExpression.calleeReference(): CjSimpleNameExpression? =
    referenceExpression
        ?: (calleeExpression as? CjQualifiedExpression)?.selectorExpression as? CjSimpleNameExpression

/** 从宏引用 provider 的实际 PSI host 解析宏声明；不完整或有歧义的编辑态引用不产生文档目标。 */
private fun CjNameReferenceExpression.resolveMacroDeclaration(): CjMacroDeclaration? =
    references.singleOrNull()?.resolve() as? CjMacroDeclaration

/** 使用项目的 CFIR Analysis API 解析调用，取得宏生成声明的语义符号后复用现有 renderer。 */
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
        val callReference = callExpression.calleeReference() as? CjReferenceExpression
        val referenceSymbol = (callReference ?: target as? CjReferenceExpression)
            ?.resolveToSymbol() as? CaDeclarationSymbol
        val symbol = referenceSymbol ?: callSymbol ?: if (declaration is CjDeclaration && declaration.isPhysical) {
            declaration.symbol as? CaDeclarationSymbol
        } else {
            null
        } ?: return@analyze null

        buildString {
            renderCangJieSymbol(symbol, declaration, quickNavigation)
        }
    }
}

/** 调用解析候选的公开声明符号是文档渲染所需的 CFIR-backed 语义来源。 */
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

private fun @receiver:Nls StringBuilder.renderCangJieDeclaration(
    declaration: CjDeclaration,
    onlyDefinition: Boolean,
    symbolFinder: CaSession.(CaSymbol) -> CaSymbol? = { it },
    preBuild: CDocTemplate.() -> Unit = {},
) {
    analyze(declaration) {
        if (declaration is CjParameter && declaration.isFunctionTypeParameter()) {
            val definition = CangJieIdeDeclarationRenderer(
                createHighlightingManager(declaration.project),
            ).renderFunctionTypeParameter(declaration)

            insert(CDocTemplate()) {
                definition {
                    append(definition)
                }
            }
            return
        }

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
    // 容器解析失败（宏展开不可用、分析会话与 PSI 不一致等）时只省略容器行，
    // 不能让整份 Quick Doc 把内部异常抛给平台。
    val containingDeclaration = try {
        symbol.containingDeclaration
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (e is Exception || e is AssertionError) {
            LOG.warn("CangJie quick doc: failed to resolve container of ${element::class.simpleName}", e)
            return HtmlChunk.empty()
        }
        throw e
    }
    val classLikeSymbol = containingDeclaration as? CaClassLikeSymbol
    // Extend members have package-level CallableIds but `EXTEND` location; K2 has no matching container branch.
    val isTopLevel = symbol.location == CaSymbolLocation.TOP_LEVEL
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
                if (isTopLevel) "AllIcons.Nodes.Package" else CangJieQuickDocumentationIcons.classIconSource(),
            ),
            HtmlChunk.nbsp(),
            HtmlChunk.raw(link.toString()),
            HtmlChunk.br()
        )
    } ?: HtmlChunk.empty()

    val fileNameSection = element.navigationElement.containingFile
        ?.name
        ?.takeIf { isTopLevel }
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
