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

package org.cangnova.cangjie.highlighter

import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.LocalQuickFixAndIntentionActionOnPsiElement
import com.intellij.codeInspection.SuppressionUtil
import com.intellij.codeInspection.ex.InspectionProfileWrapper
import com.intellij.codeInspection.util.IntentionName
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.safeDelete.SafeDeleteHandler
import com.intellij.util.Processor
import org.jetbrains.annotations.Nls
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.resolution.CaCall
import org.cangnova.cangjie.analysis.api.resolution.CaCallableMemberCall
import org.cangnova.cangjie.analysis.api.resolution.CaFunctionValueCall
import org.cangnova.cangjie.analysis.api.resolution.successfulCallOrNull
import org.cangnova.cangjie.analysis.api.symbols.CaClassLikeSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaConstructorSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaDeclarationSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaEnumConstructorSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaFieldSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaLocalVariableSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaNamedFunctionSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaParameterSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPropertySymbol
import org.cangnova.cangjie.analysis.api.symbols.CaTypeParameterSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaVariableSymbol
import org.cangnova.cangjie.codeinsight.api.navigation.CangJieHierarchyNavigationService
import org.cangnova.cangjie.codeinsight.highlighting.CangJieSemanticHighlightingRules
import org.cangnova.cangjie.ide.inspections.CangJieUnusedSymbolInspection
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.messages.CangJieBundle
import org.cangnova.cangjie.psi.*
import org.cangnova.cangjie.psi.psiUtil.getStrictParentOfType

/** 单条未使用声明检查结果，供 inspection 与高亮链路共同消费。 */
internal data class UnusedDeclarationProblem(
    val element: PsiElement,
    val message: String,
    val quickFixes: List<LocalQuickFix>,
)

/**
 * 基于仓颉 analysis-api 的未使用声明分析处理器。
 *
 * 设计目标：
 * 1. 由仓颉自有的 `CangJieUnusedSymbol` inspection 驱动，不依赖第三方语言插件的 inspection 注册。
 * 2. 使用仓颉 analysis-api 建立本文件内的真实引用图，覆盖具名声明、构造器、枚举构造器以及模式变量绑定。
 * 3. 对非局部且非私有声明再退回到项目源码范围的 PSI 引用搜索，避免外部依赖库干扰词频判定。
 */
