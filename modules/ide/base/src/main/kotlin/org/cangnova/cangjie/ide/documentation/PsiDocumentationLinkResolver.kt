package org.cangnova.cangjie.ide.documentation

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.application.readAction
import com.intellij.platform.backend.documentation.LinkResolveResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.ide.documentation.DOCUMENTATION_TARGETS
import com.intellij.psi.PsiElement
import com.intellij.psi.createSmartPointer

/**
 * 通过平台公开的文档动作数据协议请求一个明确的 PSI 目标。
 *
 * DOCUMENTATION_TARGETS 由平台数据规则完成现代 provider、legacy 文档、提示、图片与文件说明的
 * 完整分发。请求按照“已选中的 PSI”动作语义提供项目和目标，不注入一个指向其它符号的 Editor。
 * 上下文与目标都以智能指针保存，在同一可取消读动作内恢复、解析并创建返回指针。
 */
internal class PsiDocumentationLinkRequest(element: PsiElement, context: PsiElement) {
    private val elementPointer = element.createSmartPointer()
    private val contextPointer = context.createSmartPointer()
    private val project = element.project

    fun asLinkResult(): LinkResolveResult = LinkResolveResult.asyncResult {
        readAction {
            currentTarget()?.let(LinkResolveResult.Async::resolvedTarget)
        }
    }

    /** 为文档集成返回同一个原始 target；长期指针由平台链接结果工厂在读动作内创建。 */
    suspend fun resolveTarget(): DocumentationTarget? = readAction { currentTarget() }

    private fun currentTarget(): DocumentationTarget? {
        val target = elementPointer.dereference() ?: return null
        if (contextPointer.dereference() == null) return null
        val dataContext = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT, DataSnapshotProvider { sink ->
            sink[CommonDataKeys.PROJECT] = project
            sink[CommonDataKeys.PSI_ELEMENT] = target
        })
        return DOCUMENTATION_TARGETS.getData(dataContext)?.firstOrNull()
    }
}
