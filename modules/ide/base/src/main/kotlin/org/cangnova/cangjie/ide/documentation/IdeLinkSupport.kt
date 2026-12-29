@file:OptIn(
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerUtil
import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiQualifiedNamedElement
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.components.declaredMemberScope
import org.cangnova.cangjie.analysis.api.components.getPackageScope
import org.cangnova.cangjie.analysis.api.symbols.CaClassKind
import org.cangnova.cangjie.analysis.api.symbols.CaClassSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaFunctionSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaMacroSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPropertySymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolModality
import org.cangnova.cangjie.analysis.api.symbols.CaTypeAliasSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaVariableSymbol
import org.cangnova.cangjie.analysis.api.types.symbol
import org.cangnova.cangjie.codeinsight.highlighting.CangJieHighlightInfoTypeSemanticNames
import org.cangnova.cangjie.documentation.api.DocumentationContainer
import org.cangnova.cangjie.documentation.api.DocumentationLink
import org.cangnova.cangjie.documentation.api.DocumentationLinkKind
import org.cangnova.cangjie.documentation.html.DocumentationLinkSupport
import org.cangnova.cangjie.idea.references.CDocReference
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocName
import org.cangnova.cangjie.lexer.cdoc.render.CDocRenderer as SharedCDocRenderer
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CangJiePsiFacade
import org.cangnova.cangjie.psi.CjBlockExpression
import org.cangnova.cangjie.psi.CjDeclarationWithBody
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedDeclaration
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.packgae.CangJiePackage

/** 通过 Analysis API 与 CDoc 引用解析为 IDE HTML 渲染器解析文档链接和示例源码。 */
internal class IdeLinkSupport(
    private val project: Project,
    private val session: CaSession,
    private val useSiteFile: CjFile?,
    private val container: DocumentationContainer?,
    private val contextElement: PsiElement? = null,
) : DocumentationLinkSupport {
    override fun hyperlink(link: DocumentationLink, label: String): String? {
        return when (link.kind) {
            DocumentationLinkKind.PACKAGE -> hyperlinkPackage(link, label)
            DocumentationLinkKind.PACKAGE_DECLARATION -> hyperlinkPackageDeclaration(link, label)
            DocumentationLinkKind.CDOC_REFERENCE -> hyperlinkCDocReference(link, label)
        }
    }

    private fun hyperlinkPackage(link: DocumentationLink, label: String): String? {
        val rawLink = (link.fqName ?: link.label).trim()
        if (rawLink.isEmpty()) return null
        val fqName = FqName(rawLink)
        val exists = with(session) { getPackageScope(fqName) != null } ||
            CangJiePsiFacade.getInstance(project).findPackage(fqName) != null
        if (!exists) return null
        val highlighted = if (DocumentationSettings.isSemanticHighlightingOfLinksEnabled()) {
            SharedCDocRenderer.highlightLinkTarget(label, null as TextAttributesKey?)
        } else {
            label
        }
        return buildString { DocumentationManagerUtil.createHyperlink(this, rawLink, highlighted, false) }
    }

    private fun hyperlinkPackageDeclaration(link: DocumentationLink, label: String): String? {
        val rawLink = (link.fqName ?: link.label).trim()
        if (rawLink.isEmpty()) return null
        val parts = rawLink.split('.').filter(String::isNotBlank)
        if (parts.size < 2) return hyperlinkCDocReference(link, label)

        val packageName = FqName.fromSegments(parts.dropLast(1))
        val name = Name.identifier(parts.last())
        // 直接从当前 CaSession 查顶层符号，不构造临时 CjBlockCodeFragment，也不物化 `.cjo` 反编译 PSI。
        val symbol = resolveTopLevelSymbol(packageName, name) ?: return null
        val highlighted = if (DocumentationSettings.isSemanticHighlightingOfLinksEnabled()) {
            SharedCDocRenderer.highlightLinkTarget(label, symbol.toLinkTextAttributesKey())
        } else {
            label
        }
        return buildString { DocumentationManagerUtil.createHyperlink(this, rawLink, highlighted, false) }
    }

    private fun hyperlinkCDocReference(link: DocumentationLink, label: String): String? {
        val target = resolve(link) ?: return null
        val targetRef = target.canonicalDocLinkTarget() ?: link.fqName ?: link.label
        val highlighted = if (DocumentationSettings.isSemanticHighlightingOfLinksEnabled()) {
            SharedCDocRenderer.highlightLinkTarget(label, target)
        } else {
            label
        }
        return buildString { DocumentationManagerUtil.createHyperlink(this, targetRef, highlighted, false) }
    }

    override fun sampleCode(link: DocumentationLink): String? {
        val target = resolve(link) ?: return null
        val declaration = target as? CjDeclarationWithBody
        val body = declaration?.bodyExpression
        val code = when (body) {
            is CjBlockExpression -> body.text.removeSurrounding("{", "}")
            null -> target.text
            else -> body.text
        }
        return code.trimIndent()
    }

    override fun containerIcon(container: DocumentationContainer): String = when (container) {
        is DocumentationContainer.Package -> "AllIcons.Nodes.Package"
        is DocumentationContainer.ClassLike -> CangJieQuickDocumentationIcons.classIconSource()
    }

    override fun fileIconSource(): String = CangJieQuickDocumentationIcons.fileIconSource()

    private fun resolve(link: DocumentationLink): PsiElement? {
        val rawLink = (link.fqName ?: link.label).trim()
        if (rawLink.isEmpty()) return null

        // 优先在文档所属声明的真实 PSI 上下文走 CDocReference 解析，支持 import、继承成员与跨包链接。
        resolveViaCDocReference(rawLink)?.let { return it }

        val parts = rawLink.split('.').filter(String::isNotBlank)
        if (parts.isEmpty()) return null

        val name = Name.identifier(parts.last())
        val memberContainer = when {
            parts.size > 1 -> resolveMemberContainer(parts.dropLast(1))
            container is DocumentationContainer.ClassLike -> resolveMemberContainer(container.fqName.split('.'))
            else -> null
        }
        if (memberContainer != null) {
            val memberScope = with(session) { memberContainer.declaredMemberScope }
            val members = memberScope.callables(name)
                .mapNotNull(CaSymbol::psi)
                .toList()
            members.singleOrNull()?.let { return it }
        }

        val packageName = when {
            parts.size > 1 -> FqName.fromSegments(parts.dropLast(1))
            container is DocumentationContainer.Package -> FqName.fromSegments(container.fqName.split('.'))
            container is DocumentationContainer.ClassLike -> FqName.fromSegments(container.fqName.split('.').dropLast(1))
            useSiteFile != null -> useSiteFile.packageFqName
            else -> FqName.ROOT
        }
        resolveTopLevel(packageName, name)?.let { return it }
        return CangJiePsiFacade.getInstance(project).findPackage(rawLink)
    }

    private fun resolveViaCDocReference(rawLink: String): PsiElement? {
        val anchor = (contextElement as? CjElement)?.takeIf { it.isValid } ?: return null
        val fragment = CjPsiFactory(project)
            .createBlockCodeFragment("/**[$rawLink]*/ let __p = 42", anchor)
        val cdocName = PsiTreeUtil.findChildOfType(fragment, CDocName::class.java) ?: return null
        return cdocName.references
            .filterIsInstance<CDocReference>()
            .firstOrNull()
            ?.multiResolve(incompleteCode = false)
            ?.firstOrNull()
            ?.element
    }

    private fun PsiElement.canonicalDocLinkTarget(): String? = when (this) {
        is CjNamedDeclaration -> fqName?.asString()?.takeIf(String::isNotBlank)
        is CangJiePackage -> qualifiedName?.takeIf(String::isNotBlank)
        is PsiQualifiedNamedElement -> qualifiedName?.takeIf(String::isNotBlank)
        else -> null
    }

    /**
     * 成员属于真实类型声明，typealias 自身不拥有声明成员作用域。
     * 别名限定的成员链接通过上游的完全展开类型定位真实容器；
     * 指向别名声明本身的链接仍由顶层符号查询保留其 PSI 身份。
     */
    private fun resolveMemberContainer(segments: List<String>): CaClassSymbol? {
        if (segments.isEmpty()) return null
        val fqName = FqName.fromSegments(segments)
        val classId = ClassId.topLevel(fqName)
        val parentPackage = FqName.fromSegments(segments.dropLast(1))
        val shortName = Name.identifier(segments.last())
        val symbol = session.getClassLikeSymbol(classId)
            ?: session.getTopLevelClassLikeSymbols(parentPackage, shortName).singleOrNull()
        return when (symbol) {
            is CaClassSymbol -> symbol
            is CaTypeAliasSymbol -> symbol.expandedType.symbol as? CaClassSymbol
            else -> null
        }
    }

    private fun resolveTopLevelSymbol(packageName: FqName, name: Name): CaSymbol? {
        session.getTopLevelClassLikeSymbols(packageName, name).firstOrNull()?.let { return it }
        return session.getTopLevelCallableSymbols(packageName, name).firstOrNull()
    }

    private fun CaSymbol.toLinkTextAttributesKey(): TextAttributesKey? = when (this) {
        is CaClassSymbol -> when (classKindOrNull) {
            CaClassKind.INTERFACE -> CangJieHighlightInfoTypeSemanticNames.INTERFACE.attributesKey
            CaClassKind.STRUCT -> CangJieHighlightInfoTypeSemanticNames.STRUCT.attributesKey
            CaClassKind.ENUM -> CangJieHighlightInfoTypeSemanticNames.ENUM.attributesKey
            CaClassKind.CLASS, CaClassKind.PRIMITIVE -> if (modality == CaSymbolModality.ABSTRACT) {
                CangJieHighlightInfoTypeSemanticNames.ABSTRACT_CLASS.attributesKey
            } else {
                CangJieHighlightInfoTypeSemanticNames.CLASS.attributesKey
            }

            null -> null
        }

        is CaTypeAliasSymbol -> CangJieHighlightInfoTypeSemanticNames.TYPE_ALIAS.attributesKey
        is CaMacroSymbol, is CaFunctionSymbol -> CangJieHighlightInfoTypeSemanticNames.FUNCTION_DECLARATION.attributesKey
        is CaPropertySymbol -> if (location == CaSymbolLocation.TOP_LEVEL) {
            CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE.attributesKey
        } else {
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_PROPERTY.attributesKey
        }

        is CaVariableSymbol -> if (location == CaSymbolLocation.TOP_LEVEL) {
            CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE.attributesKey
        } else {
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_VARIABLE.attributesKey
        }

        else -> null
    }

    private fun resolveTopLevel(packageName: FqName, name: Name): PsiElement? {
        val classes = session.getTopLevelClassLikeSymbols(packageName, name).mapNotNull(CaSymbol::psi).toList()
        val callables = session.getTopLevelCallableSymbols(packageName, name).mapNotNull(CaSymbol::psi).toList()
        return (classes + callables).singleOrNull()
    }
}