class CangJieUnusedHighlightingProcessor(
    private val cjFile: CjFile,
    private val explicitInspection: LocalInspectionTool? = null,
) {
    private val enabled: Boolean
    private val deadCodeKey: HighlightDisplayKey?
    private val deadCodeInspection: LocalInspectionTool?
    private val deadCodeInfoType: HighlightInfoType.HighlightInfoTypeImpl?
    private val refHolder: CangJieRefsHolder = CangJieRefsHolder(cjFile)

    init {
        val project = cjFile.project
        val profile = InspectionProjectProfileManager.getInstance(project).getCurrentProfile().let {
            InspectionProfileWrapper.getCustomInspectionProfileWrapper(cjFile)?.apply(it)?.inspectionProfile ?: it
        }
        val key = HighlightDisplayKey.find(CangJieUnusedSymbolInspection.SHORT_NAME)
        deadCodeKey = key
        deadCodeInspection = explicitInspection
            ?: key?.let { profile.getUnwrappedTool(it.shortName, cjFile) as? LocalInspectionTool }

        deadCodeInfoType = if (key == null) {
            HighlightInfoType.HighlightInfoTypeImpl(
                HighlightInfoType.UNUSED_SYMBOL.getSeverity(cjFile),
                HighlightInfoType.UNUSED_SYMBOL.getAttributesKey(),
            )
        } else {
            val editorAttributes = profile.getEditorAttributes(key.shortName, cjFile)
            HighlightInfoType.HighlightInfoTypeImpl(
                profile.getErrorLevel(key, cjFile).severity,
                editorAttributes ?: HighlightInfoType.UNUSED_SYMBOL.getAttributesKey(),
            )
        }
        enabled = deadCodeInspection != null
            && deadCodeInfoType != null
            && (key == null || profile.isToolEnabled(key, cjFile))
    }

    private fun registerLocalReferences(session: CaSession, elements: List<PsiElement>) {
        val registerDeclarationAccessVisitor = object : CjVisitorUnit() {
            override fun visitSimpleNameExpression(expression: CjSimpleNameExpression) {
                if (expression.parent is CjValueArgumentName) return
                // 模式绑定声明自身的名字节点不是使用点，避免把未使用的局部变量标记为自引用。
                if (expression.parent is CjBindingPattern || expression.parent is CjTypePattern) return
                if (expression !is CjNameReferenceExpression && expression !is CjNameBasicReferenceExpression) return

                val resolvedSymbol = when (val parent = expression.parent) {
                    is CjUserType -> {
                        if (parent.referenceExpression !== expression) return
                        // 直接解析类型名 `expression`，保证 `?T` / `??T` 内部解析到真实的 `T` 而非外层 `std.core.Option`。
                        CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, expression)
                    }

                    else -> CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, expression)
                }

                // `case Ready =>` 中的无参枚举构造器在语法上属于 CjVarOrEnumPattern；
                // 仅当它解析为枚举构造器时才记作引用，变量绑定分支不能标为自引用。
                if (expression.parent is CjVarOrEnumPattern) {
                    if (resolvedSymbol is CaEnumConstructorSymbol) {
                        registerSymbolReference(resolvedSymbol)
                    }
                    return
                }

                when (resolvedSymbol) {
                    is CaLocalVariableSymbol,
                    is CaVariableSymbol,
                    is CaParameterSymbol,
                    is CaPropertySymbol,
                    is CaFieldSymbol,
                    is CaNamedFunctionSymbol -> registerSymbolReference(resolvedSymbol)
                }

                if (expression.parent is CjThisExpression || expression.parent is CjSuperExpression) {
                    return
                }

                when (resolvedSymbol) {
                    is CaConstructorSymbol,
                    is CaEnumConstructorSymbol,
                    is CaClassLikeSymbol,
                    is CaTypeParameterSymbol -> registerSymbolReference(resolvedSymbol)
                }
            }

            override fun visitBinaryExpression(expression: CjBinaryExpression) {
                val resolvedSymbol = CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(
                    session,
                    expression,
                ) ?: return
                registerSymbolReference(resolvedSymbol)
            }

            override fun visitCallExpression(expression: CjCallExpression) {
                val callee = expression.calleeExpression ?: return
                if (callee is CjLambdaExpression || callee is CjCallExpression) return

                val call = with(session) {
                    expression.resolveToCall()?.successfulCallOrNull<CaCall>()
                }
                val resolvedSymbol = when (call) {
                    is CaFunctionValueCall -> call.calleeSymbol
                    is CaCallableMemberCall<*, *> -> call.partiallyAppliedSymbol.signature.symbol
                    else -> null
                }
                if (resolvedSymbol != null) {
                    registerSymbolReference(resolvedSymbol)
                    return
                }

                // super(...) / this(...) 构造器委托调用在部分场景下依赖引用回退，避免误报被委托构造器未使用。
                if (callee is CjSuperExpression || callee is CjThisExpression || callee is CjConstructorDelegationReferenceExpression) {
                    callee.references.forEach { reference ->
                        registerPsiReference(reference.resolve())
                    }
                }
            }

            override fun visitArrayAccessExpression(expression: CjArrayAccessExpression) {
                expression.references.forEach { reference ->
                    registerPsiReference(reference.resolve())
                }
            }
        }

        for (declaration in elements) {
            ProgressManager.checkCanceled()
            declaration.accept(registerDeclarationAccessVisitor)
        }
    }

    private fun registerSymbolReference(symbol: org.cangnova.cangjie.analysis.api.symbols.CaSymbol) {
        val declaration = symbol as? CaDeclarationSymbol ?: return
        val declarationPsi = declaration.psi ?: return
        registerPsiReference(declarationPsi)
    }

    private fun registerPsiReference(declarationPsi: PsiElement?) {
        if (declarationPsi == null) return
        refHolder.registerLocalRef(declarationPsi)
        if (declarationPsi is CjConstructor<*>) {
            refHolder.registerLocalRef(declarationPsi.getContainingTypeStatement())
        }
        if (declarationPsi is CjEnumConstructor) {
            declarationPsi.getStrictParentOfType<CjEnum>()?.let(refHolder::registerLocalRef)
        }
    }

    private fun collectCandidateDeclarations(
        session: CaSession,
        psiElements: List<PsiElement>,
    ): List<CjElement> {
        val candidates = mutableListOf<CjElement>()
        for (element in psiElements) {
            ProgressManager.checkCanceled()
            when (element) {
                is CjVarOrEnumPattern -> {
                    if (!isApplicableByPsi(element)) continue
                    val resolved = element.reference?.let { ref ->
                        CangJieSemanticHighlightingRules.resolveSuccessfulSymbol(session, ref)
                    }
                    if (resolved !is CaEnumConstructorSymbol) {
                        candidates.add(element)
                    }
                }

                is CjBindingPattern,
                is CjTypePattern,
                is CjParameter,
                is CjFieldVariable,
                is CjNamedDeclaration,
                is CjPrimaryConstructor,
                is CjSecondaryConstructor,
                is CjEnumConstructor -> {
                    if (isApplicableByPsi(element)) candidates.add(element)
                }
            }
        }
        return candidates
    }

    /**
     * 收集当前文件内全部未使用的声明问题，供 [CangJieUnusedSymbolInspection] 生成编辑器灰显与问题报告。
     */
    internal fun collectUnusedDeclarations(): List<UnusedDeclarationProblem> {
        val allElements = collectAllFileElements(cjFile)
        val candidates = analyze(cjFile) {
            val session = this
            registerLocalReferences(session, allElements)
            collectCandidateDeclarations(session, allElements)
        }

        val problems = mutableListOf<UnusedDeclarationProblem>()
        for (declaration in candidates) {
            ProgressManager.checkCanceled()
            evaluateDeclaration(declaration)?.let(problems::add)
        }
        return problems
    }

    internal fun collectHighlights(holder: HighlightInfoHolder) {
        if (!enabled) return
        val infoType = deadCodeInfoType ?: return
        val key = deadCodeKey
        val (inside, outside) = divideElementsByPriorityRange(cjFile, holder.annotationSession.priorityRange)
        val (insideCandidates, outsideCandidates) = analyze(cjFile) {
            val session = this
            registerLocalReferences(session, inside)
            registerLocalReferences(session, outside)
            collectCandidateDeclarations(session, inside) to collectCandidateDeclarations(session, outside)
        }

        fun emitAll(candidates: List<CjElement>) {
            for (declaration in candidates) {
                ProgressManager.checkCanceled()
                val problem = evaluateDeclaration(declaration) ?: continue
                val builder = HighlightInfo.newHighlightInfo(infoType)
                    .range(problem.element)
                    .descriptionAndTooltip(problem.message)
                if (key != null) {
                    problem.quickFixes.filterIsInstance<LocalQuickFixAndIntentionActionOnPsiElement>().forEach { fix ->
                        builder.registerFix(fix, null, null, null, key)
                    }
                }
                builder.create()?.let(holder::add)
            }
        }

        // highlight visible symbols first
        emitAll(insideCandidates)
        emitAll(outsideCandidates)
    }

    private fun collectAllFileElements(file: PsiFile): List<PsiElement> {
        val result = ArrayList<PsiElement>()
        val stack = ArrayDeque<PsiElement>()
        for (root in file.viewProvider.allFiles) {
            stack.addLast(root)
        }
        while (stack.isNotEmpty()) {
            ProgressManager.checkCanceled()
            val element = stack.removeLast()
            result.add(element)
            var child = element.lastChild
            while (child != null) {
                stack.addLast(child)
                child = child.prevSibling
            }
        }
        return result
    }

    /** 按可视优先区间拆分文件 PSI 树，避免依赖内部 `Divider` API。 */
    private fun divideElementsByPriorityRange(
        file: PsiFile,
        priorityRange: TextRange,
    ): Pair<List<PsiElement>, List<PsiElement>> {
        val inside = ArrayList<PsiElement>()
        val outside = ArrayList<PsiElement>()
        val stack = ArrayDeque<PsiElement>()
        for (root in file.viewProvider.allFiles) {
            stack.addLast(root)
        }
        while (stack.isNotEmpty()) {
            ProgressManager.checkCanceled()
            val element = stack.removeLast()
            val range = element.textRange
            if (range != null && priorityRange.intersects(range)) {
                inside.add(element)
            } else {
                outside.add(element)
            }
            var child = element.lastChild
            while (child != null) {
                stack.addLast(child)
                child = child.prevSibling
            }
        }
        return inside to outside
    }

    private fun evaluateDeclaration(declaration: CjElement): UnusedDeclarationProblem? {
        if (!isApplicableByPsi(declaration)) return null
        if (refHolder.isUsedLocally(declaration)) return null
        val inspection = deadCodeInspection
        if (inspection != null && SuppressionUtil.inspectionResultSuppressed(declaration, inspection)) return null
        if (isEntryPoint(declaration)) return null
        if (hasNonTrivialUsages(declaration, mustBeLocallyReferenced(declaration))) return null

        val problemPsiElement = getProblemPsiElement(declaration) ?: return null
        val displayName = declarationDisplayName(declaration) ?: return null
        val message = CangJieBundle.message("0.1.is.never.used", declarationKindText(declaration), displayName)
        return UnusedDeclarationProblem(
            element = problemPsiElement,
            message = message,
            quickFixes = createQuickFixes(declaration),
        )
    }

    internal fun isApplicableByPsi(declaration: CjElement): Boolean = when (declaration) {
        is CjMainFunction -> false
        is CjExtend -> false
        is CjFinalizer -> false
        is CjParameter -> !declaration.isFunctionTypeParameter() &&
            !declaration.isIgnoredByName() &&
            !declaration.isOperatorFunctionParameter() &&
            !declaration.isParameterOfAbstractOrBodylessCallable()
        is CjPrimaryConstructor, is CjSecondaryConstructor, is CjEnumConstructor -> true
        is CjNamedDeclaration -> !declaration.isIgnoredByName() &&
            !declaration.hasModifier(CjTokens.OVERRIDE_KEYWORD) &&
            !declaration.hasModifier(CjTokens.REDEF_KEYWORD)
        is CjBindingPattern -> declaration.nameIdentifier != null && !declaration.isIgnoredPatternName()
        is CjTypePattern -> declaration.nameIdentifier != null && !declaration.isIgnoredPatternName()
        is CjVarOrEnumPattern -> declaration.nameIdentifier != null && !declaration.isIgnoredPatternName()
        else -> false
    }

    private fun mustBeLocallyReferenced(declaration: CjElement): Boolean = when (declaration) {
        is CjParameter -> !declaration.hasLetOrVar()
        is CjNamedPattern -> {
            val ownerVariable = declaration.owningPatternVariable()
            if (ownerVariable != null) {
                ownerVariable.hasModifier(CjTokens.PRIVATE_KEYWORD) || CjPsiUtil.isLocal(ownerVariable)
            } else {
                true
            }
        }
        is CjDeclaration -> declaration.hasModifier(CjTokens.PRIVATE_KEYWORD) || CjPsiUtil.isLocal(declaration)
        is CjEnumConstructor -> declaration.hasModifier(CjTokens.PRIVATE_KEYWORD)
        else -> false
    }

    private fun hasNonTrivialUsages(declaration: CjElement, localOnly: Boolean): Boolean {
        if (localOnly) return false

        val searchHelper = PsiSearchHelper.getInstance(cjFile.project)
        val rawUseScope = searchHelper.getUseScope(declaration)
        // 只读外部依赖库（如 stdlib `.cjo`）不会反向引用当前项目源码声明，
        // 收窄到项目源码范围可防止 `compute` / `value` 等常见词命中外部库词频上限而被误判为已使用。
        val useScope = if (rawUseScope is GlobalSearchScope) {
            rawUseScope.intersectWith(GlobalSearchScope.projectScope(cjFile.project))
        } else {
            rawUseScope
        }
        // 接口/可重写成员若有子类型或 `extend <: Interface` 实现/重写，或本身隐式实现了接口成员，
        // 即使没有直接按该声明触发的调用点，也属于已被多态契约消费的声明。
        if (hasHierarchyUsages(declaration, useScope)) return true
        if (useScope is GlobalSearchScope) {
            val name = declarationDisplayName(declaration)
            if (!name.isNullOrEmpty()) {
                when (searchHelper.isCheapEnoughToSearch(name, useScope, cjFile)) {
                    PsiSearchHelper.SearchCostResult.ZERO_OCCURRENCES -> return false
                    PsiSearchHelper.SearchCostResult.TOO_MANY_OCCURRENCES -> return true
                    PsiSearchHelper.SearchCostResult.FEW_OCCURRENCES -> Unit
                }
            }
        }
        return referenceExists(declaration, useScope) { reference ->
            !isTrivialReference(reference, declaration)
        }
    }

    /**
     * 复用与继承 Gutter 图标一致的语义层级导航服务判定多态关系：
     * 1. 未显式写 `override`/`redef` 但实现了超类型成员的方法/属性，视为已参与契约实现；
     * 2. 被子类型或 `extend <: Interface` 实现/重写的接口或开放成员，视为已被实现方使用。
     */
    private fun hasHierarchyUsages(declaration: CjElement, useScope: SearchScope): Boolean {
        if (declaration !is CjTypeStatement && declaration !is CjNamedFunction && declaration !is CjProperty) return false
        val project = cjFile.project
        if (DumbService.isDumb(project)) return false
        val navigationService = CangJieHierarchyNavigationService.getInstanceOrNull(project) ?: return false

        // 类型被继承或由 extend 实现也是使用；与实现 Gutter 共用语义查询，包含本文件的实现者。
        if (declaration is CjTypeStatement) {
            if (!mayBeSubclassedSyntaxCheck(declaration)) return false
            val hierarchyScope = useScope as? GlobalSearchScope ?: GlobalSearchScope.projectScope(project)
            return navigationService.hasInheritors(declaration, hierarchyScope)
        }

        if (mayOverrideSuperMemberSyntaxCheck(declaration) &&
            navigationService.findDirectSuperTargets(declaration).isNotEmpty()
        ) {
            return true
        }
        if (mayBeOverriddenSyntaxCheck(declaration)) {
            val hierarchyScope = useScope as? GlobalSearchScope ?: GlobalSearchScope.projectScope(project)
            if (navigationService.hasOverridingMembers(declaration, hierarchyScope)) {
                return true
            }
        }
        return false
    }

    private fun mayOverrideSuperMemberSyntaxCheck(member: CjDeclaration): Boolean {
        if (member.hasModifier(CjTokens.PRIVATE_KEYWORD)) return false
        val owner = member.getStrictParentOfType<CjTypeStatement>() ?: return false
        if (member.hasModifier(CjTokens.OVERRIDE_KEYWORD) || member.hasModifier(CjTokens.REDEF_KEYWORD)) {
            return true
        }
        return owner.superTypeListEntries.isNotEmpty()
    }

    private fun mayBeOverriddenSyntaxCheck(member: CjDeclaration): Boolean {
        if (member.hasModifier(CjTokens.PRIVATE_KEYWORD)) return false
        val owner = member.getStrictParentOfType<CjTypeStatement>() ?: return false
        if (owner is CjInterface) return true
        if (owner !is CjClass || !mayBeSubclassedSyntaxCheck(owner)) return false
        return member.hasModifier(CjTokens.OPEN_KEYWORD) ||
            member.hasModifier(CjTokens.ABSTRACT_KEYWORD) ||
            member.hasModifier(CjTokens.STATIC_KEYWORD)
    }

    private fun mayBeSubclassedSyntaxCheck(typeStatement: CjTypeStatement): Boolean = when (typeStatement) {
        is CjInterface -> true
        is CjClass -> typeStatement.hasModifier(CjTokens.OPEN_KEYWORD) ||
            typeStatement.hasModifier(CjTokens.ABSTRACT_KEYWORD) ||
            typeStatement.hasModifier(CjTokens.SEALED_KEYWORD)
        else -> false
    }

    private fun referenceExists(
        declaration: PsiElement,
        scope: SearchScope,
        predicate: (PsiReference) -> Boolean,
    ): Boolean {
        return !ReferencesSearch.search(declaration, scope).forEach(Processor { reference ->
            !predicate(reference)
        })
    }

    private fun isTrivialReference(reference: PsiReference, declaration: PsiElement): Boolean {
        val refElement = reference.element
        if (PsiTreeUtil.isAncestor(declaration, refElement, false)) return true
        if (refElement.parent is CjValueArgumentName) return true
        return false
    }

    internal fun getProblemPsiElement(declaration: CjElement): PsiElement? = when (declaration) {
        // CjConstructor 继承 CjNamedDeclaration，必须排在 CjNamedDeclaration 分支之前，
        // 避免 CjSecondaryConstructor 因 nameIdentifier == null 回退到整个构造器声明（含方法体）。
        is CjPrimaryConstructor ->
            declaration.getInitKeyword() ?: declaration.nameIdentifier ?: declaration.getConstructorKeyword() ?: declaration
        is CjSecondaryConstructor ->
            declaration.node.findChildByType(CjTokens.INIT_KEYWORD)?.psi ?: declaration.nameIdentifier ?: declaration
        is CjEnumConstructor -> declaration.nameIdentifier ?: declaration
        is CjNamedDeclaration -> declaration.nameIdentifier ?: declaration
        is PsiNameIdentifierOwner -> declaration.nameIdentifier ?: declaration
        else -> declaration
    }

    private fun isEntryPoint(declaration: CjElement): Boolean = declaration is CjMainFunction

    private fun createQuickFixes(declaration: CjElement): List<LocalQuickFix> {
        val safeDeleteTarget = when (declaration) {
            is CjNamedPattern -> {
                val ownerVariable = declaration.owningPatternVariable()
                if (ownerVariable != null && ownerVariable.pattern === declaration) ownerVariable else null
            }
            is CjDeclaration -> declaration
            is CjEnumConstructor -> declaration
            else -> null
        } ?: return emptyList()

        return listOf(CangJieSafeDeleteFix(safeDeleteTarget))
    }

    private fun declarationDisplayName(declaration: CjElement): String? = when (declaration) {
        is CjPrimaryConstructor -> declaration.getContainingTypeStatement().name ?: declaration.name ?: declaration.text
        is CjSecondaryConstructor -> declaration.getContainingTypeStatement().name ?: declaration.name ?: declaration.text
        is CjEnumConstructor -> declaration.name
        is CjNamedDeclaration -> declaration.name ?: declaration.nameIdentifier?.text
        is CjNamedPattern -> declaration.name ?: (declaration as? PsiNameIdentifierOwner)?.nameIdentifier?.text
        else -> null
    }

    private fun declarationKindText(declaration: CjElement): String = when (declaration) {
        is CjParameter -> "Parameter"
        is CjTypeParameter -> "Type parameter"
        is CjProperty -> "Property"
        is CjFieldVariable -> "Field"
        is CjNamedPattern -> "Variable"
        is CjMainFunction, is CjNamedFunction -> "Function"
        is CjMacroDeclaration -> "Macro"
        is CjTypeAlias -> "Type alias"
        is CjInterface -> "Interface"
        is CjStruct -> "Struct"
        is CjEnum -> "Enum"
        is CjClass -> "Class"
        is CjPrimaryConstructor, is CjSecondaryConstructor -> "Constructor"
        is CjEnumConstructor -> "Enum constructor"
        else -> "Declaration"
    }

    private fun CjNamedDeclaration.isIgnoredByName(): Boolean = nameIdentifier?.text == "_"

    private fun CjNamedPattern.isIgnoredPatternName(): Boolean {
        val nameText = name ?: (this as? PsiNameIdentifierOwner)?.nameIdentifier?.text
        return nameText.isNullOrBlank() || nameText == "_"
    }

    private fun CjNamedPattern.owningPatternVariable(): CjPatternVariable? {
        var current: PsiElement? = parent
        while (current is CjCasePatternElement) {
            current = current.parent
        }
        return current as? CjPatternVariable
    }

    private fun CjParameter.isOperatorFunctionParameter(): Boolean =
        getStrictParentOfType<CjNamedFunction>()?.hasModifier(CjTokens.OPERATOR_KEYWORD) == true

    private fun CjParameter.isParameterOfAbstractOrBodylessCallable(): Boolean {
        val owner = getStrictParentOfType<CjDeclarationWithBody>() ?: return false
        if (owner.bodyExpression == null) return true
        return owner.hasModifier(CjTokens.ABSTRACT_KEYWORD) ||
            owner.hasModifier(CjTokens.FOREIGN_KEYWORD) ||
            owner.hasModifier(CjTokens.OPEN_KEYWORD) ||
            owner.hasModifier(CjTokens.OVERRIDE_KEYWORD) ||
            owner.hasModifier(CjTokens.REDEF_KEYWORD)
    }
}

