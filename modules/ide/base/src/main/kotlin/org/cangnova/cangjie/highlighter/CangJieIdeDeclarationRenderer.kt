package org.cangnova.cangjie.highlighter

import com.google.common.html.HtmlEscapers
import com.intellij.codeInsight.documentation.DocumentationManagerUtil
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.components.containingDeclaration
import org.cangnova.cangjie.analysis.api.components.type
import org.cangnova.cangjie.analysis.api.renderer.base.CaKeywordRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.CaKeywordsRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.PrettyPrinter
import org.cangnova.cangjie.analysis.api.renderer.base.prettyPrint
import org.cangnova.cangjie.analysis.api.renderer.declarations.CaDeclarationNameRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.CaDeclarationRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.bodies.CaPropertyAccessorsRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.impl.CaDeclarationRendererForSource
import org.cangnova.cangjie.analysis.api.renderer.base.annotations.CaAnnotationRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.annotations.CaAnnotationValueRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.annotations.renderers.CaAnnotationArgumentsRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.annotations.renderers.CaAnnotationListRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.annotations.renderers.CaAnnotationQualifierRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.renderers.callables.CaCallableReturnTypeRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.renderers.callables.CaValueParameterSymbolRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.modifiers.CaDeclarationModifiersRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.modifiers.CaModifierListRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.modifiers.CaRendererModalityModifierProvider
import org.cangnova.cangjie.analysis.api.renderer.declarations.modifiers.CaRendererOtherModifiersProvider
import org.cangnova.cangjie.analysis.api.renderer.declarations.modifiers.CaRendererVisibilityModifierProvider
import org.cangnova.cangjie.analysis.api.renderer.declarations.renderers.callables.CaCallableParameterRenderer
import org.cangnova.cangjie.analysis.api.renderer.types.CaTypeRenderer
import org.cangnova.cangjie.analysis.api.renderer.types.renderers.CaFunctionalTypeKindRenderer
import org.cangnova.cangjie.analysis.api.renderer.types.renderers.CaFunctionalTypeRenderer
import org.cangnova.cangjie.analysis.api.renderer.types.renderers.CaTypeNameRenderer
import org.cangnova.cangjie.analysis.api.renderer.types.renderers.CaUsualClassTypeRenderer
import org.cangnova.cangjie.analysis.api.symbols.*
import org.cangnova.cangjie.analysis.api.symbols.markers.CaNamedSymbol
import org.cangnova.cangjie.analysis.api.types.CaClassLikeType
import org.cangnova.cangjie.analysis.api.types.CaTypeParameterType
import org.cangnova.cangjie.analysis.api.types.CaUsualClassType
import org.cangnova.cangjie.analysis.api.useSiteSession
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjParameter
import org.cangnova.cangjie.psi.CjClass
import org.cangnova.cangjie.psi.CjInterface
import org.cangnova.cangjie.psi.CjModifierListOwner
import org.cangnova.cangjie.psi.CjTypeStatement
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.render as renderName

