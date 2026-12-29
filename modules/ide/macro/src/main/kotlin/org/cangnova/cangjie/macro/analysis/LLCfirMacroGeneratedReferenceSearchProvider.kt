@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
)

package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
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
import org.cangnova.cangjie.cfir.references.CfirResolvedNamedReference
import org.cangnova.cangjie.cfir.symbols.lazyResolveToPhase
import org.cangnova.cangjie.cfir.visitors.CfirVisitorVoid
import org.cangnova.cangjie.idea.search.CjGeneratedReference
import org.cangnova.cangjie.idea.search.CjGeneratedReferenceSearchProvider
import org.cangnova.cangjie.idea.references.CjReference
import org.cangnova.cangjie.idea.references.CjReferenceRole
import org.cangnova.cangjie.idea.references.mainReference
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.cfir.references.getCfirReferenceResolveResults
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
        project: Project,
        scope: SearchScope,
        consumer: Processor<in CjGeneratedReference>,
    ): Boolean {
        val moduleGraph = PlatformCaModuleProvider.getInstance(project).snapshot
        val sessionCache = LLCfirSessionCache.getInstance(project)
        val emittedTargets = IdentityHashMap<CjElement, MutableMap<CjReferenceRole, MutableSet<PsiElement>>>()

        for (module in moduleGraph.allSourceLikeModules.filterIsInstance<CaSourceModule>()) {
            ProgressManager.checkCanceled()
            // 仅读取已缓存的源码 session：未初始化的模块不可能持有已发布宏快照，不能因引用搜索唤醒全项目 session。
            val moduleSession = sessionCache.getCachedResolvableSession(module) ?: continue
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
                                ?.psiOrNull?.navigationElement
                            val sourcePsi = source.psiOrNull as? CjElement
                            if (origin != null && sourcePsi != null && scope.containsNavigationElement(origin)) {
                                // mainReference 只规范化实际 source 的语法 owner；随后保留该 owner 的全部读写 role。
                                val referenceOwner = sourcePsi.mainReference?.element
                                val references = referenceOwner?.references?.filterIsInstance<CjReference>().orEmpty()
                                // 生成引用属于当前已发布快照的模块；规范符号结果使用该模块的实际分析会话。
                                val results = analyze(module) {
                                    getCfirReferenceResolveResults(element.resolvedSymbol)
                                }
                                for (reference in references) {
                                    // 普通 Name 返回 CachedValue 中的同一 reference；dumb/contributed 路径可重建对象。
                                    // 实际 producer 身份是 owner + role，目标仍按 canonical PSI 对象独立去重。
                                    val targets = emittedTargets.getOrPut(reference.element, ::linkedMapOf)
                                        .getOrPut(reference.referenceRole) {
                                            Collections.newSetFromMap(IdentityHashMap())
                                        }
                                    for (result in results) {
                                        if (targets.add(result.canonicalTarget) &&
                                            !consumer.process(CjGeneratedReference(reference, origin, result))
                                        ) {
                                            shouldContinue = false
                                            return
                                        }
                                    }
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
