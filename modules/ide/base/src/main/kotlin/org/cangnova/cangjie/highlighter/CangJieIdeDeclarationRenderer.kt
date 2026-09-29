package org.cangnova.cangjie.highlighter

import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.components.type
import org.cangnova.cangjie.analysis.api.renderer.base.CaKeywordRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.CaKeywordsRenderer
import org.cangnova.cangjie.analysis.api.renderer.base.PrettyPrinter
import org.cangnova.cangjie.analysis.api.renderer.base.prettyPrint
import org.cangnova.cangjie.analysis.api.renderer.declarations.CaDeclarationNameRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.CaDeclarationRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.impl.CaDeclarationRendererForSource
import org.cangnova.cangjie.analysis.api.renderer.declarations.renderers.callables.CaCallableReturnTypeRenderer
import org.cangnova.cangjie.analysis.api.renderer.declarations.renderers.callables.CaValueParameterSymbolRenderer
import org.cangnova.cangjie.analysis.api.symbols.*
import org.cangnova.cangjie.analysis.api.symbols.markers.CaNamedSymbol
import org.cangnova.cangjie.analysis.api.useSiteSession
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjParameter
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

        returnTypeRenderer = createReturnTypeRenderer()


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
