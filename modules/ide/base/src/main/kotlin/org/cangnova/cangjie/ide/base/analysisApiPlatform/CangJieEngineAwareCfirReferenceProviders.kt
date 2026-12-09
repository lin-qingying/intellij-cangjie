@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.psi.PsiReference
import org.cangnova.cangjie.analysis.api.cfir.references.CaCfirCDocReference
import org.cangnova.cangjie.analysis.api.cfir.references.CaCfirSimpleNameReference
import org.cangnova.cangjie.lexer.cdoc.psi.impl.CDocName
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.references.CangJiePsiReferenceProviderContributor
import org.cangnova.cangjie.psi.CjElement

/** 在项目选择 LSP 时关闭 IDE 侧 CFIR 引用入口，保持导航结果单一。 */
class CangJieEngineAwareCfirSimpleNameReferenceProvider :
    CangJiePsiReferenceProviderContributor<CjSimpleNameExpression> {

    private val delegate = CaCfirSimpleNameReference.Provider()

    override val elementClass: Class<CjSimpleNameExpression>
        get() = delegate.elementClass

    override val referenceProvider: CangJiePsiReferenceProviderContributor.ReferenceProvider<CjSimpleNameExpression>
        get() = CangJiePsiReferenceProviderContributor.ReferenceProvider { element ->
            if (CaIdePlatformSettings.getInstance(element.project).isCfirEngineEnabled) {
                invokeProvider(delegate.referenceProvider, element)
            } else {
                emptyList()
            }
        }
}

/** CDoc 链接沿用同一项目引擎门控，并在 CFIR 模式委托给原有 provider。 */
class CangJieEngineAwareCfirCDocReferenceProvider : CangJiePsiReferenceProviderContributor<CDocName> {
    private val delegate = CaCfirCDocReference.Provider()

    override val elementClass: Class<CDocName>
        get() = delegate.elementClass

    override val referenceProvider: CangJiePsiReferenceProviderContributor.ReferenceProvider<CDocName>
        get() = CangJiePsiReferenceProviderContributor.ReferenceProvider { element ->
            if (CaIdePlatformSettings.getInstance(element.project).isCfirEngineEnabled) {
                invokeProvider(delegate.referenceProvider, element)
            } else {
                emptyList()
            }
        }
}

@Suppress("UNCHECKED_CAST")
private fun <T : CjElement> invokeProvider(
    provider: CangJiePsiReferenceProviderContributor.ReferenceProvider<T>,
    element: T,
): List<PsiReference> = (provider as Function1<T, List<PsiReference>>).invoke(element)
