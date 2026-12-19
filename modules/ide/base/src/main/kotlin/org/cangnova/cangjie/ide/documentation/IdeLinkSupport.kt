package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerUtil
import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.components.declaredMemberScope
import org.cangnova.cangjie.analysis.api.symbols.CaClassSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaTypeAliasSymbol
import org.cangnova.cangjie.analysis.api.types.symbol
import org.cangnova.cangjie.documentation.api.DocumentationContainer
import org.cangnova.cangjie.documentation.api.DocumentationLink
import org.cangnova.cangjie.documentation.html.DocumentationLinkSupport
import org.cangnova.cangjie.highlighter.CDocRenderer
import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjBlockExpression
import org.cangnova.cangjie.psi.CjDeclarationWithBody
import org.cangnova.cangjie.psi.CjFile

/** 通过 Analysis API 为 IDE HTML 渲染器解析文档链接和示例源码。 */
internal class IdeLinkSupport(
    private val project: Project,
    private val session: CaSession,
    private val useSiteFile: CjFile?,
    private val container: DocumentationContainer?,
) : DocumentationLinkSupport {
    override fun hyperlink(link: DocumentationLink, label: String): String? {
        val target = resolve(link) ?: return null
        val highlighted = if (DocumentationSettings.isSemanticHighlightingOfLinksEnabled()) {
            CDocRenderer.highlight(label, project) { asClassName }
        } else {
            label
        }
        return buildString { DocumentationManagerUtil.createHyperlink(this, label, highlighted, false) }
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
        val parts = (link.fqName ?: link.label).split('.').filter(String::isNotBlank)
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
        return resolveTopLevel(packageName, name)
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

    private fun resolveTopLevel(packageName: FqName, name: Name): PsiElement? {
        val classes = session.getTopLevelClassLikeSymbols(packageName, name).mapNotNull(CaSymbol::psi).toList()
        val callables = session.getTopLevelCallableSymbols(packageName, name).mapNotNull(CaSymbol::psi).toList()
        return (classes + callables).singleOrNull()
    }
}