class CangJieRefsHolder(private val containingFile: CjFile) {
    private val localRefs = mutableSetOf<PsiElement>()

    fun registerLocalRef(declaration: PsiElement?) {
        if (declaration != null && declaration.containingFile == containingFile) {
            localRefs += declaration
        }
    }

    fun isUsedLocally(declaration: CjElement): Boolean {
        return localRefs.contains(declaration)
    }
}

internal class CangJieSafeDeleteFix(declaration: PsiElement) : LocalQuickFixAndIntentionActionOnPsiElement(declaration) {
    @Nls
    private val name: String = when (declaration) {
        is CjPrimaryConstructor -> CangJieBundle.message("safe.delete.primary.ctor.text.0", declaration.getContainingTypeStatement().name ?: declaration.text)
        is CjSecondaryConstructor -> CangJieBundle.message("safe.delete.secondary.ctor.text.0", declaration.getContainingTypeStatement().name ?: declaration.text)
        is CjParameter -> CangJieBundle.message("safe.delete.parameter.text.0", declaration.name ?: declaration.text)
        is CjEnumConstructor -> CangJieBundle.message("safe.delete.enum.entry.text.0", declaration.name ?: declaration.text)
        is CjPatternVariable -> {
            val bindingName = (declaration.pattern as? CjNamedPattern)?.name ?: declaration.text
            CangJieBundle.message("safe.delete.text.0", bindingName)
        }
        is CjNamedDeclaration -> CangJieBundle.message("safe.delete.text.0", declaration.name ?: declaration.text)
        else -> CangJieBundle.message("safe.delete.family")
    }

    override fun getText(): @IntentionName String = name

    override fun getFamilyName(): String = CangJieBundle.message("safe.delete.family")

    override fun startInWriteAction(): Boolean = false

    override fun invoke(
        project: Project,
        file: PsiFile,
        editor: Editor?,
        startElement: PsiElement,
        endElement: PsiElement,
    ) {
        SafeDeleteHandler.invoke(project, arrayOf(startElement), false)
    }
}
