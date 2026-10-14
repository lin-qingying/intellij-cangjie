@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
)

package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaModuleProvider as PlatformCaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.cfir.CfirElement
import org.cangnova.cangjie.cfir.declarations.CfirDeclaration
import org.cangnova.cangjie.cfir.declarations.CfirResolvePhase
import org.cangnova.cangjie.cfir.expressions.CfirLazyBlock
import org.cangnova.cangjie.cfir.expressions.CfirLazyExpression
import org.cangnova.cangjie.cfir.psi
import org.cangnova.cangjie.cfir.references.CfirResolvedNamedReference
import org.cangnova.cangjie.cfir.symbols.lazyResolveToPhase
import org.cangnova.cangjie.cfir.visitors.CfirVisitorVoid
import org.cangnova.cangjie.idea.search.CjGeneratedReference
import org.cangnova.cangjie.idea.search.CjGeneratedReferenceSearchProvider
import org.cangnova.cangjie.idea.references.CjReference
import org.cangnova.cangjie.source.AbstractCjSourceElement
import org.cangnova.cangjie.source.psiOrNull
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 将已发布 LL-CFIR 宏语义快照中的生成引用接入仓颉 ReferencesSearch。
 *
 * 此 provider 只读取已发布快照，不等待后台宏执行；先按 LL-CFIR 最终解析结果恢复引用目标，
 * 再由共享搜索执行器做用户目标复核，最终结果定位到 registry 记录的原始宏调用 source。
 */
internal class LLCfirMacroGeneratedReferenceSearchProvider : CjGeneratedReferenceSearchProvider {
    override fun processGeneratedReferences(
        project: com.intellij.openapi.project.Project,
        scope: SearchScope,
        consumer: Processor<in CjGeneratedReference>,
    ): Boolean {
        val moduleGraph = PlatformCaModuleProvider.getInstance(project).snapshot
        val sessionCache = LLCfirSessionCache.getInstance(project)
        val emittedReferences = Collections.newSetFromMap(IdentityHashMap<PsiReference, Boolean>())

        for (module in moduleGraph.allSourceLikeModules.filterIsInstance<CaSourceModule>()) {
            val moduleSession = sessionCache.getSession(module) as? LLCfirResolvableModuleSession ?: continue
            val snapshot = moduleSession.macroSemanticSnapshot ?: continue
            val registry = snapshot.registry

            var shouldContinue = true
            snapshot.files.forEach { file ->
                if (!shouldContinue) return@forEach
                file.accept(object : CfirVisitorVoid() {
                    override fun visitElement(element: CfirElement) {
                        if (!shouldContinue) return
                        ProgressManager.checkCanceled()
                        if (element is CfirLazyBlock || element is CfirLazyExpression) return
                        val source = element.source as? AbstractCjSourceElement
                        if (element is CfirDeclaration && source != null &&
                            registry.originSourceForGeneratedSource(source) != null
                        ) {
                            element.lazyResolveToPhase(CfirResolvePhase.BODY_RESOLVE)
                        }

                        if (element is CfirResolvedNamedReference && source != null) {
                            val origin = registry.originSourceForGeneratedSource(source)
                                ?.psiOrNull
                            val sourcePsi = source.psiOrNull
                            val targetPsi = element.resolvedSymbol.cfir.psi
                            if (origin != null && sourcePsi != null && targetPsi != null &&
                                scope.containsNavigationElement(origin)
                            ) {
                                val reference = findPsiReference(sourcePsi, element.name.asString())
                                if (reference != null && emittedReferences.add(reference) &&
                                    !consumer.process(CjGeneratedReference(reference, origin, targetPsi))
                                ) {
                                    shouldContinue = false
                                    return
                                }
                            }
                        }

                        element.acceptChildren(this)
                    }
                })
            }
            if (!shouldContinue) return false
        }

        return true
    }

    /**
     * 按最终 CFIR 名称解析将引用节点重新关联到宏 fragment 中的 PSI reference。
     */
    private fun findPsiReference(source: PsiElement, resolvedName: String): PsiReference? {
        var current: PsiElement? = source
        val generatedFile = source.containingFile ?: return null
        while (current != null &&
            (current === generatedFile || PsiTreeUtil.isAncestor(generatedFile, current, false))
        ) {
            val reference = current.references.firstOrNull { candidate ->
                val names = (candidate as? CjReference)
                    ?.resolvesByNames
                    ?.map { it.asString() }
                    .orEmpty()
                resolvedName in names || (names.isEmpty() && candidate.canonicalText == resolvedName)
            }
            if (reference != null) return reference
            if (current === generatedFile) break
            current = current.parent
        }
        return null
    }

    private fun SearchScope.containsNavigationElement(element: PsiElement): Boolean {
        val file = element.containingFile ?: return false
        return when (this) {
            is GlobalSearchScope -> file.virtualFile?.let { virtualFile -> contains(virtualFile) } == true
            is LocalSearchScope -> scope.any { root ->
                root === element || PsiTreeUtil.isAncestor(root, element, false) || PsiTreeUtil.isAncestor(element, root, false)
            }

            else -> file.virtualFile?.let { virtualFile -> contains(virtualFile) } == true
        }
    }
}