internal class CangJieIdeDeclarationRenderer(
    private var highlightingManager: CangJieIdeDescriptorRendererHighlightingManager<CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes> = CangJieIdeDescriptorRendererHighlightingManager.NO_HIGHLIGHTING,
    private val rootSymbol: CaDeclarationSymbol? = null
) {

    context(_: CaSession)

    internal fun renderFunctionTypeParameter(parameter: CjParameter): String = prettyPrint {
        parameter.nameAsName?.let { name -> withSuffix(highlight(": ") { asColon }) { append(highlight(name.renderName()) { asParameter }) } }
        parameter.typeReference?.type?.let { type ->
            renderer.typeRenderer.renderType(useSiteSession, type, this)
        }

    }

    private fun highlight(
        value: String,
        attributesBuilder: CangJieIdeDescriptorRendererHighlightingManager<CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes>.() -> CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes
    ): String {
        return with(highlightingManager) { buildString { appendHighlighted(value, attributesBuilder()) } }
    }

    fun createNameRenderer(): CaDeclarationNameRenderer {
        return CaDeclarationNameRenderer { analysisSession, name, symbol, declarationRenderer, printer ->
            renderHighlightedName(name, symbol, printer)
        }
    }

    internal val renderer = CaDeclarationRendererForSource.WITH_SHORT_NAMES.with {
        nameRenderer = createNameRenderer()
        keywordsRenderer = keywordsRenderer.keywordsRenderer()
        modifiersRenderer = modifiersRenderer.modifiersRenderer()
        annotationRenderer = annotationRenderer.annotationRenderer()
        propertyAccessorsRenderer = CaPropertyAccessorsRenderer.NONE

        returnTypeRenderer = createReturnTypeRenderer()
        typeRenderer = typeRenderer.with {
            typeNameRenderer = createTypeNameRenderer()
            functionalTypeRenderer = createFunctionalTypeRenderer()
            usualClassTypeRenderer = createUsualClassTypeRenderer()
            annotationsRenderer = annotationRenderer
        }

        valueParametersRenderer = createValueParametersRenderer()

        valueParameterRenderer =
            CaValueParameterSymbolRenderer { analysisSession, symbol, declarationRenderer, printer ->
                printer {
                    highlight(" = ") { asOperationSign }.separated(
                        {
                            callableSignatureRenderer.renderCallableSignature(
                                analysisSession,
                                symbol,
                                keyword = null,
                                declarationRenderer,
                                printer,
                            )
                        },
                        { parameterDefaultValueRenderer.renderDefaultValue(analysisSession, symbol, printer) },
                    )
                }
            }
    }

    private fun CaAnnotationRenderer.annotationRenderer(): CaAnnotationRenderer = with {
        annotationListRenderer = CaAnnotationListRenderer { analysisSession, owner, annotationRenderer, printer ->
            val annotations = owner.annotations
            if (annotations.isEmpty()) return@CaAnnotationListRenderer

            printer {
                printCollection(
                    annotations,
                    separator = when (owner) {
                        is CaValueParameterSymbol -> " "
                        is CaDeclarationSymbol -> "\n"
                        else -> " "
                    },
                ) { annotation ->
                    append(highlight("@") { asAnnotationName })
                    annotationRenderer.annotationQualifierRenderer.renderQualifier(
                        analysisSession,
                        annotation,
                        owner,
                        annotationRenderer,
                        this,
                    )
                    annotationRenderer.annotationArgumentsRenderer.renderAnnotationArguments(
                        analysisSession,
                        annotation,
                        owner,
                        annotationRenderer,
                        this,
                    )
                }
            }
        }
        annotationQualifierRenderer = CaAnnotationQualifierRenderer { _, annotation, _, _, printer ->
            val classId = annotation.classId
            val shortClassName = classId?.shortClassName
            when {
                annotation.builtInKind != null -> {
                    val name = annotation.shortName?.renderName()
                        ?: "ERROR_ANNOTATION"
                    printer.append(highlight(name) { if (annotation.shortName == null) asError else asAnnotationName })
                }

                classId != null && shortClassName != null && !shortClassName.isSpecial -> {
                    val link = StringBuilder()
                    DocumentationManagerUtil.createHyperlink(
                        link,
                        classId.asSingleFqName().asString(),
                        (annotation.shortName ?: shortClassName).renderName(),
                        true,
                    )
                    printer.append(highlight(link.toString()) { asAnnotationName })
                }

                else -> {
                    val name = annotation.shortName?.renderName() ?: "ERROR_ANNOTATION"
                    printer.append(highlight(name) { asError })
                }
            }
        }
        annotationArgumentsRenderer = CaAnnotationArgumentsRenderer { _, annotation, _, _, printer ->
            if (annotation.arguments.isEmpty()) return@CaAnnotationArgumentsRenderer

            printer {
                append(highlight("[") { asBrackets })
                printCollection(annotation.arguments, separator = ", ") { argument ->
                    append(highlight(argument.name.renderName()) { asAnnotationAttributeName })
                    append(highlight(":") { asColon })
                    append(" ")

                    val highlightedValue = buildString {
                        with(highlightingManager) {
                            appendCodeSnippetHighlightedByLexer(CaAnnotationValueRenderer.render(argument.expression))
                        }
                    }
                    append(highlightedValue)
                }
                append(highlight("]") { asBrackets })
            }
        }
    }


    fun createReturnTypeRenderer(): CaCallableReturnTypeRenderer {
        return object : CaCallableReturnTypeRenderer {
            override fun renderReturnType(
                analysisSession: CaSession,
                symbol: CaCallableSymbol,
                declarationRenderer: CaDeclarationRenderer,
                printer: PrettyPrinter
            ) {
                if (symbol is CaConstructorSymbol) return
                declarationRenderer.typeRenderer.renderType(analysisSession, symbol.returnType, printer)
            }
        }
    }

    fun createUsualClassTypeRenderer(): CaUsualClassTypeRenderer {
        return object : CaUsualClassTypeRenderer {
            override fun renderType(
                analysisSession: CaSession,
                type: CaUsualClassType,
                typeRenderer: CaTypeRenderer,
                printer: PrettyPrinter,
            ): Unit = printer {
                " ".separated(
                    { typeRenderer.annotationsRenderer.renderAnnotations(analysisSession, type, this) },
                    {
                        typeRenderer.classIdRenderer.renderClassTypeQualifier(
                            analysisSession,
                            type,
                            type.qualifiers,
                            typeRenderer,
                            this,
                        )
                        typeRenderer.typeNameRenderer.renderName(
                            analysisSession,
                            type.classId.shortClassName,
                            type,
                            typeRenderer,
                            this,
                        )
                        printCollectionIfNotEmpty(
                            type.typeArguments,
                            prefix = highlight("<".escape()) { asOperationSign },
                            postfix = highlight(">".escape()) { asOperationSign },
                        ) { typeArgument ->
                            typeRenderer.renderType(analysisSession, typeArgument, this)
                        }
                    },
                )
            }
        }
    }

    private fun createTypeNameRenderer(): CaTypeNameRenderer =
        CaTypeNameRenderer { analysisSession, name, owner, _, printer ->
            val fqName = with(analysisSession) {
                when (owner) {
                    is CaClassLikeType -> owner.classId.asSingleFqName()
                    is CaTypeParameterType -> owner.symbol.containingDeclaration
                        ?.fqNameIfPackageOrNonLocal()
                        ?.child(name)
                        ?: FqName.topLevel(name)

                    else -> FqName.topLevel(name)
                }
            }
            val pathSegments = fqName.pathSegments()
            val qualifiedName = pathSegments
                .take(pathSegments.indexOf(name) + 1)
                .joinToString(".")
            val link = StringBuilder()
            DocumentationManagerUtil.createHyperlink(link, qualifiedName, name.renderName(), true)
            printer.append(
                highlight(link.toString()) {
                    if (owner is CaTypeParameterType) asTypeParameterName else asClassName
                },
            )
        }

    private fun createFunctionalTypeRenderer(): CaFunctionalTypeRenderer =
        CaFunctionalTypeRenderer { analysisSession, type, typeRenderer, printer ->
            printer {
                val annotationsRendered = checkIfPrinted {
                    typeRenderer.annotationsRenderer.renderAnnotations(analysisSession, type, this)
                }
                if (annotationsRendered) append(highlight("(") { asParentheses })
                CaFunctionalTypeKindRenderer.WITH_KIND_KEYWORDS.renderKind(typeRenderer, type, this)
                append(highlight("(") { asParentheses })
                printCollection(type.parameterTypes) { parameterType ->
                    typeRenderer.renderType(analysisSession, parameterType, this)
                }
                if (type.hasVariableLengthArgument) {
                    if (type.parameterTypes.isNotEmpty()) append(", ")
                    append("...")
                }
                append(highlight(")") { asParentheses })
                append(" ")
                append(highlight("->") { asArrow })
                append(" ")
                typeRenderer.renderType(analysisSession, type.returnType, this)
                if (annotationsRendered) append(highlight(")") { asParentheses })
            }
        }

    fun createValueParametersRenderer(): CaCallableParameterRenderer {
        return object : CaCallableParameterRenderer {
            override fun renderValueParameters(
                analysisSession: CaSession,
                symbol: CaCallableSymbol,
                declarationRenderer: CaDeclarationRenderer,
                printer: PrettyPrinter,
            ) {
                val valueParameters = when (symbol) {
                    is CaFunctionSymbol -> symbol.valueParameters
                    else -> return
                }
                if (valueParameters.isEmpty()) {
                    printer.append("()")
                    return
                }
                printer.printCollection(
                    valueParameters,
                    prefix = "(",
                    postfix = ")",
                    separator = ", ",
                ) {
                    declarationRenderer.renderDeclaration(analysisSession, it, printer)
                }
            }
        }
    }

    private fun CaDeclarationModifiersRenderer.modifiersRenderer(): CaDeclarationModifiersRenderer {
        val originalOtherModifiersProvider = otherModifiersProvider
        return with {
            visibilityProvider = CaRendererVisibilityModifierProvider.WITH_IMPLICIT_VISIBILITY
            modalityProvider = CaRendererModalityModifierProvider { symbol -> symbol.quickDocModalityModifier() }
            otherModifiersProvider = CaRendererOtherModifiersProvider { symbol ->
                originalOtherModifiersProvider.getOtherModifiers(symbol)
            }
            modifierListRenderer = CaModifierListRenderer { analysisSession, symbol, declarationModifiersRenderer, printer ->
                printer {
                    " ".separated(
                        {
                            if (symbol !is CaTypeParameterSymbol && symbol is CaNamedSymbol && symbol.visibility == CaSymbolVisibility.LOCAL) {
                                append(highlight("local") { asKeyword })
                            }
                        },
                        {
                            val modifiers = buildList {
                                declarationModifiersRenderer.visibilityProvider.getVisibilityModifier(symbol)?.let(::add)
                                val modality = declarationModifiersRenderer.modalityProvider.getModalityModifier(symbol)
                                modality?.let(::add)
                                addAll(declarationModifiersRenderer.otherModifiersProvider.getOtherModifiers(symbol))
                            }
                                .distinct()
                                .let { declarationModifiersRenderer.modifiersSorter.sort(analysisSession, it, symbol) }
                                .ifEmpty { return@CaModifierListRenderer }

                            printCollection(modifiers, separator = " ") { modifier ->
                                append(highlight(modifier) { asKeyword })
                            }
                            append(" ")
                        }
                    )
                }
            }
        }
    }

    /** Quick Doc 使用实际 modifier；隐式 ABSTRACT 只在 open 宿主语境中显示为 open。 */
    private fun CaDeclarationSymbol.quickDocModalityModifier(): String? {
        val modifierOwner = psi as? CjModifierListOwner
        when {
            modifierOwner?.hasModifier(CjTokens.ABSTRACT_KEYWORD) == true -> return "abstract"
            modifierOwner?.hasModifier(CjTokens.OPEN_KEYWORD) == true -> return "open"
            modifierOwner?.hasModifier(CjTokens.SEALED_KEYWORD) == true -> return "sealed"
        }

        return when (modality) {
            CaSymbolModality.OPEN -> "open"
            CaSymbolModality.ABSTRACT -> {
                val host = psi?.let { PsiTreeUtil.getParentOfType(it, CjTypeStatement::class.java) }
                if (host is CjInterface || host is CjClass && host.hasModifier(CjTokens.ABSTRACT_KEYWORD)) "open" else null
            }

            CaSymbolModality.FINAL,
            CaSymbolModality.SEALED,
            null,
            -> null
        }
    }

    private fun CaDeclarationSymbol.fqNameIfPackageOrNonLocal(): FqName? = when (this) {
        is CaClassLikeSymbol -> classId?.asSingleFqName()
        is CaCallableSymbol -> callableId
            ?.takeUnless { it.isLocal }
            ?.asSingleFqName()

        else -> null
    }

    private fun CaKeywordsRenderer.keywordsRenderer(): CaKeywordsRenderer = with {
        keywordRenderer = CaKeywordRenderer { analysisSession, keyword, owner, keywordsRenderer, printer ->
            if (keywordFilter.filter(analysisSession, keyword, owner)) {
                printer.append(highlight(keyword.value) { asKeyword })
            }
        }
    }

    /**
     * 声明渲染最终会进入文档 HTML 片段，因此这里先按符号语义生成带样式的字符串，
     * 再整体交给 PrettyPrinter，保持 analysis renderer 与 IDE 高亮职责分离。
     */
    private fun renderHighlightedName(
        name: Name,
        symbol: CaNamedSymbol?,
        printer: PrettyPrinter,
    ) {
        val renderedName = name.asString()
        val highlightedName = buildString {
            with(highlightingManager) {
                appendHighlighted(renderedName, attributeFor(symbol))
            }
        }
        printer.append(highlightedName)
    }

    private fun attributeFor(
        symbol: CaNamedSymbol?,
    ): CangJieIdeDescriptorRendererHighlightingManager.Companion.Attributes =
        with(highlightingManager) {
            when (symbol) {
                is CaClassSymbol -> when (symbol.classKind) {
                    CaClassKind.CLASS -> asClassName
                    CaClassKind.INTERFACE -> asInterfaceName
                    CaClassKind.STRUCT -> asStructName
                    CaClassKind.ENUM -> asEnumName
                    // primitive 合成符号没有源码声明形态；文档渲染按类名样式呈现，
                    // 与反编译文本中 primitive 类型的展示一致。
                    CaClassKind.PRIMITIVE -> asClassName
                }

                is CaTypeAliasSymbol -> asTypeAlias
                is CaTypeParameterSymbol -> asTypeParameterName
                is CaNamedFunctionSymbol -> asFunDeclaration
                is CaValueParameterSymbol -> asParameter
                is CaPropertySymbol -> asInstanceProperty
                is CaFieldSymbol -> asInstanceVariable
                is CaLocalVariableSymbol -> asLocalVarOrLet
                is CaPackageSymbol -> asPackageName
                else -> asInfo
            }
        }
}

private fun String.escape(): String = HtmlEscapers.htmlEscaper().escape(this)
